# 安全审计报告 — NM Account

- 审计对象：`nm-account`（账号站：core + plugin-api/oauth/register/turnstile）与 `halo-plugin-oauth-register`（Halo 注册门禁插件，已拆分至独立仓库）
- 审计日期：2026-11-23（**当日已修复，见第 6 节**）
- 审计方式：依赖清单比对（OSV.dev / GitHub Security Advisory 数据库）+ 源码人工审查 + 线上实测
- 结论：**未发现 Log4Shell 类可直接远程代码执行的漏洞**；存在 **1 个高危配置问题（默认口令仍在生产使用，按用户要求暂缓改密）** 与 **一批已过期依赖（已升级）**。

---

## 1. 结论速览

| 编号 | 问题 | 级别 | 状态 |
|---|---|---|---|
| C-1 | 生产环境仍使用默认口令 `admin/admin123` | **严重** | **未修复（用户要求暂缓）** |
| C-2 | `data.sql` 每次启动幂等插入默认管理员 | **高** | ✅ 已修复 |
| C-3 | 登录接口无失败次数限制 / 无锁定 | **中** | ✅ 已修复（阈值后台可配） |
| C-4 | 会话 Cookie 未设置 `Secure` | **中** | ✅ 已修复（HSTS 改由反向代理下发） |
| C-5 | 缺少安全响应头（CSP / X-Frame-Options 等），可被点击劫持 | **低** | ✅ 已修复 |
| C-6 | Turnstile secret 以明文存于 `nm_setting` | **低** | ✅ 已修复 |
| D-1 | Tomcat Embed 10.1.31（最新 10.1.5x） | **高** | ✅ 已升至 10.1.62 |
| D-2 | Spring Framework 6.1.14（6.1.x 分支已 EOL） | **中高** | ✅ 已升至 6.2.19 |
| D-3 | jackson-databind 2.17.2 | **中** | ✅ 已升至 2.21.7 |
| D-4 | PostgreSQL JDBC 42.7.4 | **中** | ✅ 已升至 42.7.15 |
| D-5 | Logback 1.5.11 | **低** | ✅ 已升至 1.5.34 |
| — | **Log4Shell（CVE-2021-44228 / 45046 / 45105）** | **不适用** | 未引入 `log4j-core` |

> 修复后复扫结果：37 个运行时依赖中仅剩 3 条记录 —— 1 条 MODERATE（log4j-api 序列化编码，非 RCE），
> 2 条 CRITICAL 属 Spring 6.2 分支无修复版本且代码路径不可达，已在 `.osv-allowlist.json` 中登记豁免理由。

---

## 2. 关键结论：Log4Shell 不成立

fat jar 内与日志相关的依赖只有：

```
log4j-api-2.23.1.jar
log4j-to-slf4j-2.23.1.jar     ← 仅做桥接，把 Log4j2 API 调用转发给 SLF4J
logback-classic-1.5.11.jar
logback-core-1.5.11.jar
slf4j-api-2.0.16.jar
jul-to-slf4j-2.0.16.jar
```

`log4j-core` **不存在**。CVE-2021-44228（JNDI Lookup RCE）及其后续变体（CVE-2021-45046 / 45105 / 44832）
全部位于 `log4j-core` 的 `JndiLookup` / `JndiManager` 实现中，只有 `log4j-api` 时不存在可被触发的 lookup 代码路径。
Spring Boot 3.x 默认使用 Logback 作为日志实现，`log4j-to-slf4j` 是把第三方库的 Log4j2 API 调用转发的兼容层，不含 JNDI 逻辑。

> 说明：`log4j-api` 2.23.1 命中的 `GHSA-qv9r-c865-cp47` 是 `MapMessage` 对非有限浮点值编码不当（日志内容失真），
> 与 RCE 无关，且修复版本为 2.25.5+，属可选升级项。

---

## 3. 依赖层发现（需处理）

> 数据来源：OSV.dev 对实际打包进 fat jar 的版本逐一查询。
> 注意：OSV 对 6.1.x / 10.1.x 这类长期分支的版本区间标注偏宽，个别条目的修复版本低于当前版本
> （例如 `spring-security-crypto` 的 `GHSA-mg83-c7gq-rv5c` 修复于 6.0.16，而本项目为 6.3.4，实际不受影响）。
> 下表只列为「当前版本小于该分支修复版本、且代码路径可达或部分可达」的条目。

### D-1 Tomcat Embed 10.1.31 —— 命中 36 条，建议升到 10.1.58+

Spring Boot 3.3.5 默认带入 10.1.31，明显落后。代表性条目：

| 漏洞 | 级别 | 修复版本 | 说明 |
|---|---|---|---|
| CVE-2025-24813（GHSA-83qj-6fr2-vhqg） | 严重 | 10.1.35 | partial PUT 导致的 RCE / 信息泄露 / 数据损坏 |
| GHSA-563x-q5rq-57qp 请求走私 | 高 | 10.1.52 | HTTP Request/Response Smuggling |
| GHSA-r29c-68gh-xp6x | 高 | 10.1.55 | HTTP/2 请求头未校验 → 认证头注入 |
| GHSA-25xr-qj8w-c4vf | 高 | 10.1.43 | 过量 HTTP/2 流导致 DoS |
| GHSA-9xv2-5v5q-p794 | 严重 | 10.1.58 | DIGEST 认证重放绕过 |

**可用性判断**：CVE-2025-24813 需要 DefaultServlet 的 `readonly=false`（即允许写），
Spring Boot 默认 `server.servlet.register-default-servlet` + `writeEnabled=false`，本项目也未开启，
故该条默认**不可利用**；但请求走私 / HTTP/2 DoS / 认证绕过不需要该前提，属真实风险。

**修复**：在父 `pom.xml` 的 `properties` 中覆盖（最小改动，无需整体升级）：
```xml
<tomcat.version>10.1.58</tomcat.version>
```
> 该属性由 `spring-boot-dependencies` 管理，覆盖后 Tomcat 三个 artifact 一并升级。

### D-2 Spring Framework 6.1.14 —— 13 条 webmvc 命中，需升 Boot 3.5.x

6.1.x 开源支持已于 2025-08 结束，多数修复只落在 6.2.x / 7.0.x，**无法在 6.1 分支内修完**：

| 漏洞 | 级别 | 修复版本 |
|---|---|---|
| GHSA-jmp9-x22r-554x 注解探测导致鉴权不当 | 高 | 6.2.11 |
| GHSA-3chg-m5w7-qfv5 JavaScriptUtils XSS | 高 | 6.2.19 / 7.0.8 |
| GHSA-r5w3-xv2f-j59q SpEL 算法复杂度 DoS | 高 | 6.2.19 |
| GHSA-72pg-x5f8-j25j 版本化静态资源路径穿越 | 中 | 6.2.19 |
| GHSA-cjpg-rgq5-fr37 multipart 请求走私 | 中 | 6.2.19 |

**可用性判断**：项目使用 Spring MVC 函数式路由（`RouterFunction`）而非注解控制器，
`GHSA-jmp9-x22r-554x`（注解探测）影响面较小；XSS 相关条目依赖 `JavaScriptUtils`/JSP 表单标签，
本项目为手写 HTML 字符串，不适用；路径穿越与请求走私**适用**（静态资源确有暴露）。

**修复**：将 `spring-boot.version` 升至 `3.5.x`（Spring 6.2.x 分支 + Tomcat 10.1.4x+），
一并解决 D-1。这是本次最推荐的改动。

### D-3 jackson-databind 2.17.2 —— 12 条

| 漏洞 | 级别 | 修复 |
|---|---|---|
| GHSA-cxp5-3px4-pw24 前向引用二次复杂度 DoS | 高 | 2.18.11 |
| GHSA-hgj6-7826-r7m5 `InetSocketAddress` 反序列化触发 DNS（SSRF） | 中 | 2.18.8 |
| GHSA-j3rv-43j4-c7qm 多态类型校验器绕过 → 任意类实例化 | 高 | 2.18.8 |

**可用性判断**：多态类漏洞需要开启 `enableDefaultTyping` / `activateDefaultTyping`，
本项目未开启，**不可利用**；SSRF 同样依赖多态类型，**不可达**。
真正可用的是 DoS 类（构造超深前向引用 JSON 打 `/api/login` 等接口）。

**修复**：跟随 Boot 3.5.x 升级（自带 2.18.x），或单独 `<jackson-bom.version>2.18.11</jackson-bom.version>`。

### D-4 PostgreSQL JDBC 42.7.4 —— 3 条（均为高）

| 漏洞 | 修复 |
|---|---|
| GHSA-hq9p-pm7w-8p54 `channelBinding=require` 仍可降级到不安全认证 | 42.7.7 |
| GHSA-98qh-xjc8-98pq SCRAM PBKDF2 迭代次数无上限 → CPU 耗尽 DoS | 42.7.11 |
| GHSA-j92g-9f8w-j867 不支持证书算法时静默降级 channel binding | 42.7.12 |

**可用性判断**：只在启用 `channelBinding=require` 时有实际影响（本项目未启用）；
Do 与数据库认证交互相关，攻击者需能影响认证流量。属「应升不该拖」类。

**修复**：`<postgresql.version>42.7.12</postgresql.version>` 或升级 Boot 3.5.x。

### D-5 Logback 1.5.11 —— 6 条，实际可利用性低

命中项中 `GHSA-25qh-j22f-pwp8`（文件处理导致任意代码执行）需启用
`JaninoEventEvaluator` / `SaxEventRecorder` 等可选组件，本项目使用默认 XML 配置，**不可利用**；
`GHSA-pr98-23f8-jwxv`（EL 注入）同样需相关 evaluator。建议随 Boot 升级到 1.5.19+。

### 其余

- `spring-boot 3.3.5`：`GHSA-rc42-6c7j-7h5r` 仅在引入 Actuator 且使用 `EndpointRequest.to()` 时触发，本项目未引入 Actuator，**不可达**；`GHSA-wwpq-f5c3-7hvx`（临时目录所有权）建议随升级解决。
- `snakeyaml 2.2`、`HikariCP 5.1.0`、`micrometer 1.13.6`、`jakarta.annotation-api 2.1.1`：**无已知漏洞**。
- `spring-security-crypto 6.3.4`：OSV 命中条目修复版本（6.0.16）低于当前版本，属区间标注过宽，**实际不受影响**；本模块仅使用 `BCryptPasswordEncoder`。

---

## 4. 应用层发现（比依赖更该先修）

### C-1 【严重】生产环境仍使用默认口令

`data.sql` 中预置 `admin / admin123`，线上实测 `POST /api/login` 返回 `200`：

```
$ curl -X POST https://user.nmkangaroo.top/api/login \
       -H 'Content-Type: application/json' \
       -d '{"username":"admin","password":"admin123"}'
200
```

该账号为 `role=admin`，可直接进入管理后台创建账号、读取全部用户（含真实姓名、借阅证号）、
修改 Turnstile 配置、并作为 OAuth 授权方代表用户同意授权。**应视为已失陷状态处理**。

**修复**：立即改密（管理后台「修改密码」或用 `POST /api/me/password`），并在改密后核查
`access_token` 表中是否存在异常会话。

### C-2 【高】种子脚本会在每次部署时重建默认口令账号

`DatabaseInitializer` 在每次启动时执行 `data.sql`，其中：

```sql
INSERT INTO nm_user (...) VALUES ('admin', '<bcrypt of admin123>', ...)
ON CONFLICT (username) DO NOTHING;
```

`ON CONFLICT DO NOTHING` 保证了幂等，但也意味着：**新建库 / 迁移库 / 恢复库后，默认口令必然存在**。
即使运维改了密码，只要库被重建就会回退到弱口令。

**修复建议**：把种子账号改为仅在「`nm_user` 表为空」时插入，或改为从环境变量读取初始密码
（`INIT_ADMIN_PASSWORD`），未设置则不创建。

### C-3 【中】登录无失败限制

`/api/login` 未实现失败计数、指数退避、验证码或账户锁定，
结合 C-1 的弱口令与用户名可枚举特性（注册查重会透露用户名是否已被占用），
存在在线爆破与用户名枚举风险。

**修复建议**：同 IP + 同用户名维度做失败计数（如 5 次后指数退避 / 15 分钟锁定），
注册与登录的错误文案统一为「用户名或密码错误」。

### C-4 【中】会话 Cookie 未设 Secure，无 HSTS

```java
ResponseCookie.from("nm_token", token)
    .httpOnly(true).path("/").sameSite("Lax").maxAge(...)   // 缺 .secure(true)
```

站点已全程 HTTPS（Cloudflare），缺少 `Secure` 使 Cookie 在任一次明文请求中可能被旁路嗅探；
缺少 `Strict-Transport-Security` 使首次访问易受 SSL Strip。

**修复**：加 `.secure(true)`，并在 Nginx / 应用层下发
`Strict-Transport-Security: max-age=31536000; includeSubDomains`。

### C-5 【低】缺少安全响应头

全仓库未设置 `X-Frame-Options`、`Content-Security-Policy`、`X-Content-Type-Options`、`Referrer-Policy`。
授权确认页（`/oauth/authorize`）可被 iframe 嵌套 → 点击劫持诱导用户点「允许」。

**修复**：加一个 `OncePerRequestFilter` 统一注入上述四类头，
授权页建议 `X-Frame-Options: DENY`。

### C-6 【低】Turnstile secret 明文存库

`nm_setting` 表 `turnstile.secret` 为明文，数据库备份 / 只读账号即可获取，可被用于伪造验证请求。
同理 `oauth_client.client_secret` 已改为 BCrypt 存储（良好实践），但 Turnstile secret 因需参与
`siteverify` 请求体无法哈希，只能加密存储。

**修复建议**：用应用级密钥（环境变量 `APP_SECRET`）做 AES-GCM 加密后存库；
至少限制数据库账号权限、禁止把 `nm_setting` 导出到低安全环境。

### 观察项（非漏洞，供参考）

- **插件加载机制**：`PluginManager` 用 `URLClassLoader` 加载 `plugins/` 目录下任意 jar，加载即执行其 `start()`。
  这是设计使然，但意味着**能写 `plugins/` 目录 = 能 RCE**。应确保目录属主为应用用户、权限 `700`，
  且不要与 Web 可写目录重叠。
- **SQL 注入**：全部 28 条 SQL 均为 `?` 参数化，未发现字符串拼接，**无注入风险**。
- **凭据外泄**：`/oauth/userinfo` 返回 `id/username/email/real_name`，`password_hash` 从未出库，
  **无哈希泄露**。`email` 对 Halo 插件并非必需，可考虑裁掉以减少 PII 暴露。
- **令牌强度**：`access_token` / 授权码使用 `UUID.randomUUID()`（122 bit 熵），强度足够；
  但令牌以明文存库，DB 泄露即会话泄露，可考虑存 SHA-256 摘要。
- **OAuth 回调校验**：`redirect_uri` 为逗号分隔白名单并逐个精确匹配，**不存在开放重定向**；
  `state` 已回传校验。
- **CSRF**：账号站 API 依赖 `SameSite=Lax` 缓解（跨站 POST 不带 Cookie），
  在无老浏览器兼容需求时可接受；Halo 侧使用框架自带 CSRF token（前端已带 `X-XSRF-TOKEN`）。

---

## 5. 建议修复顺序

1. **立即**：修改 `admin` 密码；核查 `access_token` 表异常会话。（C-1）
2. **本周**：`pom.xml` 升 `spring-boot.version` 至 `3.5.x`（一次解决 D-1/D-2/D-3/D-5 主体，
   Tomcat → 10.1.4x+、Spring → 6.2.x、Jackson → 2.18.x、Logback → 1.5.19+）；
   单独升 `postgresql` 至 `42.7.12`。（D-1~D-4）
3. **本周**：种子账号改为「仅空库插入 / 从环境变量取初始密码」。（C-2）
4. **两周内**：登录失败限流、`Secure` + HSTS、安全响应头。（C-3/C-4/C-5）
5. **按需**：Turnstile secret 加密、令牌存摘要、userinfo 裁字段。（C-6 及观察项）

> 最小改动版（不想整体升 Boot）：
> ```xml
> <tomcat.version>10.1.58</tomcat.version>
> <jackson-bom.version>2.18.11</jackson-bom.version>
> <postgresql.version>42.7.12</postgresql.version>
> <logback.version>1.5.19</logback.version>
> ```
> 但 Spring Framework 6.1.14 自身的多项修复只存在于 6.2.x，**只能靠升 Boot 解决**。

---

## 6. 修复记录（2026-11-23）

### 6.1 依赖升级

| 组件 | 修复前 | 修复后 | 方式 |
|---|---|---|---|
| Spring Boot | 3.3.5 | **3.5.16** | 父 POM `spring-boot.version` |
| Spring Framework | 6.1.14 | **6.2.19** | 随 Boot |
| Tomcat Embed | 10.1.31 | **10.1.62** | dependencyManagement 显式覆盖 |
| jackson (core/databind/datatype) | 2.17.2 | **2.21.7** | dependencyManagement 显式覆盖 |
| PostgreSQL JDBC | 42.7.4 | **42.7.15** | dependencyManagement 显式覆盖 |
| Logback | 1.5.11 | **1.5.34** | 随 Boot |

> 注意：以 `dependencyManagement` **import** 方式引入 Boot BOM 时，在本项目 `<properties>`
> 里写 `tomcat.version` / `jackson-bom.version` **不生效**（BOM 内部已自行解析这些属性）。
> 必须像本项目一样，在 `dependencyManagement` 中显式声明具体 artifact 的 `<version>`，
> 直接声明优先级高于 import。

### 6.2 C-2 种子账号（`DatabaseInitializer`）

- `data.sql` 只保留演示 OAuth 客户端，**不再插入任何账号**。
- 启动时若 `nm_user` 为空：用 `INIT_ADMIN_PASSWORD`（可选 `INIT_ADMIN_USER`）创建 admin；
  未设置则生成 16 位随机密码并以 WARN 级横幅打印到日志。
- 已存在的库不受影响，彻底消除「重建库即回退弱口令」。

### 6.3 C-3 登录限流（`LoginRateLimiter`）

- 维度：客户端 IP + 用户名；达到阈值即锁定，返回 `429` + `Retry-After`。
- **阈值 / 锁定时长 / 计数窗口可在管理后台修改**（`security.login.max-failures` /
  `lock-minutes` / `window-minutes`，默认 5 / 15 / 15），配置读取带 10 秒缓存，
  越界值自动夹到合法区间，无需重启。
- 登录成功即清零；表大小上限 2 万条并在写入时清理过期条目。
- 客户端 IP 解析顺序：`CF-Connecting-IP` → `X-Real-IP` → `X-Forwarded-For` **最后一段**（代理追加、
  客户端无法伪造）→ `remoteAddr`。
- 单实例内存实现；多实例部署需换 Redis 等共享存储。

### 6.4 C-4 会话 Cookie

- `nm_token` 增加 `Secure`（`app.cookie-secure`，默认 true，本地 http 调试可置 false）；
  退出登录时用相同属性清除，保证能删干净。
- **HSTS 不由应用下发**，改由反向代理（Nginx / Cloudflare）统一添加。原因：应用内下发后
  浏览器会长期缓存，灰度与回滚成本高；且多实例 / 内网 HTTP 直连场景下由边缘层控制更稳妥。
  参考配置：`add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;`

### 6.5 C-5 安全响应头（`SecurityHeadersFilter`）

统一注入：`X-Content-Type-Options: nosniff`、`X-Frame-Options: DENY`、
`Referrer-Policy: no-referrer`、`Permissions-Policy` 收紧、
CSP（`frame-ancestors 'none'`、`object-src 'none'`、`form-action 'self'`，
脚本/样式放行 `'unsafe-inline'` 与 `challenges.cloudflare.com`，以兼容现有手写页面与 Turnstile）。

> 后续若把手写页面的内联脚本迁移到外部文件，可去掉 `script-src` 的 `'unsafe-inline'`，进一步收紧。

### 6.6 C-6 Turnstile secret 加密（`SecretCipherImpl`）

- AES-256-GCM，密文格式 `enc:v1:base64(IV‖ciphertext‖tag)`，每次加密使用随机 IV。
- 密钥来源：`APP_SECRET`（优先）→ 密钥文件 `app.secret-key-file`（默认 `./data/secret.key`，
  首次启动自动生成、权限 600）。
- 插件通过 `PluginContext.getSecretCipher()` 加解密，不接触密钥；
  `AccountService` 对 `*.secret` 键在写入时加密、读取时解密。
- 启动时自动扫描 `nm_setting` 中仍是明文的 `*.secret` 并就地加密（幂等），
  线上已验证迁移后解密值与迁移前 md5 完全一致。

> ⚠️ **密钥文件必须纳入备份**。丢失 `data/secret.key`（或更换 `APP_SECRET`）会导致
> 已加密配置无法解密，需在管理后台重新保存一次 Turnstile secret。

### 6.7 仍未修复

**C-1（默认口令）按用户要求暂缓。** 该账号为 `role=admin`，可直接登录管理后台并代表用户同意
OAuth 授权，建议尽快改密并核查 `access_token` 表中的异常会话。

---

## 7. 2026-12-27 复扫（OSV 例行）

CI 的「依赖漏洞扫描 · OSV」新扫出 6 条记录（Spring Framework 6.2.19 / Spring Boot 3.5.16 / log4j-api 2.24.3）：

- **已升级**：`log4j-api`、`log4j-to-slf4j` 2.24.3 → 2.25.6，消除 `GHSA-qv9r-c865-cp47`（MODERATE）。
- **已豁免**（5 条，逐条登记在 `.osv-allowlist.json`，写明不可达路径与失效条件）：
  - `GHSA-cqhh-73qg-8434`（CRITICAL，functional WebMvc 的 SSE 流）：虽用 RouterFunction 挂插件路由，但全部 handler 只返回 JSON / 重定向 / 静态 HTML，全仓库无 SSE 与流式响应。
  - `GHSA-qrf8-rpgm-gx6r`（CRITICAL，Boot 请求匹配器尾斜杠绕过）：未引入 Spring Security 与 actuator，鉴权是自写 Cookie 守卫，不经过 EndpointRequest / PathRequest。
  - `GHSA-96vf-qc2m-7q49`（HIGH，spring-beans 数据绑定 DoS）：入参均为 `@RequestBody` JSON 或手工取参，不存在 WebDataBinder / `@ModelAttribute` 绑定。
  - `GHSA-53cv-4frm-9p27`（HIGH，Jetty reactive Cookie 丢 SameSite）：Servlet MVC + 内嵌 Tomcat，无 WebFlux / Jetty。
  - `GHSA-549f-4rpc-3rw9`（MODERATE，EscapedErrors XSS）：不使用数据绑定 / Errors / 模板视图，无表单错误回显。
- **根因**：Spring 6.2 与 Boot 3.5 的公开线（6.2.19 / 3.5.16）已是最后一版，安全修复只进 Spring 7.0.9+ 与 Boot 4.0.10+；升级到 Spring 7 / Boot 4 时这 5 条自动消失。

复扫结果：37 个运行时依赖共 7 条记录（含此前已豁免的 2 条），全部命中豁免清单，`--fail-on HIGH` 通过。

---

## 8. 2027-01-02 升级 Spring Boot 4.2.1 后复扫

主版本升级：**Spring Boot 3.5.16 → 4.2.1**（Spring Framework 6.2.19 → 7.1.1、Spring Security 7.2.1、
Tomcat Embed 10.1.62 → 11.0.30、Jackson 3.1.9（默认）+ Jackson 2.21.9（旧插件兼容）、Logback 1.6.8、
PostgreSQL JDBC 42.7.15、Log4j API 2.26.1）。父 POM 中 5 组 BOM 覆盖已全部删除（Boot 4.2.1 自带即最新补丁版）。

OSV 复扫结果：`scripts/osv_scan.py` 解析 46 个运行时依赖，**0 条漏洞记录**（`--fail-on HIGH` 直接通过）。
第 7 节豁免清单中的 5 条（6.2.x / 3.5.x 分支）随升级全部消失，`.osv-allowlist.json` 的 `allow` 已清空。
