package com.nm.core.account;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 核心账户端点（用户端）。
 * 会话：登录后同时返回 Bearer token 并写入 HttpOnly Cookie（nm_token），
 * 浏览器页面走 Cookie，API/插件调用走 Authorization 头，二者等价。
 */
@RestController
@RequestMapping("/api")
public class AccountController {

    public static final String COOKIE_NAME = "nm_token";

    private final AccountService accounts;
    private final LoginRateLimiter rateLimiter;

    /** 是否给 Cookie 打 Secure 标记（本地 http 调试可用 COOKIE_SECURE=false 关闭）。 */
    private final boolean cookieSecure;

    public AccountController(AccountService accounts, LoginRateLimiter rateLimiter,
                             @Value("${app.cookie-secure:true}") boolean cookieSecure) {
        this.accounts = accounts;
        this.rateLimiter = rateLimiter;
        this.cookieSecure = cookieSecure;
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req, HttpServletRequest request) {
        String clientIp = clientIp(request);
        Optional<Duration> locked = rateLimiter.lockedFor(clientIp, req.username());
        if (locked.isPresent()) {
            long seconds = Math.max(1, locked.get().toSeconds());
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds))
                    .body(Map.of("error",
                            "登录失败次数过多，请在 " + Math.max(1, (seconds + 59) / 60) + " 分钟后再试"));
        }

        AccountService.LoginResult result = accounts.login(req.username(), req.password());
        if (!result.success()) {
            rateLimiter.recordFailure(clientIp, req.username());
            return ResponseEntity.status(401).body(Map.of("error", result.message()));
        }
        rateLimiter.reset(clientIp, req.username());

        ResponseCookie cookie = sessionCookie(result.token(), 7 * 24 * 3600);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(Map.of("token", result.token(),
                             "username", result.username(),
                             "role", accounts.roleOf(result.username()),
                             "message", result.message()));
    }

    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request) {
        accounts.logout(currentToken(request));
        ResponseCookie cookie = sessionCookie("", 0);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(Map.of("message", "已退出登录"));
    }

    /** 统一的会话 Cookie 属性（HttpOnly + SameSite=Lax + Secure）。 */
    private ResponseCookie sessionCookie(String value, long maxAgeSeconds) {
        ResponseCookie.ResponseCookieBuilder builder = ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .path("/")
                .sameSite("Lax")
                .maxAge(maxAgeSeconds);
        if (cookieSecure) {
            builder.secure(true);
        }
        return builder.build();
    }

    /**
     * 解析客户端真实 IP。
     *
     * <p>取值优先级：{@code CF-Connecting-IP} → {@code X-Real-IP} → {@code X-Forwarded-For} 的
     * <b>最后一段</b>（最后一段由我们自己的反向代理追加，客户端无法伪造）→ remoteAddr。</p>
     */
    static String clientIp(HttpServletRequest request) {
        String cloudflare = request.getHeader("CF-Connecting-IP");
        if (cloudflare != null && !cloudflare.isBlank()) {
            return cloudflare.trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            String[] parts = forwarded.split(",");
            return parts[parts.length - 1].trim();
        }
        return request.getRemoteAddr();
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(HttpServletRequest request) {
        String username = currentUser(request);
        if (username == null) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录或会话已过期"));
        }
        return ResponseEntity.ok(accounts.profile(username));
    }

    public record ChangePasswordRequest(String oldPassword, String newPassword) {
    }

    @PostMapping("/me/password")
    public ResponseEntity<?> changePassword(@RequestBody ChangePasswordRequest req,
                                            HttpServletRequest request) {
        String username = currentUser(request);
        if (username == null) {
            return ResponseEntity.status(401).body(Map.of("error", "未登录或会话已过期"));
        }
        AccountService.ChangePasswordResult result =
                accounts.changePassword(username, req.oldPassword(), req.newPassword());
        return ResponseEntity.status(result.success() ? 200 : 400)
                .body(Map.of("success", result.success(), "message", result.message()));
    }

    /** 从 Authorization 头或 Cookie 中提取当前令牌。 */
    public static String currentToken(HttpServletRequest request) {
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            return auth.substring(7);
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) {
                if (COOKIE_NAME.equals(c.getName())) {
                    return c.getValue();
                }
            }
        }
        return null;
    }

    /** 当前登录用户名（无会话返回 null）。 */
    public String currentUser(HttpServletRequest request) {
        return accounts.resolveToken(currentToken(request));
    }
}
