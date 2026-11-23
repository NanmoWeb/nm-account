package run.halo.oauthregister.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.oauthregister.config.OAuthRegisterSettings;

/**
 * 与 NM Account 账号站 OAuth 服务的交互：构建授权地址、服务端换取令牌、拉取用户信息。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OAuthClientService {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    /** 构建账号站授权端点 URL（含 client_id/redirect_uri/state）。 */
    public String buildAuthorizeUrl(OAuthRegisterSettings settings, String state,
        String redirectUri) {
        String server = settings.getAuthServerUrlSafely();
        return server + "/oauth/authorize"
            + "?response_type=code"
            + "&client_id=" + encode(settings.getClientIdSafely())
            + "&redirect_uri=" + encode(redirectUri)
            + "&scope=read"
            + "&state=" + encode(state);
    }

    /** 用授权码换取 access_token 并拉取 userinfo，返回账号站身份。 */
    public Mono<OAuthTicketService.AccountIdentity> verify(OAuthRegisterSettings settings,
        String code, String redirectUri) {
        return Mono.fromCallable(() -> doVerify(settings, code, redirectUri))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private OAuthTicketService.AccountIdentity doVerify(OAuthRegisterSettings settings,
        String code, String redirectUri) {
        try {
            String server = settings.getAuthServerUrlSafely();
            String form = "grant_type=authorization_code"
                + "&code=" + encode(code)
                + "&client_id=" + encode(settings.getClientIdSafely())
                + "&client_secret=" + encode(settings.getClientSecretSafely())
                + "&redirect_uri=" + encode(redirectUri);

            HttpRequest tokenRequest = HttpRequest.newBuilder()
                .uri(URI.create(server + "/oauth/token"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8))
                .build();
            HttpResponse<String> tokenResponse =
                HTTP.send(tokenRequest, HttpResponse.BodyHandlers.ofString());
            if (tokenResponse.statusCode() != 200) {
                log.warn("OAuth token 交换失败: status={} body={}",
                    tokenResponse.statusCode(), tokenResponse.body());
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "OAuth 令牌交换失败，请稍后重试");
            }
            JsonNode tokenJson = MAPPER.readTree(tokenResponse.body());
            String accessToken = tokenJson.path("access_token").asText(null);
            if (accessToken == null || accessToken.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "OAuth 响应缺少 access_token");
            }

            HttpRequest userRequest = HttpRequest.newBuilder()
                .uri(URI.create(server + "/oauth/userinfo"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + accessToken)
                .header("Accept", "application/json")
                .GET()
                .build();
            HttpResponse<String> userResponse =
                HTTP.send(userRequest, HttpResponse.BodyHandlers.ofString());
            if (userResponse.statusCode() != 200) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "OAuth 用户信息获取失败");
            }
            JsonNode user = MAPPER.readTree(userResponse.body());
            Long userId = user.path("id").isNumber() ? user.path("id").asLong() : null;
            String username = user.path("username").asText(null);
            if (username == null || username.isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "OAuth 用户信息缺少用户名");
            }
            String realName = user.path("real_name").asText(null);
            return new OAuthTicketService.AccountIdentity(userId, username, realName);
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("OAuth 验证流程异常", ex);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "连接账号站失败，请稍后重试");
        }
    }

    /** 取当前请求的对外访问地址（scheme://host[:port]），供动态回跳使用。 */
    public String resolveSiteRoot(ServerWebExchange exchange) {
        var request = exchange.getRequest();
        String forwardedProto = request.getHeaders().getFirst("X-Forwarded-Proto");
        String forwardedHost = request.getHeaders().getFirst("X-Forwarded-Host");
        String scheme = forwardedProto != null ? forwardedProto
            : String.valueOf(request.getURI().getScheme());
        String host = forwardedHost != null ? forwardedHost
            : (request.getHeaders().getFirst("Host") != null
                ? request.getHeaders().getFirst("Host")
                : request.getURI().getAuthority());
        return scheme + "://" + host;
    }

    private String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }
}
