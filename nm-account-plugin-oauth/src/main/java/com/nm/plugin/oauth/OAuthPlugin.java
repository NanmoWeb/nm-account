package com.nm.plugin.oauth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.nm.plugin.api.Plugin;
import com.nm.plugin.api.PluginContext;

import org.springframework.http.ResponseCookie;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * OAuth2 验证服务器插件 —— 以插件形式提供完整 OAuth2 授权码流程：
 *
 * <ul>
 *   <li>GET  /oauth/authorize — 授权端点：未登录跳转登录页，已登录渲染
 *        Google 风格的授权确认界面（consent page）</li>
 *   <li>POST /oauth/authorize — 用户在确认页提交"继续/取消"</li>
 *   <li>POST /oauth/token — 令牌端点（授权码换 access_token）</li>
 *   <li>GET  /oauth/userinfo — 资源端点（Bearer token 换用户信息）</li>
 * </ul>
 *
 * <p>职责边界：本插件自持 oauth_* 表的读写；只通过 PluginContext 获取
 * 数据源与配置，不依赖宿主任何业务类。浏览器身份沿用核心会话表
 * access_token（nm_token Cookie 或 Authorization: Bearer）。</p>
 */
public class OAuthPlugin implements Plugin {

    private JdbcTemplate jdbc;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
    private int tokenTtlHours = 2;

    @Override
    public String id() {
        return "oauth-server";
    }

    @Override
    public String name() {
        return "OAuth 验证服务器";
    }

    @Override
    public String version() {
        return "1.0.0";
    }

    @Override
    public void init(PluginContext ctx) {
        this.jdbc = new JdbcTemplate(ctx.getDataSource());
        this.tokenTtlHours = Integer.parseInt(
                ctx.getConfig().getOrDefault("token-ttl-hours", "2"));

        ctx.log("OAuth 插件初始化: token TTL = " + tokenTtlHours + "h");

        // ---- GET /oauth/authorize : 校验请求 → 未登录跳登录页 / 已登录渲染确认页 ----
        ctx.registerRoute("/oauth/authorize", "GET", request -> {
            String clientId = request.param("client_id").orElse(null);
            String redirectUri = request.param("redirect_uri").orElse(null);
            String responseType = request.param("response_type").orElse("");
            String state = request.param("state").orElse("");

            if (clientId == null || redirectUri == null || !"code".equals(responseType)) {
                return ServerResponse.status(400)
                        .contentType(org.springframework.http.MediaType.TEXT_HTML)
                        .body(errorPage("授权请求不完整",
                                "这次授权请求缺少必要参数：需要提供 client_id 与 redirect_uri，"
                                        + "且 response_type 必须为 code。请从需要登录的应用重新发起登录。",
                                "返回首页", "/", null, null));
            }
            Map<String, Object> client = lookupClient(clientId);
            if (client == null || !redirectUriAllowed(client, redirectUri)) {
                return ServerResponse.status(400)
                        .contentType(org.springframework.http.MediaType.TEXT_HTML)
                        .body(errorPage("无法识别这个应用",
                                "授权请求中的 client_id 未在账号站登记，或该应用登记的回调地址与"
                                        + "请求中的 redirect_uri 不一致。回调地址需与应用管理员在"
                                        + " oauth_client 表登记的完全一致（支持逗号分隔多个）。",
                                "返回首页", "/", null, null));
            }

            // 资源所有者身份：核心 Cookie 会话或 Bearer
            String username = resolveSessionUser(request);
            if (username == null) {
                // Google 同款行为：跳转登录页并携带回跳地址
                String here = "/oauth/authorize?client_id=" + enc(clientId)
                        + "&redirect_uri=" + enc(redirectUri)
                        + "&response_type=code&state=" + enc(state);
                return ServerResponse.temporaryRedirect(
                        URI.create("/login.html?redirect=" + enc(here))).build();
            }

            Map<String, Object> user = jdbc.queryForList(
                    "SELECT username, email FROM nm_user WHERE username = ?", username)
                    .stream().findFirst().orElse(null);
            if (user == null) {
                // 会话令牌仍有效但账号已不存在：提示重新登录并清除失效 Cookie
                String here = "/oauth/authorize?client_id=" + enc(clientId)
                        + "&redirect_uri=" + enc(redirectUri)
                        + "&response_type=code&state=" + enc(state);
                ResponseCookie clear = ResponseCookie.from("nm_token", "")
                        .httpOnly(true).path("/").maxAge(0).build();
                return ServerResponse.status(401)
                        .header("Set-Cookie", clear.toString())
                        .contentType(org.springframework.http.MediaType.TEXT_HTML)
                        .body(errorPage("登录状态已失效",
                                "当前登录会话已过期或账号已不存在，请重新登录后继续授权。",
                                "重新登录", "/login.html?redirect=" + enc(here),
                                "返回首页", "/"));
            }
            return ServerResponse.ok().contentType(org.springframework.http.MediaType.TEXT_HTML)
                    .body(consentPage(client, user, redirectUri, state));
        });

        // ---- POST /oauth/authorize : 确认页提交（继续 / 取消） ----
        ctx.registerRoute("/oauth/authorize", "POST", request -> {
            Map<String, String> form = parseForm(request.body(String.class));
            String clientId = form.get("client_id");
            String redirectUri = form.get("redirect_uri");
            String state = form.getOrDefault("state", "");

            Map<String, Object> client = lookupClient(clientId);
            if (client == null || redirectUri == null || !redirectUriAllowed(client, redirectUri)) {
                return ServerResponse.status(400)
                        .contentType(org.springframework.http.MediaType.TEXT_HTML)
                        .body(errorPage("无法识别这个应用",
                                "授权请求中的 client_id 未在账号站登记，或该应用登记的回调地址与"
                                        + "请求中的 redirect_uri 不一致。回调地址需与应用管理员在"
                                        + " oauth_client 表登记的完全一致（支持逗号分隔多个）。",
                                "返回首页", "/", null, null));
            }
            String username = resolveSessionUser(request);
            if (username == null) {
                String here = "/oauth/authorize?client_id=" + enc(clientId)
                        + "&redirect_uri=" + enc(redirectUri)
                        + "&response_type=code&state=" + enc(state);
                return ServerResponse.status(401)
                        .contentType(org.springframework.http.MediaType.TEXT_HTML)
                        .body(errorPage("登录状态已过期",
                                "从打开授权页到确认之间登录已失效，请重新登录后继续授权。",
                                "重新登录", "/login.html?redirect=" + enc(here),
                                "返回首页", "/"));
            }

            String sep = redirectUri.contains("?") ? "&" : "?";
            // 必须用 303 See Other：确认页是表单 POST，307 会让浏览器保持 POST 重放到回调地址，
            // 导致回调端（如 Halo 插件）只接受 GET 时直接 404。
            if (!"approve".equals(form.get("action"))) {
                return ServerResponse.seeOther(URI.create(
                        redirectUri + sep + "error=access_denied&state=" + enc(state))).build();
            }
            // 签发授权码（10 分钟有效，一次性）
            String code = UUID.randomUUID().toString().replace("-", "");
            jdbc.update("INSERT INTO oauth_code(code, client_id, username, redirect_uri, expires_at) "
                            + "VALUES (?,?,?,?, now() + interval '10 minutes')",
                    code, clientId, username, redirectUri);
            return ServerResponse.seeOther(URI.create(
                    redirectUri + sep + "code=" + code + "&state=" + enc(state))).build();
        });

        // ---- POST /oauth/token ----
        ctx.registerRoute("/oauth/token", "POST", request -> {
            Map<String, String> form = parseForm(request.body(String.class));
            String grantType = form.getOrDefault("grant_type", "");
            String code = form.get("code");
            String clientId = form.get("client_id");
            String clientSecret = form.get("client_secret");
            String redirectUri = form.get("redirect_uri");

            if (!"authorization_code".equals(grantType) || code == null) {
                return ServerResponse.badRequest().body(Map.of("error", "unsupported_grant_type"));
            }
            Map<String, Object> client = lookupClient(clientId);
            if (client == null
                    || !encoder.matches(clientSecret == null ? "" : clientSecret,
                                        String.valueOf(client.get("client_secret")))) {
                return ServerResponse.status(401).body(Map.of("error", "invalid_client"));
            }
            List<Map<String, Object>> codes = jdbc.queryForList(
                    "SELECT username, redirect_uri FROM oauth_code "
                            + "WHERE code = ? AND client_id = ? AND expires_at > now()",
                    code, clientId);
            if (codes.isEmpty()) {
                return ServerResponse.status(400).body(Map.of("error", "invalid_grant"));
            }
            if (!String.valueOf(codes.get(0).get("redirect_uri")).equals(redirectUri)) {
                return ServerResponse.status(400).body(Map.of("error", "invalid_grant",
                        "error_description", "redirect_uri 不匹配"));
            }
            jdbc.update("DELETE FROM oauth_code WHERE code = ?", code);
            String username = String.valueOf(codes.get(0).get("username"));

            String accessToken = UUID.randomUUID().toString().replace("-", "");
            jdbc.update("INSERT INTO oauth_access_token(token, username, client_id, expires_at) "
                            + "VALUES (?,?,?, now() + ?::interval)",
                    accessToken, username, clientId, tokenTtlHours + " hours");

            return ServerResponse.ok().body(Map.of(
                    "access_token", accessToken,
                    "token_type", "Bearer",
                    "expires_in", tokenTtlHours * 3600,
                    "scope", "read"));
        });

        // ---- GET /oauth/userinfo ----
        ctx.registerRoute("/oauth/userinfo", "GET", request -> {
            String auth = request.headers().asHttpHeaders().getFirst("Authorization");
            String token = auth != null && auth.startsWith("Bearer ") ? auth.substring(7) : null;
            if (token == null) {
                return ServerResponse.status(401).body(Map.of("error", "invalid_token"));
            }
            List<Map<String, Object>> tokens = jdbc.queryForList(
                    "SELECT username FROM oauth_access_token WHERE token = ? AND expires_at > now()", token);
            if (tokens.isEmpty()) {
                return ServerResponse.status(401).body(Map.of("error", "invalid_token"));
            }
            String username = String.valueOf(tokens.get(0).get("username"));
            List<Map<String, Object>> users = jdbc.queryForList(
                    "SELECT id, username, email, real_name FROM nm_user WHERE username = ?", username);
            if (users.isEmpty()) {
                return ServerResponse.status(401).body(Map.of("error", "invalid_token"));
            }
            return ServerResponse.ok().body(users.get(0));
        });
    }

    /* ---------- 辅助 ---------- */

    /**
     * 校验回调地址是否被允许。
     *
     * <p>oauth_client.redirect_uri 支持用英文逗号登记多个回调地址（例如同一插件经
     * 不同入口访问时的回调），命中任意一个即通过。</p>
     */
    private boolean redirectUriAllowed(Map<String, Object> client, String redirectUri) {
        Object registered = client.get("redirect_uri");
        if (registered == null || redirectUri == null) {
            return false;
        }
        for (String candidate : String.valueOf(registered).split(",")) {
            if (candidate.trim().equals(redirectUri)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Object> lookupClient(String clientId) {
        if (clientId == null) {
            return null;
        }
        return jdbc.queryForList(
                "SELECT client_id, client_secret, redirect_uri, client_name FROM oauth_client WHERE client_id = ?",
                clientId).stream().findFirst().orElse(null);
    }

    /** 复用核心会话表 access_token 判断资源所有者身份（Cookie 或 Bearer）。 */
    private String resolveSessionUser(ServerRequest request) {
        String token = null;
        String auth = request.headers().asHttpHeaders().getFirst("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            token = auth.substring(7);
        } else {
            jakarta.servlet.http.Cookie cookie = request.cookies().getFirst("nm_token");
            if (cookie != null) {
                token = cookie.getValue();
            }
        }
        if (token == null) {
            return null;
        }
        List<String> users = jdbc.queryForList(
                "SELECT username FROM access_token WHERE token = ? AND expires_at > now()",
                String.class, token);
        return users.isEmpty() ? null : users.get(0);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> form = new java.util.HashMap<>();
        if (body != null) {
            for (String pair : body.split("&")) {
                int idx = pair.indexOf('=');
                if (idx > 0) {
                    form.put(java.net.URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8),
                             java.net.URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8));
                }
            }
        }
        return form;
    }

    /** 新版 Google 风格的授权确认页（左品牌 + 右授权信息，双栏卡片）。 */
    private String consentPage(Map<String, Object> client, Map<String, Object> user,
                               String redirectUri, String state) {
        // 客户端展示名优先从 Halo 站点读取（RSS 频道标题 = 站点名），失败回退 oauth_client.client_name
        String appName = resolveAppName(client, redirectUri);
        String username = String.valueOf(user.get("username"));
        String clientId = String.valueOf(client.get("client_id"));
        // 切换账号：退出后回到登录页，登录成功再回跳本授权页
        String authorizeHere = "/oauth/authorize?client_id=" + enc(clientId)
                + "&redirect_uri=" + enc(redirectUri)
                + "&response_type=code&state=" + enc(state);
        String switchUrl = "/login.html?redirect=" + enc(authorizeHere);
        // 用占位符替换而非 String.formatted：模板含 CSS 的 % 与内联 SVG 的 %3C，
        // 直接格式化会把 %3C 解析成 %c 导致 IllegalFormatConversionException。
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>登录 - {{appName}}</title>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0;
      font-family: Roboto, "PingFang SC", "Microsoft YaHei", Arial, sans-serif; }
  body { min-height: 100vh; background: #f0f4f9; display: flex; align-items: center;
         justify-content: center; padding: 32px 20px; color: #1f1f1f; }
  .shell { width: 100%; max-width: 1040px; }
  .card { background: #fff; border-radius: 28px; padding: 48px 56px 40px;
          display: grid; grid-template-columns: 1fr 1fr; gap: 56px; align-items: start; }
  /* 左栏：品牌 + 账号 */
  .brand { font-size: 34px; font-weight: 500; letter-spacing: -.5px; margin-bottom: 26px; }
  .brand span { display: inline-block; }
  .brand .g1 { color: #4285f4; } .brand .g2 { color: #ea4335; }
  .brand .g3 { color: #fbbc05; } .brand .g4 { color: #34a853; }
  h1 { font-size: 44px; font-weight: 400; letter-spacing: -.5px; margin-bottom: 26px; }
  .account-wrap { position: relative; display: inline-block; }
  .account { display: inline-flex; align-items: center; gap: 10px; border: 1px solid #dadce0;
             border-radius: 999px; padding: 6px 16px 6px 6px; background: #fff;
             font: inherit; color: inherit; cursor: pointer; text-align: left; }
  .account:hover { background: #f8fafd; box-shadow: 0 1px 2px rgba(60,64,67,.15); }
  .avatar { width: 30px; height: 30px; border-radius: 50%; background: #c2d7fb; color: #1a3c8a;
            display: flex; align-items: center; justify-content: center;
            font-size: 14px; font-weight: 600; flex: 0 0 auto; }
  .account .who { font-size: 14px; color: #1f1f1f; }
  .account .who small { color: #5e5e5e; font-size: 13px; }
  .account .caret { color: #5e5e5e; font-size: 11px; transition: transform .15s ease; }
  .account-wrap.open .account .caret { transform: rotate(180deg); }
  /* 账号下拉菜单 */
  .account-menu { position: absolute; top: calc(100% + 8px); left: 0; min-width: 300px;
                  background: #fff; border: 1px solid #dadce0; border-radius: 18px;
                  box-shadow: 0 8px 28px rgba(60,64,67,.18); padding: 8px; z-index: 20; }
  .account-menu[hidden] { display: none; }
  .account-item { display: flex; align-items: center; gap: 12px; padding: 10px 12px;
                  border-radius: 12px; color: #1f1f1f; text-decoration: none;
                  font-size: 14px; cursor: pointer; }
  .account-item:hover { background: #f1f3f4; }
  .account-item .who small { color: #5e5e5e; font-size: 13px; }
  .account-item .check { margin-left: auto; color: #1a73e8; font-weight: 700; }
  .account-item .avatar.ghost { background: #f1f3f4; color: #5e5e5e; font-weight: 500;
                                font-size: 18px; }
  .account-divider { height: 1px; background: #e8eaed; margin: 6px 4px; }
  /* 右栏：说明 + 权限 + 按钮 */
  .notice { display: flex; gap: 12px; background: #d3e3fd; border-radius: 14px;
            padding: 16px 18px; font-size: 14px; line-height: 1.5; color: #0b2f6b; }
  .notice .i { flex: 0 0 auto; width: 18px; height: 18px; border-radius: 50%;
               background: #0b57d0; color: #fff; font-size: 12px; font-weight: 700;
               display: flex; align-items: center; justify-content: center; margin-top: 1px; }
  .step { font-size: 16px; margin: 26px 0 14px; }
  .perms { display: flex; flex-direction: column; gap: 12px; margin-bottom: 30px; }
  .perm { display: flex; gap: 10px; align-items: flex-start; font-size: 14px; color: #444746; }
  .perm .tick { flex: 0 0 auto; width: 18px; height: 18px; margin-top: 1px;
                color: #1a73e8; font-weight: 700; }
  form { display: flex; align-items: center; justify-content: flex-end; gap: 8px;
         border-top: 1px solid #e8eaed; padding-top: 22px; }
  button { border: none; cursor: pointer; font-size: 14px; border-radius: 999px; }
  .deny { background: transparent; color: #0b57d0; padding: 10px 18px; }
  .deny:hover { background: #f1f6fe; }
  .approve { background: #0b57d0; color: #fff; padding: 11px 26px; font-weight: 500; }
  .approve:hover { background: #0a4bb8; box-shadow: 0 1px 3px rgba(60,64,67,.3); }
  .foot { display: flex; align-items: center; justify-content: space-between;
          margin-top: 22px; padding: 0 8px; font-size: 12px; color: #5e5e5e; }
  .foot .lang { display: inline-flex; align-items: center; gap: 6px; }
  .lang select { appearance: none; -webkit-appearance: none; border: none; background: transparent;
                 color: #5e5e5e; font: inherit; font-size: 12px; padding: 4px 2px;
                 cursor: pointer; outline: none; border-radius: 6px; }
  .lang select:hover, .lang select:focus { color: #1f1f1f; }
  .lang .caret { font-size: 9px; color: #5e5e5e; pointer-events: none; }
  @media (max-width: 780px) {
    .card { grid-template-columns: 1fr; gap: 30px; padding: 32px 26px 28px; border-radius: 20px; }
    h1 { font-size: 32px; }
    form { justify-content: space-between; }
  }
</style>
</head>
<body>
<div class="shell">
  <div class="card">
    <div class="left">
      <div class="brand"><span class="g1">N</span><span class="g2">M</span><span class="g3"> </span><span class="g4">Account</span></div>
      <h1>欢迎</h1>
      <div class="account-wrap" id="accountWrap">
        <button type="button" class="account" id="accountBtn" aria-haspopup="menu" aria-expanded="false">
          <div class="avatar">{{avatar}}</div>
          <div class="who">{{username}} <small>· NM Account</small></div>
          <div class="caret">▾</div>
        </button>
        <div class="account-menu" id="accountMenu" role="menu" hidden>
          <div class="account-item" role="menuitem" aria-current="true" tabindex="0">
            <div class="avatar">{{avatar}}</div>
            <div class="who">{{username}} <small>· NM Account</small></div>
            <div class="check">✓</div>
          </div>
          <div class="account-divider"></div>
          <a class="account-item" href="{{switchUrl}}" id="switchAccount" role="menuitem">
            <div class="avatar ghost">+</div>
            <div class="who">登录其他账号</div>
          </a>
        </div>
      </div>
    </div>
    <div class="right">
      <div class="notice">
        <div class="i">i</div>
        <div>「{{appName}}」希望获取您的 NM Account 账号信息，请确认后继续。</div>
      </div>
      <div class="step">如需继续操作，请先验证您的身份</div>
      <div class="perms">
        <div class="perm"><div class="tick">✓</div><div>您的姓名</div></div>
        <div class="perm"><div class="tick">✓</div><div>您的基本账号资料</div></div>
      </div>
      <form method="post" action="/oauth/authorize">
        <input type="hidden" name="client_id" value="{{clientId}}">
        <input type="hidden" name="redirect_uri" value="{{redirectUri}}">
        <input type="hidden" name="state" value="{{state}}">
        <button class="deny" name="action" value="deny" formnovalidate>取消</button>
        <button class="approve" name="action" value="approve">继续</button>
      </form>
    </div>
  </div>
  <div class="foot">
    <div class="lang">
      <select id="langSelect" aria-label="语言">
        <option value="zh-cn" selected>简体中文</option>
      </select>
      <span class="caret">▾</span>
    </div>
  </div>
</div>
<script>
  (function () {
    var wrap = document.getElementById('accountWrap');
    var btn = document.getElementById('accountBtn');
    var menu = document.getElementById('accountMenu');
    var switchLink = document.getElementById('switchAccount');

    function setOpen(open) {
      if (!wrap || !menu || !btn) { return; }
      menu.hidden = !open;
      wrap.classList.toggle('open', open);
      btn.setAttribute('aria-expanded', open ? 'true' : 'false');
    }

    if (btn && menu && wrap) {
      btn.addEventListener('click', function (e) {
        e.stopPropagation();
        setOpen(menu.hidden);
      });
      document.addEventListener('click', function () { setOpen(false); });
      document.addEventListener('keydown', function (e) {
        if (e.key === 'Escape') { setOpen(false); }
      });
      menu.addEventListener('click', function (e) { e.stopPropagation(); });
    }

    // 「登录其他账号」：先退出当前会话，再回到登录页（登录后回跳本授权页）
    if (switchLink) {
      switchLink.addEventListener('click', function (e) {
        e.preventDefault();
        var target = switchLink.getAttribute('href');
        fetch('/api/logout', { method: 'POST', credentials: 'same-origin' })
          .catch(function () {})
          .then(function () { window.location.href = target; });
      });
    }
  })();
</script>
</body>
</html>
""".replace("{{appName}}", esc(appName))
                .replace("{{avatar}}", esc(initialOf(username)))
                .replace("{{username}}", esc(username))
                .replace("{{switchUrl}}", esc(switchUrl))
                .replace("{{clientId}}", esc(clientId))
                .replace("{{redirectUri}}", esc(redirectUri))
                .replace("{{state}}", esc(state));
    }

    /** 站点名缓存：origin → (站点名, 过期时间)，10 分钟刷新一次，避免授权页每次外呼 Halo。 */
    private static final long SITE_NAME_TTL_MS = 10 * 60 * 1000L;
    private final java.util.concurrent.ConcurrentHashMap<String, CachedSiteName>
            siteNameCache = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.net.http.HttpClient siteNameHttp = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(3)).build();

    private record CachedSiteName(String name, long expiresAt) {
    }

    /**
     * 解析客户端展示名：优先从 Halo 站点读取（RSS 频道标题 = 站点名，
     * 例如「2907基地」），读取失败回退 oauth_client.client_name，再回退 client_id。
     */
    private String resolveAppName(Map<String, Object> client, String redirectUri) {
        String fallback = fallbackAppName(client);
        String origin = originOf(redirectUri);
        if (origin == null) {
            return fallback;
        }
        long now = System.currentTimeMillis();
        CachedSiteName cached = siteNameCache.get(origin);
        if (cached != null && cached.expiresAt() > now) {
            return cached.name() != null ? cached.name() : fallback;
        }
        String name = fetchSiteTitle(origin);
        siteNameCache.put(origin, new CachedSiteName(name, now + SITE_NAME_TTL_MS));
        return name != null ? name : fallback;
    }

    private String fallbackAppName(Map<String, Object> client) {
        Object name = client.get("client_name");
        String s = name == null ? "" : String.valueOf(name).trim();
        if (s.isEmpty()) {
            s = String.valueOf(client.get("client_id"));
        }
        return s;
    }

    private String originOf(String redirectUri) {
        try {
            URI uri = URI.create(redirectUri);
            if (uri.getScheme() == null || uri.getAuthority() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** 从站点 RSS 频道标题读取站点名（3s 超时，任何失败返回 null 走回退）。 */
    private String fetchSiteTitle(String origin) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(origin + "/rss.xml"))
                    .timeout(java.time.Duration.ofSeconds(3))
                    .header("Accept", "application/rss+xml, application/xml, text/xml")
                    .GET().build();
            HttpResponse<String> response = siteNameHttp
                    .send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return null;
            }
            String body = response.body();
            int start = body.indexOf("<title>");
            int end = body.indexOf("</title>");
            if (start < 0 || end <= start) {
                return null;
            }
            String title = body.substring(start + "<title>".length(), end).trim();
            return title.isEmpty() ? null : title;
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * 卡片式人性化错误页：替代裸 JSON（如 {"error":"unauthorized"}），
     * title + 说明文案 + 主/次操作按钮（label 为 null 时省略对应按钮）。
     */
    private String errorPage(String title, String message,
                             String primaryLabel, String primaryHref,
                             String secondaryLabel, String secondaryHref) {
        String primary = primaryLabel == null ? "" : """
            <a class="primary" href="{{primaryHref}}">{{primaryLabel}}</a>""";
        String secondary = secondaryLabel == null ? "" : """
            <a class="ghost" href="{{secondaryHref}}">{{secondaryLabel}}</a>""";
        return """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>{{title}} - NM Account</title>
<style>
  * { box-sizing: border-box; margin: 0; padding: 0;
      font-family: Roboto, "PingFang SC", "Microsoft YaHei", Arial, sans-serif; }
  body { min-height: 100vh; background: #f0f4f9; display: flex; align-items: center;
         justify-content: center; padding: 24px; color: #1f1f1f; }
  .card { width: min(460px, 100%); background: #fff; border-radius: 16px;
          box-shadow: 0 10px 40px rgba(15,23,42,.10); padding: 34px 32px; text-align: center; }
  .icon { width: 56px; height: 56px; margin: 0 auto 18px; border-radius: 50%;
          background: #d3e3fd; color: #0b57d0; display: flex; align-items: center;
          justify-content: center; font-size: 28px; font-weight: 700; }
  h1 { font-size: 19px; margin: 0 0 12px; }
  p { margin: 0; color: #4b5563; font-size: 14px; line-height: 1.8; }
  .actions { display: flex; gap: 12px; justify-content: center; margin-top: 26px; }
  a { text-decoration: none; padding: 10px 20px; border-radius: 10px; font-size: 14px;
      font-weight: 600; }
  .primary { background: #0b57d0; color: #fff; }
  .primary:hover { background: #0a4bb8; }
  .ghost { border: 1px solid #e2e8f0; color: #374151; }
  .ghost:hover { background: #f8fafc; }
</style>
</head>
<body>
<div class="card">
  <div class="icon">i</div>
  <h1>{{title}}</h1>
  <p>{{message}}</p>
  <div class="actions">{{primary}}{{secondary}}</div>
</div>
</body>
</html>
"""
                .replace("{{title}}", esc(title))
                .replace("{{message}}", esc(message))
                .replace("{{primary}}", primary)
                .replace("{{secondary}}", secondary)
                .replace("{{primaryHref}}", esc(primaryHref == null ? "/" : primaryHref))
                .replace("{{primaryLabel}}", esc(primaryLabel == null ? "" : primaryLabel))
                .replace("{{secondaryHref}}", esc(secondaryHref == null ? "/" : secondaryHref))
                .replace("{{secondaryLabel}}", esc(secondaryLabel == null ? "" : secondaryLabel));
    }

    /** 取首字符并大写，用于头像占位。 */
    private static String initialOf(String value) {
        if (value == null || value.isEmpty()) {
            return "?";
        }
        return value.substring(0, 1).toUpperCase();
    }

    /** HTML 转义，避免用户名/状态参数注入。 */
    private static String esc(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
