package run.halo.oauthregister.filter;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.security.AdditionalWebFilter;
import run.halo.oauthregister.config.OAuthRegisterSettings;
import run.halo.oauthregister.service.OAuthBindingService;
import run.halo.oauthregister.service.OAuthClientService;
import run.halo.oauthregister.service.OAuthTicketService;
import run.halo.oauthregister.service.OAuthTicketService.AccountIdentity;

/**
 * OAuth 注册门禁：未通过账号站 OAuth 验证时，注册页与注册提交一律强制跳转验证；
 * 验证通过颁发票据（HttpOnly Cookie），注册成功后记录 Halo 账户 ↔ OAuth 账户对照表。
 */
@Slf4j
@Component
public class OAuthRegisterFilter implements AdditionalWebFilter {

    private static final String NATIVE_SIGNUP_PATH = "/signup";
    /** 被拦截时的提示页路径（非 /apis，独立渲染，避免与 CORS 后置处理冲突）。 */
    private static final String BLOCKED_PATH = "/oauth-blocked";
    /** 插件设置值所在 ConfigMap（plugin.yaml 的 spec.configMapName）。 */
    private static final String CONFIG_MAP_NAME = "oauth-register-config";
    private static final String CONFIG_GROUP = "general";
    private static final ObjectMapper MAPPER = new ObjectMapper()
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    private final ReactiveExtensionClient client;
    private final OAuthTicketService ticketService;
    private final OAuthClientService oauthClient;
    private final OAuthBindingService bindingService;

    public OAuthRegisterFilter(ReactiveExtensionClient client,
        OAuthTicketService ticketService,
        OAuthClientService oauthClient,
        OAuthBindingService bindingService) {
        this.client = client;
        this.ticketService = ticketService;
        this.oauthClient = oauthClient;
        this.bindingService = bindingService;
        log.info("[oauth-register] OAuthRegisterFilter Bean 已创建 (constructor)");
    }

    /**
     * 直接读取插件 ConfigMap 的 general 分组并反序列化。
     *
     * <p>相比 ReactiveSettingFetcher，这条路径不依赖设置缓存链，也不受
     * Setting 初始化状态影响，读取失败时回退默认值（门禁自动放行）。</p>
     */
    private Mono<OAuthRegisterSettings> loadSettings() {
        return client.fetch(ConfigMap.class, CONFIG_MAP_NAME)
            .map(cm -> {
                String json = cm.getData() == null ? null : cm.getData().get(CONFIG_GROUP);
                if (json == null || json.isBlank()) {
                    log.warn("[oauth-register] ConfigMap {} 缺少 {} 分组，使用默认设置",
                        CONFIG_MAP_NAME, CONFIG_GROUP);
                    return new OAuthRegisterSettings();
                }
                try {
                    return MAPPER.readValue(json, OAuthRegisterSettings.class);
                } catch (Exception e) {
                    log.error("[oauth-register] 设置 JSON 解析失败，使用默认设置", e);
                    return new OAuthRegisterSettings();
                }
            })
            .switchIfEmpty(Mono.fromSupplier(() -> {
                log.warn("[oauth-register] 未找到 ConfigMap {}，使用默认设置", CONFIG_MAP_NAME);
                return new OAuthRegisterSettings();
            }));
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return loadSettings()
            .flatMap(settings -> {
                String path = exchange.getRequest().getPath().pathWithinApplication().value();
                HttpMethod method = exchange.getRequest().getMethod();
                log.info("[oauth-register] filter hit: {} {} (enabled={}, configured={})",
                    method, path, settings.isEnabledSafely(), settings.isConfigured());

                // 1. OAuth 回调：账号站验证后带 code 回来
                //    GET/POST 都要接管：若授权端用 307 跳转，浏览器会把表单 POST 重放到回调地址，
                //    只放过 GET 会让请求落到主题路由，表现为主題自带 404。
                if ((method == HttpMethod.GET || method == HttpMethod.POST)
                    && OAuthRegisterSettings.CALLBACK_PATH.equals(path)) {
                    return handleCallback(exchange, settings);
                }

                // 拦截提示页：不属 /apis，独立渲染，避免「跳回 OAuth 又无提示」的回环。
                if (method == HttpMethod.GET && BLOCKED_PATH.equals(path)) {
                    return renderBlockedPage(exchange);
                }

                if (!settings.isEnabledSafely() || !settings.isConfigured()) {
                    return chain.filter(exchange);
                }

                // 2. 注册页面：未验证 → 强制跳转账号站验证
                if (method == HttpMethod.GET
                    && matches(path, settings.getRegistrationPagePatternList())
                    && !hasValidTicket(exchange)) {
                    return redirectToAuthorize(exchange, settings);
                }

                // 3. 注册提交：未验证 → 拦截跳转验证；已验证 → 放行并在成功后记录对照表
                if (method == HttpMethod.POST
                    && matches(path, settings.getRegistrationApiPatternList())) {
                    return handleRegistrationSubmit(exchange, chain, settings);
                }

                return chain.filter(exchange);
            })
            .onErrorResume(ex -> {
                log.error("OAuth 注册门禁处理异常", ex);
                return chain.filter(exchange);
            });
    }

    /* ---------- OAuth 回调 ---------- */

    private Mono<Void> handleCallback(ServerWebExchange exchange,
        OAuthRegisterSettings settings) {
        String code = exchange.getRequest().getQueryParams().getFirst("code");
        String state = exchange.getRequest().getQueryParams().getFirst("state");
        String error = exchange.getRequest().getQueryParams().getFirst("error");

        if (error != null && !error.isBlank()) {
            log.info("OAuth 回调返回错误: {}，回跳注册页提示重新验证", error);
            return redirectTo(exchange, redirectTarget(settings, state, false), true);
        }
        if (code == null || code.isBlank()) {
            return redirectTo(exchange, redirectTarget(settings, state, false), true);
        }

        return oauthClient.verify(settings, code, resolveRedirectUri(exchange, settings))
            // 唯一性校验在 OAuth 门禁处完成：一个账号站账户只能注册一个 Halo 账号，
            // 已绑定的账户不再颁发票据，直接拒绝并提示。
            // 注意：拒绝分支返回的是 Mono<Void>（空），绝不能再接 switchIfEmpty，
            // 否则「拒绝」的空结果会被当成「无绑定」而继续颁发票据。
            .flatMap(identity -> bindingService.findByIdentity(identity)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(found -> {
                    if (found.isPresent()) {
                        String boundHalo = found.get().getSpec().getHaloUsername();
                        log.info("OAuth 验证被拒：账号站账户 {}({}) 已绑定 Halo 账号 {}",
                            identity.username(), identity.userId(), boundHalo);
                        return respondRedirect(exchange, blockedUrl(
                            "账号站账户「" + identity.username() + "」已绑定过博客账号「"
                                + boundHalo + "」，一个账户只能注册一个博客账号，请直接登录该账号"));
                    }
                    String ticket = ticketService.create(identity);
                    exchange.getResponse().addCookie(ticketCookie(ticket));
                    return redirectTo(exchange, redirectTarget(settings, state, true), false);
                }))
            .onErrorResume(ex -> {
                log.warn("OAuth 回调处理失败: {}", ex.getMessage());
                return redirectTo(exchange, redirectTarget(settings, state, false), true);
            });
    }

    /** 从 state 中解析验证后要回跳的注册页路径（base64url(next).random），防开放重定向。 */
    private String redirectTarget(OAuthRegisterSettings settings, String state, boolean verified) {
        String next = decodeStateNext(state);
        String base;
        if (next != null && next.startsWith("/") && !next.startsWith("//")) {
            base = next;
        } else {
            base = NATIVE_SIGNUP_PATH;
        }
        if (!verified) {
            return base;
        }
        return base + (base.contains("?") ? "&" : "?") + "verified=1";
    }

    private String decodeStateNext(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        int dot = state.indexOf('.');
        if (dot <= 0) {
            return null;
        }
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(state.substring(0, dot));
            return new String(decoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /* ---------- 强制跳转账号站验证 ---------- */

    private Mono<Void> redirectToAuthorize(ServerWebExchange exchange,
        OAuthRegisterSettings settings) {
        String currentPath = exchange.getRequest().getPath().pathWithinApplication().value();
        String query = exchange.getRequest().getURI().getRawQuery();
        String next = currentPath + (query != null && !query.isBlank() ? "?" + query : "");
        String state = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(next.getBytes(StandardCharsets.UTF_8))
            + "." + Long.toHexString(System.currentTimeMillis());
        String redirectUri = resolveRedirectUri(exchange, settings);
        String authorizeUrl = oauthClient.buildAuthorizeUrl(settings, state, redirectUri);
        log.info("OAuth 注册门禁: {} 未验证，跳转账号站验证（redirect_uri={}）",
            currentPath, redirectUri);
        return redirectTo(exchange, authorizeUrl, false);
    }

    /**
     * 解析本次请求应使用的回调地址。
     *
     * <p>默认跟随访问域名（scheme://host + 回调路径），这样从
     * {@code https://c7.nmkangaroo.top:2907} 进来的访客验证后回到同一入口，
     * 不会被迫跳到配置里写死的公网域名；把设置里的 dynamicRedirect 关掉则始终用配置值。</p>
     */
    private String resolveRedirectUri(ServerWebExchange exchange,
        OAuthRegisterSettings settings) {
        if (!settings.isDynamicRedirectSafely()) {
            return settings.getRedirectUriSafely();
        }
        return oauthClient.resolveSiteRoot(exchange) + OAuthRegisterSettings.CALLBACK_PATH;
    }

    /* ---------- 注册提交 ---------- */

    private Mono<Void> handleRegistrationSubmit(ServerWebExchange exchange,
        WebFilterChain chain, OAuthRegisterSettings settings) {
        String ticket = ticketToken(exchange);
        AccountIdentity identity = ticketService.get(ticket);
        if (identity == null) {
            clearTicketCookie(exchange);
            return redirectToAuthorize(exchange, settings);
        }

        // 兜底唯一性校验：票据仍在但账户站账户已绑定过 Halo 账号时（例如验证后另行注册），
        // 作废票据并拒绝注册。
        // 同样地，拒绝分支是 Mono<Void>，不能用 switchIfEmpty 兜底（否则会被当成「无绑定」放行）。
        return bindingService.findByIdentity(identity)
            .map(Optional::of)
            .defaultIfEmpty(Optional.empty())
            .flatMap(found -> {
                if (found.isPresent()) {
                    clearTicketCookie(exchange);
                    log.info("注册提交被拒：账号站账户 {} 已绑定 Halo 账号 {}",
                        identity.username(), found.get().getSpec().getHaloUsername());
                    return respondRedirect(exchange, blockedUrl(
                        "账号站账户「" + identity.username() + "」已绑定过博客账号「"
                            + found.get().getSpec().getHaloUsername()
                            + "」，一个账户只能注册一个博客账号，请直接登录该账号"));
                }
                return proceedRegistration(exchange, chain, settings, ticket, identity);
            });
    }

    private Mono<Void> proceedRegistration(ServerWebExchange exchange,
        WebFilterChain chain, OAuthRegisterSettings settings, String ticket,
        AccountIdentity identity) {
        // 浏览器已登录博客账号时提交注册，Halo 会直接返回 403 Access Denied；
        // 这里提前拦截并回到注册页给出可读提示，而不是把裸 403 抛给用户。
        return isBlogAuthenticated()
            .flatMap(authenticated -> authenticated
                ? rejectBecauseSignedIn(exchange, settings)
                : doRegistrationSubmit(exchange, chain, settings, ticket, identity));
    }

    private Mono<Void> rejectBecauseSignedIn(ServerWebExchange exchange,
        OAuthRegisterSettings settings) {
        log.info("注册提交被拒：当前浏览器已登录博客账号，请先退出登录");
        String target = redirectTarget(settings, null, false);
        String location = target + (target.contains("?") ? "&" : "?")
            + "error=" + URLEncoder.encode(
                "当前浏览器已登录博客账号，请先退出登录后再注册", StandardCharsets.UTF_8);
        return respondRedirect(exchange, location);
    }

    private Mono<Boolean> isBlogAuthenticated() {
        return ReactiveSecurityContextHolder.getContext()
            .map(ctx -> ctx.getAuthentication())
            .filter(auth -> auth != null
                && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken))
            .map(auth -> true)
            .defaultIfEmpty(false)
            .onErrorReturn(false);
    }

    private Mono<Void> doRegistrationSubmit(ServerWebExchange exchange,
        WebFilterChain chain, OAuthRegisterSettings settings, String ticket,
        AccountIdentity identity) {

        // 判定注册是否成功不依赖响应状态码：站点上还有别的插件（验证码等）会参与响应，
        // 可能把成功重定向改写成 403/500。这里比较「注册前后最新的 Halo 用户」，
        // 只要出现了新用户就认为注册成功，再写对照表；同时完全不动请求体/响应。
        return resolveNewestUsername()
            .defaultIfEmpty("")
            .flatMap(before -> chain.filter(exchange)
                .then(Mono.defer(() -> resolveNewestUsername()
                    .defaultIfEmpty("")
                    .flatMap(after -> {
                        if (after.isBlank() || after.equals(before)) {
                            return Mono.empty();
                        }
                        log.info("注册成功（新用户 {}），写入 OAuth 对照表", after);
                        ticketService.invalidate(ticket);
                        return bindingService.record(after, identity).then();
                    }))));
    }

    /** 取最近创建的 Halo 用户（注册成功后调用）。 */
    private Mono<String> resolveNewestUsername() {
        // 用 java.util.Comparator 排序，避免依赖 spring-data-commons（Halo 运行时不打包该类库）
        return client.list(run.halo.app.core.extension.User.class, null,
                java.util.Comparator.comparing(
                    (run.halo.app.core.extension.User user) ->
                        user.getMetadata().getCreationTimestamp()).reversed())
            .next()
            .map(user -> user.getMetadata().getName());
    }

    /**
     * 把注册提交的 403（CSRF 校验失败等）改写成「带提示回注册页」的 303，
     * 避免把 Spring Security 的纯文本 Access Denied 直接抛给用户。
     */
    private ServerHttpResponse forbiddenToFriendly(ServerWebExchange exchange) {
        ServerHttpResponse original = exchange.getResponse();
        String message = "注册提交未通过校验，请刷新注册页后重试；若仍失败，请先退出博客登录状态";
        String location = NATIVE_SIGNUP_PATH + "?error="
            + URLEncoder.encode(message, StandardCharsets.UTF_8);
        return new ServerHttpResponseDecorator(original) {
            private boolean forbidden() {
                var status = getStatusCode();
                return status != null && status.value() == 403;
            }

            private Mono<Void> redirectInstead() {
                // Spring 7 的 HttpHeaders 不是 Map，只能用 set 覆盖，不能 remove/clear
                setStatusCode(HttpStatus.SEE_OTHER);
                getHeaders().set(HttpHeaders.LOCATION, location);
                getHeaders().set(HttpHeaders.CONTENT_LENGTH, "0");
                getHeaders().set(HttpHeaders.CONTENT_TYPE, "text/plain;charset=UTF-8");
                return super.setComplete();
            }

            @Override
            public Mono<Void> writeWith(org.reactivestreams.Publisher<? extends DataBuffer> body) {
                if (!forbidden()) {
                    return super.writeWith(body);
                }
                // 先把下游 body 消费掉，否则上游插入器会一直等待
                return reactor.core.publisher.Flux.from(body)
                    .doOnNext(DataBufferUtils::release)
                    .then(redirectInstead());
            }

            @Override
            public Mono<Void> setComplete() {
                return forbidden() ? redirectInstead() : super.setComplete();
            }
        };
    }

    /** 判断注册是否成功：原生表单提交成功后 302 → /login?signup...；API 提交为 2xx。 */
    private boolean isRegistrationSuccess(ServerWebExchange exchange) {
        HttpStatus status = HttpStatus.resolve(
            exchange.getResponse().getStatusCode().value());
        if (status == null) {
            return false;
        }
        String location = exchange.getResponse().getHeaders().getFirst(HttpHeaders.LOCATION);
        if (status.is3xxRedirection() && location != null) {
            try {
                URI uri = URI.create(location);
                return "/login".equals(uri.getPath()) && hasSignupQuery(uri.getQuery());
            } catch (IllegalArgumentException ex) {
                return location.startsWith("/login?signup");
            }
        }
        return status.is2xxSuccessful();
    }

    private boolean hasSignupQuery(String query) {
        if (query == null) {
            return false;
        }
        for (String part : query.split("&")) {
            if ("signup".equals(part) || part.startsWith("signup=")) {
                return true;
            }
        }
        return false;
    }

    /* ---------- 辅助 ---------- */

    private boolean matches(String path, java.util.List<String> patterns) {
        return patterns.stream().anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private boolean hasValidTicket(ServerWebExchange exchange) {
        return ticketService.get(ticketToken(exchange)) != null;
    }

    private String ticketToken(ServerWebExchange exchange) {
        var cookie = exchange.getRequest().getCookies().getFirst(OAuthTicketService.COOKIE_NAME);
        return cookie == null ? null : cookie.getValue();
    }

    private ResponseCookie ticketCookie(String ticket) {
        return ResponseCookie.from(OAuthTicketService.COOKIE_NAME, ticket)
            .path("/")
            .httpOnly(true)
            .sameSite("Lax")
            .maxAge((int) (30 * 60))
            .build();
    }

    private void clearTicketCookie(ServerWebExchange exchange) {
        exchange.getResponse().addCookie(ResponseCookie
            .from(OAuthTicketService.COOKIE_NAME, "")
            .path("/")
            .maxAge(0)
            .httpOnly(true)
            .sameSite("Lax")
            .build());
    }



    /** 跳转到任意 URL；仅当 target 为站内相对路径时追加错误提示参数。 */
    private Mono<Void> redirectTo(ServerWebExchange exchange, String target, boolean withError) {
        String location = target;
        if (withError && target.startsWith("/") && !target.contains("error=")) {
            String message = "OAuth 验证未完成，请重新验证后再注册";
            location = target + (target.contains("?") ? "&" : "?")
                + "error=" + URLEncoder.encode(message, StandardCharsets.UTF_8);
        }
        return respondRedirect(exchange, location);
    }

    /** 跳转到站内相对路径并附加指定错误提示。 */
    private Mono<Void> redirectWithError(ServerWebExchange exchange, String target,
        String message) {
        String location = target.startsWith("/")
            ? target + (target.contains("?") ? "&" : "?")
                + "error=" + URLEncoder.encode(message, StandardCharsets.UTF_8)
            : target;
        return respondRedirect(exchange, location);
    }

    /**
     * 设置 303 重定向，交由框架顶层统一完成响应。
     *
     * <p>不要在这里调用 {@code setComplete()}：那会让响应立即提交、headers 变为只读，
     * 外层 {@code CorsWebFilter} 在 /apis/** 路径上的后置 CORS 处理会因
     * {@code ReadOnlyHttpHeaders.addAll} 抛 {@code UnsupportedOperationException}，
     * 最终被 Netty 以 500 回给浏览器。返回空 Mono，让响应在 CORS 后置处理之后、
     * 由 HttpWebHandlerAdapter 统一提交。</p>
     */
    private Mono<Void> respondRedirect(ServerWebExchange exchange, String location) {
        exchange.getResponse().setStatusCode(HttpStatus.SEE_OTHER);
        exchange.getResponse().getHeaders().set(HttpHeaders.LOCATION, location);
        exchange.getResponse().getHeaders().set(HttpHeaders.CONTENT_LENGTH, "0");
        return Mono.empty();
    }

    /** 拦截提示页地址（带 URL 编码后的提示文案）。 */
    private String blockedUrl(String message) {
        return BLOCKED_PATH + "?error=" + URLEncoder.encode(message, StandardCharsets.UTF_8);
    }

    /** 渲染「该账号已绑定」提示页。此路径不在 /apis 下，可安全直接写响应体。 */
    private Mono<Void> renderBlockedPage(ServerWebExchange exchange) {
        String message = exchange.getRequest().getQueryParams().getFirst("error");
        if (message == null || message.isBlank()) {
            message = "该账号站账户已绑定过博客账号，一个账户只能注册一个博客账号。";
        }
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.OK);
        response.getHeaders().setContentType(MediaType.TEXT_HTML);
        response.getHeaders().set(HttpHeaders.CACHE_CONTROL, "no-store");
        byte[] bytes = blockedTemplate(message).getBytes(StandardCharsets.UTF_8);
        response.getHeaders().setContentLength(bytes.length);
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    private String blockedTemplate(String message) {
        String safe = message.replace("&", "&amp;").replace("<", "&lt;")
            .replace(">", "&gt;").replace("\"", "&quot;");
        return """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>无法完成注册</title>
            <style>
              * { box-sizing: border-box; }
              body { margin:0; min-height:100vh; display:flex; align-items:center;
                     justify-content:center; padding:24px; background:#f5f6f8;
                     font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC",
                       "Microsoft YaHei",sans-serif; color:#1f2329; }
              .card { width:min(460px, 100%); background:#fff; border-radius:16px;
                      box-shadow:0 10px 40px rgba(15,23,42,.10); padding:34px 32px; text-align:center; }
              .icon { width:56px; height:56px; margin:0 auto 18px; border-radius:50%;
                      background:#fef3c7; color:#b45309; display:flex; align-items:center;
                      justify-content:center; font-size:28px; font-weight:700; }
              h1 { font-size:19px; margin:0 0 12px; }
              p { margin:0; color:#4b5563; font-size:14px; line-height:1.8; }
              .actions { display:flex; gap:12px; justify-content:center; margin-top:26px; }
              a { text-decoration:none; padding:10px 20px; border-radius:10px; font-size:14px;
                  font-weight:600; }
              .primary { background:#2563eb; color:#fff; }
              .primary:hover { background:#1d4ed8; }
              .ghost { border:1px solid #e2e8f0; color:#374151; }
              .ghost:hover { background:#f8fafc; }
            </style>
            </head>
            <body>
            <div class="card">
              <div class="icon">!</div>
              <h1>无法使用该账号注册</h1>
              <p>%s</p>
              <div class="actions">
                <a class="primary" href="/login">去登录</a>
                <a class="ghost" href="/">返回首页</a>
              </div>
            </div>
            </body>
            </html>
            """.replace("%s", safe);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 50;
    }
}
