package run.halo.oauthregister.config;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.Data;

@Data
public class OAuthRegisterSettings {

    private static final List<String> DEFAULT_REGISTRATION_PAGE_PATTERNS = List.of(
        "/signup", "/register", "/uc/register"
    );

    private static final List<String> DEFAULT_REGISTRATION_API_PATTERNS = List.of(
        "/signup",
        "/apis/uc.api.registration.halo.run/v1alpha1/register",
        "/apis/uc.api.halo.run/v1alpha1/register",
        "/apis/api.uc.halo.run/v1alpha1/register"
    );

    /** OAuth 回调路径，由插件自行处理（对应账号站 oauth_client 的 redirect_uri）。 */
    public static final String CALLBACK_PATH =
        "/apis/oauth-register.api.halo.run/v1alpha1/callback";

    private Boolean enabled = true;

    private String authServerUrl = "https://user.nmkangaroo.top";

    private String clientId = "halo";

    private String clientSecret = "";

    private String redirectUri =
        "https://nmkangaroo.top/apis/oauth-register.api.halo.run/v1alpha1/callback";

    /** true（默认）= 回调地址跟随访问域名；false = 固定用上面的 redirectUri。 */
    private Boolean dynamicRedirect = true;

    private String registrationPagePatterns = "/signup\n/register\n/uc/register";

    private String registrationApiPatterns =
        "/signup\n"
            + "/apis/uc.api.registration.halo.run/v1alpha1/register\n"
            + "/apis/uc.api.halo.run/v1alpha1/register\n"
            + "/apis/api.uc.halo.run/v1alpha1/register";

    private String gateMessage = "已通过 OAuth 身份验证，请完成注册";

    public boolean isEnabledSafely() {
        return Boolean.TRUE.equals(enabled);
    }

    public List<String> getRegistrationPagePatternList() {
        return mergeWithDefaults(registrationPagePatterns, DEFAULT_REGISTRATION_PAGE_PATTERNS);
    }

    public List<String> getRegistrationApiPatternList() {
        return mergeWithDefaults(registrationApiPatterns, DEFAULT_REGISTRATION_API_PATTERNS);
    }

    /** 形如 https://user.nmkangaroo.top，去掉末尾斜杠。 */
    public String getAuthServerUrlSafely() {
        String url = trimToNull(authServerUrl);
        if (url == null) {
            return null;
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    public String getClientIdSafely() {
        return trimToNull(clientId);
    }

    public String getClientSecretSafely() {
        return trimToNull(clientSecret);
    }

    public String getRedirectUriSafely() {
        return trimToNull(redirectUri);
    }

    public boolean isDynamicRedirectSafely() {
        return Boolean.TRUE.equals(dynamicRedirect);
    }

    public String getGateMessageSafely() {
        return trimToNull(gateMessage);
    }

    /** OAuth 配置是否完整（完整才启用门禁，避免误伤注册）。 */
    public boolean isConfigured() {
        return isEnabledSafely()
            && getAuthServerUrlSafely() != null
            && getClientIdSafely() != null
            && getClientSecretSafely() != null
            && (isDynamicRedirectSafely() || getRedirectUriSafely() != null);
    }

    private List<String> splitLines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split("\\r?\\n"))
            .map(String::trim)
            .filter(s -> !s.isBlank())
            .filter(Objects::nonNull)
            .distinct()
            .collect(Collectors.toList());
    }

    private List<String> mergeWithDefaults(String value, List<String> defaults) {
        LinkedHashSet<String> patterns = new LinkedHashSet<>(defaults);
        patterns.addAll(splitLines(value));
        return List.copyOf(patterns);
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
