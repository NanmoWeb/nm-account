package run.halo.oauthregister.filter;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.time.ZoneId;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.UriUtils;
import reactor.core.publisher.Mono;
import run.halo.app.security.AdditionalWebFilter;
import run.halo.oauthregister.extension.OAuthBinding;
import run.halo.oauthregister.service.OAuthBindingService;

/**
 * OAuth 对照表管理页面（仅管理员）：
 * <ul>
 *   <li>{@code GET /oauth-bindings} —— 查看 Halo 账户 ↔ 账号站账户对应情况</li>
 *   <li>{@code POST /oauth-bindings/bind} —— 手动绑定已存在的 Halo 账号与账号站账户</li>
 * </ul>
 *
 * <p>手动绑定参数通过查询串传入（haloUsername / oauthUsername / realName），避免读取请求体
 * 与链上其它插件冲突。</p>
 */
@Slf4j
@Component
public class BindingAdminFilter implements AdditionalWebFilter {

    private static final String PAGE_PATH = "/oauth-bindings";
    private static final String BIND_PATH = "/oauth-bindings/bind";
    private static final DateTimeFormatter TIME_FMT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final OAuthBindingService bindingService;

    public BindingAdminFilter(OAuthBindingService bindingService) {
        this.bindingService = bindingService;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        HttpMethod method = exchange.getRequest().getMethod();

        if (HttpMethod.GET.matches(method.name()) && PAGE_PATH.equals(path)) {
            return requireAdmin(exchange)
                .flatMap(state -> switch (state) {
                    case ADMIN -> renderPage(exchange);
                    case ANONYMOUS -> redirectTo(exchange, loginUrl());
                    case NON_ADMIN -> sendForbidden(exchange, "仅管理员可查看 OAuth 对照表");
                });
        }

        if (HttpMethod.POST.matches(method.name()) && BIND_PATH.equals(path)) {
            return requireAdmin(exchange)
                .flatMap(state -> {
                    if (state == AdminState.ANONYMOUS) {
                        return redirectTo(exchange, loginUrl());
                    }
                    if (state == AdminState.NON_ADMIN) {
                        return sendForbidden(exchange, "仅管理员可管理 OAuth 对照表");
                    }
                    var params = exchange.getRequest().getQueryParams();
                    String halo = params.getFirst("haloUsername");
                    String oauth = params.getFirst("oauthUsername");
                    String real = params.getFirst("realName");
                    return bindingService.manualBind(halo, oauth, real)
                        .flatMap(binding -> bindResult(exchange, true,
                            "已绑定：" + binding.getSpec().getHaloUsername()
                                + " ↔ " + binding.getSpec().getOauthUsername()))
                        .onErrorResume(ex -> {
                            log.warn("手动绑定失败: {}", ex.getMessage());
                            return bindResult(exchange, false,
                                ex.getMessage() == null ? "绑定失败" : ex.getMessage());
                        });
                });
        }

        return chain.filter(exchange);
    }

    /* ---------- 权限 ---------- */

    private enum AdminState { ADMIN, ANONYMOUS, NON_ADMIN }

    /** 管理员 = 用户名 admin 或持有 super-admin 角色。 */
    private Mono<AdminState> requireAdmin(ServerWebExchange exchange) {
        return ReactiveSecurityContextHolder.getContext()
            .map(ctx -> ctx.getAuthentication())
            .filter(auth -> auth != null && auth.isAuthenticated())
            .flatMap(this::isAdmin)
            .defaultIfEmpty(AdminState.ANONYMOUS)
            .onErrorReturn(AdminState.ANONYMOUS);
    }

    private Mono<AdminState> isAdmin(Authentication authentication) {
        if (authentication instanceof AnonymousAuthenticationToken) {
            return Mono.just(AdminState.ANONYMOUS);
        }
        if ("admin".equals(authentication.getName())) {
            return Mono.just(AdminState.ADMIN);
        }
        boolean hasSuperRole = authentication.getAuthorities().stream()
            .anyMatch(authority -> {
                String a = authority.getAuthority();
                return a != null && a.contains("super-admin");
            });
        return Mono.just(hasSuperRole ? AdminState.ADMIN : AdminState.NON_ADMIN);
    }

    private String loginUrl() {
        return "/console/login?redirect_uri="
            + UriUtils.encode(PAGE_PATH, StandardCharsets.UTF_8);
    }

    /* ---------- 页面渲染 ---------- */

    private Mono<Void> renderPage(ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        response.getHeaders().setContentType(MediaType.TEXT_HTML);
        response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
        StringBuilder table = new StringBuilder();
        return bindingService.listAll()
            .collectList()
            .flatMap(bindings -> {
                if (bindings.isEmpty()) {
                    table.append("<tr><td colspan=\"5\" class=\"empty\">暂无对照记录"
                        + "（用户完成注册并验证后会自动写入，也可点右上角手动绑定）</td></tr>");
                } else {
                    for (OAuthBinding binding : bindings) {
                        var spec = binding.getSpec();
                        if (spec == null) {
                            continue;
                        }
                        table.append("<tr>")
                            .append("<td class=\"strong\">")
                            .append(escape(spec.getHaloUsername())).append("</td>")
                            .append("<td>").append(escape(spec.getOauthUsername())).append("</td>")
                            .append("<td>").append(spec.getOauthUserId() == null
                                ? "-" : spec.getOauthUserId()).append("</td>")
                            .append("<td>").append(escape(spec.getRealName())).append("</td>")
                            .append("<td>").append(spec.getBoundAt() == null ? "-"
                                : TIME_FMT.format(spec.getBoundAt().atZoneSameInstant(
                                    ZoneId.systemDefault()))).append("</td>")
                            .append("</tr>");
                    }
                }
                String html = pageTemplate(table.toString(), bindings.size(), exchange);
                byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
                response.getHeaders().setContentLength(bytes.length);
                return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
            });
    }

    private String pageTemplate(String tableRows, int count, ServerWebExchange exchange) {
        var query = exchange.getRequest().getQueryParams();
        String message = query.getFirst("msg");
        String error = query.getFirst("error");
        String banner = "";
        if (message != null && !message.isBlank()) {
            banner = "<div class=\"banner ok\">" + escape(message) + "</div>";
        } else if (error != null && !error.isBlank()) {
            banner = "<div class=\"banner err\">" + escape(error) + "</div>";
        }
        return """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>OAuth 账户对照表</title>
            <style>
              :root { color-scheme: light; }
              * { box-sizing: border-box; }
              body { margin:0; padding:32px 16px; background:#f5f6f8;
                     font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC",
                       "Microsoft YaHei",sans-serif; color:#1f2329; }
              .card { max-width:960px; margin:0 auto; background:#fff; border-radius:12px;
                      box-shadow:0 1px 3px rgba(0,0,0,.08); padding:28px 32px; }
              .head { display:flex; align-items:flex-start; justify-content:space-between;
                      gap:16px; }
              h1 { font-size:20px; margin:0 0 4px; }
              .sub { color:#6b7280; font-size:13px; margin:0 0 20px; }
              table { width:100%; border-collapse:collapse; font-size:14px; }
              th,td { text-align:left; padding:10px 12px; border-bottom:1px solid #eceef1;
                      vertical-align:middle; }
              th { color:#6b7280; font-weight:600; font-size:12px; background:#fafbfc; }
              tr:hover td { background:#f8fafc; }
              td.empty { text-align:center; color:#9ca3af; padding:32px 0; }
              td.strong { font-weight:600; }
              .badge { display:inline-block; background:#e8f0fe; color:#1a56db;
                       border-radius:999px; padding:2px 10px; font-size:12px; }
              .btn { border:1px solid #1a56db; background:#1a56db; color:#fff; border-radius:8px;
                     padding:8px 16px; font-size:14px; cursor:pointer; white-space:nowrap; }
              .btn:hover { background:#1746b8; }
              .btn.ghost { background:#fff; color:#1a56db; }
              .banner { margin:0 0 16px; padding:10px 14px; border-radius:8px; font-size:13px; }
              .banner.ok { background:#e6f4ea; color:#137333; }
              .banner.err { background:#fce8e6; color:#c5221f; }
              dialog { border:none; border-radius:12px; padding:0; width:min(440px, 92vw);
                       box-shadow:0 12px 40px rgba(0,0,0,.2); }
              dialog::backdrop { background:rgba(15,23,42,.45); }
              .dlg-body { padding:24px 26px; }
              .dlg-body h2 { font-size:17px; margin:0 0 6px; }
              .dlg-body p.hint { color:#6b7280; font-size:13px; margin:0 0 6px; }
              label { display:block; font-size:13px; color:#374151; margin:14px 0 6px; }
              input { width:100%; padding:9px 12px; border:1px solid #d1d5db; border-radius:8px;
                      font-size:14px; outline:none; }
              input:focus { border-color:#1a56db; box-shadow:0 0 0 3px rgba(26,86,219,.15); }
              .dlg-foot { display:flex; justify-content:flex-end; gap:10px; margin-top:22px; }
              .dlg-error { color:#c5221f; font-size:13px; margin-top:12px; min-height:18px; }
            </style>
            </head>
            <body>
            <div class="card">
              <div class="head">
                <div>
                  <h1>OAuth 账户对照表</h1>
                  <p class="sub">Halo 账户与账号站（NM Account）账户的对应情况，共
                     <span class="badge">{{COUNT}} 条记录</span>。一个账号站账户只能绑定一个 Halo 账号。</p>
                </div>
                <button class="btn" onclick="document.getElementById('bindDialog').showModal()">
                  手动绑定
                </button>
              </div>
              {{BANNER}}
              <table>
                <thead>
                  <tr><th>Halo 用户名</th><th>账号站用户名</th><th>账号站用户 ID</th>
                      <th>真实姓名</th><th>绑定时间</th></tr>
                </thead>
                <tbody>
            {{ROWS}}
                </tbody>
              </table>
            </div>

            <dialog id="bindDialog">
              <form class="dlg-body" id="bindForm">
                <h2>手动绑定</h2>
                <p class="hint">给门禁上线前已注册的 Halo 账号补建对照记录。绑定后该账号站账户不能再注册新博客账号。</p>
                <label for="haloUsername">Halo 用户名</label>
                <input id="haloUsername" name="haloUsername" placeholder="例如 nmkangaroo" required>
                <label for="oauthUsername">账号站用户名（NM Account）</label>
                <input id="oauthUsername" name="oauthUsername" placeholder="账号站登录用户名" required>
                <label for="realName">真实姓名（可选）</label>
                <input id="realName" name="realName" placeholder="用于展示">
                <div class="dlg-error" id="dlgError"></div>
                <div class="dlg-foot">
                  <button type="button" class="btn ghost" onclick="closeBindDialog()">取消</button>
                  <button type="submit" class="btn">确认绑定</button>
                </div>
              </form>
            </dialog>

            <script>
              const dlg = document.getElementById('bindDialog');
              function closeBindDialog() {
                dlg.close();
                document.getElementById('dlgError').textContent = '';
              }
              document.getElementById('bindForm').addEventListener('submit', async (e) => {
                e.preventDefault();
                const params = new URLSearchParams({
                  haloUsername: document.getElementById('haloUsername').value.trim(),
                  oauthUsername: document.getElementById('oauthUsername').value.trim(),
                  realName: document.getElementById('realName').value.trim(),
                });
                const headers = { 'Accept': 'application/json' };
                const m = document.cookie.match(/(?:^|;\\s*)(?:XSRF-TOKEN|CSRF-TOKEN)=([^;]+)/);
                if (m) { headers['X-XSRF-TOKEN'] = decodeURIComponent(m[1]); }
                const resp = await fetch('/oauth-bindings/bind?' + params.toString(),
                  { method: 'POST', headers, credentials: 'same-origin' });
                let data = {};
                try { data = await resp.json(); } catch (err) {}
                if (data.ok) {
                  location.href = '/oauth-bindings?msg=' + encodeURIComponent(data.message || '绑定成功');
                } else {
                  document.getElementById('dlgError').textContent = data.message || '绑定失败，请重试';
                }
              });
            </script>
            </body>
            </html>
            """
            .replace("{{COUNT}}", String.valueOf(count))
            .replace("{{BANNER}}", banner)
            .replace("{{ROWS}}", tableRows);
    }

    private String escape(String value) {
        if (value == null || value.isBlank()) {
            return "-";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;");
    }

    /* ---------- 响应 ---------- */

    /** 绑定结果：请求方接受 JSON 时返回 JSON，否则 303 回列表页并带提示。 */
    private Mono<Void> bindResult(ServerWebExchange exchange, boolean ok, String message) {
        String accept = exchange.getRequest().getHeaders().getFirst(HttpHeaders.ACCEPT);
        boolean wantsJson = accept != null && accept.contains("application/json");
        if (wantsJson) {
            String json = "{\"ok\":" + ok + ",\"message\":\"" + escapeJson(message) + "\"}";
            ServerHttpResponse response = exchange.getResponse();
            response.setStatusCode(ok ? HttpStatus.OK : HttpStatus.BAD_REQUEST);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            response.getHeaders().setContentLength(bytes.length);
            return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
        }
        String key = ok ? "msg" : "error";
        return redirectTo(exchange, PAGE_PATH + "?" + key + "="
            + URLEncoder.encode(message, StandardCharsets.UTF_8));
    }

    private String escapeJson(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "\\r");
    }

    private Mono<Void> redirectTo(ServerWebExchange exchange, String location) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.SEE_OTHER);
        response.getHeaders().set(HttpHeaders.LOCATION, location);
        response.getHeaders().set(HttpHeaders.CONTENT_LENGTH, "0");
        return Mono.empty();
    }

    private Mono<Void> sendForbidden(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.TEXT_HTML);
        byte[] bytes = ("<html><meta charset=\"utf-8\"><body style=\"font-family:sans-serif;"
            + "padding:40px;text-align:center;\"><h2>403</h2><p>"
            + escape(message) + "</p></body></html>").getBytes(StandardCharsets.UTF_8);
        response.getHeaders().setContentLength(bytes.length);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 60;
    }
}
