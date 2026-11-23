package com.nm.core.account;

import java.util.Map;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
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

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@RequestBody LoginRequest req) {
        AccountService.LoginResult result = accounts.login(req.username(), req.password());
        if (!result.success()) {
            return ResponseEntity.status(401).body(Map.of("error", result.message()));
        }
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, result.token())
                .httpOnly(true).path("/").sameSite("Lax").maxAge(7 * 24 * 3600).build();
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
        ResponseCookie cookie = ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true).path("/").maxAge(0).build();
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(Map.of("message", "已退出登录"));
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
