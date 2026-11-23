package com.nm.core.config;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.env.Environment;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 统一安全响应头。
 *
 * <p>覆盖 OWASP 建议的基础头：禁止 MIME 嗅探、拒绝被 iframe 嵌套（防点击劫持）、
 * 限制 Referrer 泄露、CSP 收敛脚本与表单来源、HTTPS 请求下发 HSTS。</p>
 *
 * <p>CSP 说明：页面为手写 HTML 且含内联 <code>&lt;script&gt;/&lt;style&gt;</code>，
 * 以及 Cloudflare Turnstile 的远端脚本，因此放行 <code>'unsafe-inline'</code> 与
 * <code>challenges.cloudflare.com</code>；<code>frame-ancestors 'none'</code> 仍严格生效。</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    private static final String CSP = String.join("; ",
            "default-src 'self'",
            "base-uri 'self'",
            "object-src 'none'",
            "img-src 'self' data:",
            "font-src 'self' data:",
            "style-src 'self' 'unsafe-inline'",
            "script-src 'self' 'unsafe-inline' https://challenges.cloudflare.com",
            "connect-src 'self' https://challenges.cloudflare.com",
            "frame-src https://challenges.cloudflare.com",
            "form-action 'self'",
            "frame-ancestors 'none'");

    private final boolean hstsEnabled;

    public SecurityHeadersFilter(Environment environment) {
        this.hstsEnabled = environment.getProperty("app.hsts-enabled", Boolean.class, true);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", CSP);
        response.setHeader("Permissions-Policy",
                "geolocation=(), microphone=(), camera=(), payment=()");

        if (hstsEnabled && isHttps(request)) {
            response.setHeader("Strict-Transport-Security", "max-age=31536000; includeSubDomains");
        }
        chain.doFilter(request, response);
    }

    /** 反向代理场景下通过 Forwarded 头判断原始请求是否为 HTTPS。 */
    private static boolean isHttps(HttpServletRequest request) {
        if (request.isSecure()) {
            return true;
        }
        String proto = request.getHeader("X-Forwarded-Proto");
        if (proto != null && !proto.isBlank()) {
            return "https".equalsIgnoreCase(proto.split(",")[0].trim());
        }
        String forwarded = request.getHeader("Forwarded");
        return forwarded != null && forwarded.toLowerCase().contains("proto=https");
    }
}
