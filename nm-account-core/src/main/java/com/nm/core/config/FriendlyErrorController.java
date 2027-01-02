package com.nm.core.config;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;

import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 统一错误页：替换 Spring Boot 默认的 Whitelabel Error Page。
 *
 * <p>浏览器（Accept 含 text/html）看到的是与站点同风格的提示页；
 * 接口调用方（Accept 为 JSON 或 /api/**）继续拿到结构化 JSON。</p>
 */
@RestController
public class FriendlyErrorController implements ErrorController {

    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @RequestMapping("/error")
    public ResponseEntity<?> handleError(HttpServletRequest request) {
        int status = resolveStatus(request);
        String path = resolvePath(request);
        String message = friendlyMessage(status);
        String trace = resolveTrace(request);

        if (wantsHtml(request)) {
            return ResponseEntity.status(status)
                    .contentType(MediaType.TEXT_HTML)
                    .body(htmlPage(status, message, path, trace));
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("success", false);
        body.put("status", status);
        body.put("error", message);
        body.put("path", path);
        if (trace != null) {
            body.put("trace", trace);
        }
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }

    private int resolveStatus(HttpServletRequest request) {
        Object code = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        if (code instanceof Integer integer) {
            return integer;
        }
        if (code != null) {
            try {
                return Integer.parseInt(String.valueOf(code));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return 500;
    }

    private String resolvePath(HttpServletRequest request) {
        Object uri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        return uri == null ? request.getRequestURI() : String.valueOf(uri);
    }

    private String resolveTrace(HttpServletRequest request) {
        Object id = request.getAttribute("traceId");
        return id == null ? null : String.valueOf(id);
    }

    /** 接口请求（/api/** 或显式要 JSON）走 JSON，其余走 HTML。 */
    private boolean wantsHtml(HttpServletRequest request) {
        String path = resolvePath(request);
        if (path != null && path.startsWith("/api/")) {
            return false;
        }
        String accept = request.getHeader("Accept");
        if (accept == null || accept.isBlank() || accept.contains("*/*")) {
            return true;
        }
        String lower = accept.toLowerCase();
        if (lower.contains("text/html")) {
            return true;
        }
        return !lower.contains("application/json");
    }

    private String friendlyMessage(int status) {
        return switch (status) {
            case 400 -> "请求参数有误，请检查后重试";
            case 401 -> "登录状态已失效，请重新登录";
            case 403 -> "没有访问该页面的权限";
            case 404 -> "页面不存在，可能已被移动或删除";
            case 405 -> "请求方式不被支持";
            case 429 -> "操作过于频繁，请稍后再试";
            case 503 -> "服务暂时不可用，请稍后重试";
            default -> status >= 500 ? "服务出错了，请稍后再试" : "请求未能完成";
        };
    }

    private String htmlPage(int status, String message, String path, String trace) {
        String time = OffsetDateTime.now().format(TIME_FORMAT);
        String cta = status == 401 || status == 403
                ? "<a class=\"btn\" href=\"/login.html\">去登录</a>"
                : "<a class=\"btn\" href=\"/\">返回首页</a>";
        String traceRow = trace == null ? "" :
                "<div class=\"meta\"><span>追踪号</span><code>" + escape(trace) + "</code></div>";
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>%d · NM Account</title>
<link rel="icon" href="/img/favicon.ico">
<script src="/theme.js?v=20270102-1"></script>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0;
      font-family: Roboto, "PingFang SC", "Microsoft YaHei", sans-serif; }
  body { min-height: 100vh; display: flex; align-items: center; justify-content: center;
         background: var(--nm-color-bg, #f6f8fa); color: var(--nm-color-text, #202124); padding: 24px; }
  .card { width: 480px; max-width: 100%%; background: var(--nm-color-surface, #fff);
          border: 1px solid var(--nm-color-border, #e6e8eb);
          border-radius: var(--nm-radius-xl, 12px); padding: 40px 36px; text-align: center;
          box-shadow: var(--nm-shadow-sm, 0 8px 28px rgba(32,33,36,.06)); }
  .code { font-size: 56px; font-weight: 600; color: var(--nm-color-primary, #1a73e8); line-height: 1; letter-spacing: 1px; }
  h1 { font-size: 18px; font-weight: 500; margin: 18px 0 8px; }
  p.sub { font-size: 14px; color: var(--nm-color-text-muted, #5f6368); }
  .btn { display: inline-block; margin-top: 24px; padding: 10px 26px; border-radius: var(--nm-radius-sm, 6px);
         background: var(--nm-color-primary, #1a73e8); color: var(--nm-color-on-primary, #fff);
         text-decoration: none; font-size: 14px; }
  .btn:hover { background: var(--nm-color-primary-hover, #1765cc); }
  .meta { margin-top: 22px; padding-top: 16px; border-top: 1px solid var(--nm-color-border-subtle, #f0f1f2);
          font-size: 12px; color: var(--nm-color-text-faint, #80868b); text-align: left; }
  .meta span { display: inline-block; width: 56px; color: var(--nm-color-text-muted, #9aa0a6); }
  .meta code { color: var(--nm-color-text-muted, #5f6368); word-break: break-all; }
</style>
</head>
<body>
  <div class="theme-corner" data-theme-switcher></div>
  <div class="card">
    <div class="code">%d</div>
    <h1>%s</h1>
    <p class="sub">如果你认为这是系统的疏忽，请联系管理员。</p>
    %s
    <div class="meta"><span>访问路径</span><code>%s</code></div>
    <div class="meta"><span>时间</span><code>%s</code></div>
    %s
  </div>
</body>
</html>
""".formatted(status, status, escape(message), cta, escape(path), time, traceRow);
    }

    private String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
