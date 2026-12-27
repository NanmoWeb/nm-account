package com.nm.core.register;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.nm.core.account.AccountService;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 注册申请状态自助查询端点。
 *
 * <p>用户凭注册成功后发放的查询码，可自助查看申请受理时间与审核进度。
 * 查询码为高熵随机值，接口另按客户端 IP 做频率限制，避免被遍历。</p>
 *
 * <p>口径保持中性：只说明「受理 / 信息核验中 / 已通过审核」，不披露具体核验方式与字段。</p>
 */
@RestController
@RequestMapping("/api/registration")
public class RegistrationStatusController {

    /** 受理后进入「审核中」的窗口时长；超过即视为审核通过。 */
    private static final Duration REVIEW_WINDOW = Duration.ofMinutes(5);

    private static final String CODE_PATTERN = "^NM-[A-Z2-9]{8}$";

    private final AccountService accounts;
    private final Map<String, Long> hits = new ConcurrentHashMap<>();

    public RegistrationStatusController(AccountService accounts) {
        this.accounts = accounts;
    }

    @GetMapping("/status")
    public ResponseEntity<?> status(@RequestParam(value = "code", required = false) String code,
                                    jakarta.servlet.http.HttpServletRequest request) {
        String ip = request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
        long now = Instant.now().toEpochMilli();
        // 同一 IP 每分钟最多 30 次查询
        long count = hits.compute(ip, (k, prev) -> prev == null || now - prev > 60_000L ? 1L : prev + 1L);
        if (count > 30) {
            return ResponseEntity.status(429).body(Map.of(
                    "found", false,
                    "message", "查询过于频繁，请稍后再试"));
        }
        if (code == null || !code.trim().matches(CODE_PATTERN)) {
            return ResponseEntity.badRequest().body(Map.of(
                    "found", false,
                    "message", "请输入有效的注册申请 ID"));
        }

        Map<String, Object> row = accounts.findApplicationByCode(code.trim());
        if (row == null) {
            return ResponseEntity.ok(Map.of(
                    "found", false,
                    "message", "未查询到对应的申请记录，请核对注册申请 ID"));
        }

        Object created = row.get("created_at");
        Instant submittedAt = null;
        if (created instanceof java.sql.Timestamp ts) {
            submittedAt = ts.toInstant();
        } else if (created instanceof java.time.OffsetDateTime odt) {
            submittedAt = odt.toInstant();
        } else if (created != null) {
            try {
                submittedAt = Instant.parse(created.toString());
            } catch (Exception ignored) {
                submittedAt = null;
            }
        }
        boolean pending = submittedAt != null
                && Duration.between(submittedAt, Instant.now()).compareTo(REVIEW_WINDOW) < 0;

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("found", true);
        body.put("code", code.trim());
        body.put("status", pending ? "pending" : "approved");
        body.put("statusText", pending ? "审核中" : "已通过");
        body.put("message", pending
                ? "申请已受理，信息核验中，请稍后再次查询"
                : "注册申请已通过审核，请使用账号登录");
        if (submittedAt != null) {
            body.put("submittedAt", submittedAt.toString());
        }
        return ResponseEntity.ok(body);
    }
}
