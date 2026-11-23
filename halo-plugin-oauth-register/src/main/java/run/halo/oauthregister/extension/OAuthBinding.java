package run.halo.oauthregister.extension;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.OffsetDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;

/**
 * Halo 账户与 NM Account（OAuth）账户的绑定对照记录。
 * 注册成功后由插件自动写入，Console 中可查看与删除。
 */
@Data
@ToString(callSuper = true)
@EqualsAndHashCode(callSuper = true)
@GVK(
    group = "oauthregister.plugin.halo.local",
    version = "v1alpha1",
    kind = "OAuthBinding",
    plural = "oauthbindings",
    singular = "oauthbinding"
)
public class OAuthBinding extends AbstractExtension {

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private Spec spec;

    @Data
    @Schema(name = "OAuthBindingSpec")
    public static class Spec {

        @Schema(description = "Halo 用户名", requiredMode = Schema.RequiredMode.REQUIRED,
            minLength = 1, maxLength = 64)
        private String haloUsername;

        @Schema(description = "OAuth 账户（NM Account）用户 ID")
        private Long oauthUserId;

        @Schema(description = "OAuth 账户（NM Account）用户名",
            requiredMode = Schema.RequiredMode.REQUIRED, maxLength = 64)
        private String oauthUsername;

        @Schema(description = "OAuth 账户真实姓名", maxLength = 32)
        private String realName;

        @Schema(description = "绑定时间")
        private OffsetDateTime boundAt;
    }
}
