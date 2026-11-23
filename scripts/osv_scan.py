#!/usr/bin/env python3
"""依赖漏洞扫描（OSV.dev）。

两种输入模式：

1. ``--deps <file>``（推荐，CI 使用）
   Maven 的 ``dependency:list`` 输出，每行形如
   ``org.springframework:spring-webmvc:jar:6.2.19:compile``。
   这是 BOM 解析后的**真实**版本，最准确。

2. ``--jar <fat.jar>``（本地快速检查）
   解析 Spring Boot fat jar 的 ``BOOT-INF/lib/*.jar``。
   注意：Spring Boot 3.5 之后部分依赖（如 Spring Framework 自身）已不再内置
   ``META-INF/maven/**/pom.properties``，因此 groupId 需要靠下面的 ``GROUP_HINTS``
   兜底推断；推断不出的依赖会被列为「跳过」而不是静默忽略。

用法：
    python3 scripts/osv_scan.py --deps deps.txt --fail-on HIGH
    python3 scripts/osv_scan.py --jar nm-account-core/target/nm-core-1.0.0-SNAPSHOT.jar

退出码：0 = 无未豁免的高危漏洞；1 = 存在问题；2 = 扫描失败。
"""
from __future__ import annotations

import argparse
import io
import json
import re
import sys
import urllib.error
import urllib.request
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

OSV_QUERY = "https://api.osv.dev/v1/querybatch"
OSV_VULN = "https://api.osv.dev/v1/vulns/"
SEVERITY_RANK = {"LOW": 1, "MODERATE": 2, "MEDIUM": 2, "HIGH": 3, "CRITICAL": 4}

# 仅在 --jar 模式下使用：artifactId 前缀 → groupId
GROUP_HINTS: list[tuple[str, str]] = [
    ("spring-boot", "org.springframework.boot"),
    ("spring-security-", "org.springframework.security"),
    ("spring-", "org.springframework"),
    ("jackson-", "com.fasterxml.jackson.core"),
    ("tomcat-embed", "org.apache.tomcat.embed"),
    ("logback-", "ch.qos.logback"),
    ("log4j-", "org.apache.logging.log4j"),
    ("slf4j-", "org.slf4j"),
    ("jul-to-slf4j", "org.slf4j"),
    ("postgresql", "org.postgresql"),
    ("HikariCP", "com.zaxxer"),
    ("micrometer-", "io.micrometer"),
    ("snakeyaml", "org.yaml"),
    ("jakarta.annotation-api", "jakarta.annotation"),
    ("checker-qual", "org.checkerframework"),
    ("byte-buddy", "net.bytebuddy"),
]


def parse_deps_file(path: Path) -> list[tuple[str, str, str]]:
    """解析 mvn dependency:list 输出。"""
    pattern = re.compile(r"^\s*([\w.\-]+):([\w.\-]+):(?:jar|pom|war):([\w.\-]+):(\w+)")
    seen: set[tuple[str, str, str]] = set()
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        match = pattern.match(line)
        if not match:
            continue
        group, artifact, version, scope = match.groups()
        if scope in ("test", "provided"):
            continue
        seen.add((group, artifact, version))
    return sorted(seen)


def parse_fat_jar(path: Path) -> tuple[list[tuple[str, str, str]], list[str]]:
    """解析 fat jar；返回 ((groupId, artifactId, version), 无法识别 group 的条目)。"""
    resolved: set[tuple[str, str, str]] = set()
    unknown: list[str] = []
    with zipfile.ZipFile(path) as outer:
        for name in sorted(outer.namelist()):
            match = re.match(r"^BOOT-INF/lib/(.+)\.jar$", name)
            if not match:
                continue
            props = read_pom_properties(outer.read(name))
            if props:
                resolved.add(props)
                continue
            file_match = re.match(r"^BOOT-INF/lib/(.+)-(\d[\w.\-]*)\.jar$", name)
            if not file_match:
                unknown.append(name)
                continue
            artifact, version = file_match.group(1), file_match.group(2)
            group = guess_group(artifact)
            if group:
                resolved.add((group, artifact, version))
            else:
                unknown.append(f"{artifact}-{version}")
    return sorted(resolved), unknown


def read_pom_properties(inner_bytes: bytes) -> tuple[str, str, str] | None:
    try:
        with zipfile.ZipFile(io.BytesIO(inner_bytes)) as inner:
            for entry in inner.namelist():
                if entry.startswith("META-INF/maven/") and entry.endswith("/pom.properties"):
                    text = inner.read(entry).decode("utf-8", "replace")
                    props: dict[str, str] = {}
                    for line in text.splitlines():
                        if "=" in line and not line.strip().startswith("#"):
                            key, value = line.split("=", 1)
                            props[key.strip()] = value.strip()
                    group = props.get("groupId")
                    artifact = props.get("artifactId")
                    version = props.get("version")
                    if group and artifact and version:
                        return group, artifact, version
    except zipfile.BadZipFile:
        return None
    return None


def guess_group(artifact: str) -> str | None:
    for prefix, group in GROUP_HINTS:
        if artifact.startswith(prefix):
            return group
    return None


def query_batch(items: list[tuple[str, str, str]]) -> dict[tuple[str, str, str], list[dict]]:
    """一次最多 1000 条，分批调用 querybatch。"""
    result: dict[tuple[str, str, str], list[dict]] = {}
    for start in range(0, len(items), 500):
        chunk = items[start:start + 500]
        payload = json.dumps({"queries": [
            {"package": {"ecosystem": "Maven", "name": f"{g}:{a}"}, "version": v}
            for g, a, v in chunk
        ]}).encode()
        req = urllib.request.Request(OSV_QUERY, data=payload,
                                     headers={"Content-Type": "application/json"})
        with urllib.request.urlopen(req, timeout=90) as resp:
            data = json.load(resp)
        for item, res in zip(chunk, data.get("results", [])):
            result[item] = res.get("vulns", []) or []
    return result


def vuln_detail(vuln_id: str) -> tuple[str, str, str]:
    """返回 (severity, fixed 版本列表, summary)。"""
    try:
        with urllib.request.urlopen(OSV_VULN + vuln_id, timeout=30) as resp:
            data = json.load(resp)
    except Exception:
        return "UNKNOWN", "", ""
    explicit = (data.get("database_specific") or {}).get("severity")
    severity = str(explicit).upper() if explicit else "UNKNOWN"
    if severity == "UNKNOWN":
        for entry in data.get("severity", []) or []:
            score = entry.get("score", "")
            m = re.search(r"/VC:(\w)", score)
            if m and m.group(1) in ("H", "L") and "AV:N" in score:
                severity = "HIGH" if m.group(1) == "H" else "MODERATE"
    fixed: set[str] = set()
    for affected in data.get("affected", []):
        for rng in affected.get("ranges", []):
            for event in rng.get("events", []):
                if "fixed" in event:
                    fixed.add(event["fixed"])
    return severity, ", ".join(sorted(fixed)[:4]), (data.get("summary") or "")[:130]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--deps", type=Path)
    parser.add_argument("--jar", type=Path)
    parser.add_argument("--allowlist", type=Path, default=Path(".osv-allowlist.json"))
    parser.add_argument("--fail-on", default="HIGH",
                        choices=["NONE", "LOW", "MODERATE", "HIGH", "CRITICAL"])
    parser.add_argument("--report", type=Path, help="可选：输出 Markdown 报告")
    args = parser.parse_args()

    if not args.deps and not args.jar:
        parser.error("需要 --deps 或 --jar 之一")

    if args.deps:
        artifacts = parse_deps_file(args.deps)
        unknown: list[str] = []
        print(f"[*] 从 {args.deps} 解析出 {len(artifacts)} 个运行时依赖")
    else:
        if not args.jar.exists():
            print(f"[!] 找不到 jar: {args.jar}", file=sys.stderr)
            return 2
        artifacts, unknown = parse_fat_jar(args.jar)
        print(f"[*] 从 {args.jar.name} 解析出 {len(artifacts)} 个依赖")
        if unknown:
            print(f"[!] 以下依赖无法确定 groupId，已跳过：{', '.join(unknown)}", file=sys.stderr)

    if not artifacts:
        print("[!] 没有可扫描的依赖", file=sys.stderr)
        return 2

    results = query_batch(artifacts)
    findings: list[dict] = []
    for (group, artifact, version), vulns in results.items():
        for vuln in vulns:
            findings.append({
                "package": f"{group}:{artifact}",
                "version": version,
                "id": vuln.get("id"),
                "summary": (vuln.get("summary") or "")[:130],
            })

    allow: dict[str, str] = {}
    if args.allowlist.exists():
        data = json.loads(args.allowlist.read_text(encoding="utf-8"))
        allow = {item["id"]: item.get("reason", "") for item in data.get("allow", [])}

    if findings:
        ids = sorted({f["id"] for f in findings})
        with ThreadPoolExecutor(max_workers=8) as pool:
            details = dict(zip(ids, pool.map(vuln_detail, ids)))
        for finding in findings:
            severity, fixed, summary = details.get(finding["id"], ("UNKNOWN", "", ""))
            finding["severity"], finding["fixed"] = severity, fixed
            if not finding["summary"]:
                finding["summary"] = summary

    threshold = SEVERITY_RANK.get(args.fail_on, 3)
    blocking: list[dict] = []
    print("\n漏洞清单：")
    if not findings:
        print("  （无）")
    for finding in sorted(findings, key=lambda f: -SEVERITY_RANK.get(f["severity"], 0)):
        rank = SEVERITY_RANK.get(finding["severity"], 0)
        waived = finding["id"] in allow
        if waived:
            flag = "豁免"
        elif args.fail_on != "NONE" and rank >= threshold:
            flag = "阻断"
        else:
            flag = "提示"
        print(f"  [{finding['severity']:<8}] [{flag}] {finding['id']} "
              f"{finding['package']}:{finding['version']} — {finding['summary']}")
        if not waived and args.fail_on != "NONE" and rank >= threshold:
            blocking.append(finding)

    if args.report:
        lines = ["# 依赖漏洞扫描报告", "", f"- 扫描对象：{args.deps or args.jar}", ""]
        lines.append("| 级别 | 组件 | 版本 | 漏洞 | 修复版本 |")
        lines.append("|---|---|---|---|---|")
        for finding in sorted(findings, key=lambda f: -SEVERITY_RANK.get(f["severity"], 0)):
            lines.append(f"| {finding['severity']} | {finding['package']} | {finding['version']} "
                         f"| {finding['id']} | {finding['fixed'] or '—'} |")
        args.report.write_text("\n".join(lines) + "\n", encoding="utf-8")

    if blocking:
        print(f"\n[✗] 存在 {len(blocking)} 条达到 {args.fail_on} 及以上的未豁免漏洞")
        return 1
    print(f"\n[✓] 无达到 {args.fail_on} 及以上的未豁免漏洞（共 {len(findings)} 条记录）")
    return 0


if __name__ == "__main__":
    sys.exit(main())
