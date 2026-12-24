package com.nm.core.config;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 统一安全响应头。
 *
 * <p>覆盖 OWASP 建议的基础头：禁止 MIME 嗅探、拒绝被 iframe 嵌套（防点击劫持）、
 * 限制 Referrer 泄露、CSP 收敛脚本与表单来源。</p>
 *
 * <p>HSTS 由反向代理（Nginx / Cloudflare）统一下发，不在应用内设置：
 * 应用多实例部署且可能被内网 HTTP 直连时，由边缘层统一控制更安全、也便于回滚。</p>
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
            // wasm-unsafe-eval：Cap 的人机验证核心库用 WebAssembly 做工作量证明（仅允许编译 wasm，不等于放开 eval）
            "script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval' https://challenges.cloudflare.com",
            "connect-src 'self' https://challenges.cloudflare.com",
            // Cap 的 PoW 线程用 blob: URL 起 Worker；不放行 worker-src 会静默失败（组件显示「出错了」）
            "worker-src 'self' blob:",
            "child-src 'self' blob:",
            "frame-src https://challenges.cloudflare.com",
            // OAuth 授权确认页是普通表单 POST，确认后 303 到客户端登记的回调地址（跨域）。
            // 浏览器会对 form-action 校验每一跳重定向，只写 'self' 会把回调直接拦掉，
            // 表现就是点「继续」后仍停在授权页。回调地址本身已按 oauth_client 登记校验，
            // 这里放行 https（线上）与本地调试用的 localhost / 127.0.0.1。
            "form-action 'self' https: http://localhost:* http://127.0.0.1:*",
            "frame-ancestors 'none'");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", CSP);
        response.setHeader("Permissions-Policy",
                "geolocation=(), microphone=(), camera=(), payment=()");

        chain.doFilter(request, response);
    }
}
