package com.nm.core.register;

import java.util.Map;
import java.util.Optional;

import com.nm.core.config.PluginManager;
import com.nm.plugin.api.RegistrationGuard;
import com.nm.plugin.api.RegistrationHandler;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 注册端点（核心侧的"插座"）。
 *
 * <p>注册业务逻辑不在核心实现，而是委托给注册插件通过扩展点
 * {@link RegistrationHandler} 注册进来的实现；未加载注册插件时返回 503。
 * 注册要求：用户名 / 密码 / 真实姓名 + 二选一证件（学籍号 / 借书证号）+ 学籍号时必填性别，不填邮箱。</p>
 */
@RestController
@RequestMapping("/api")
public class RegisterController {

    private final PluginManager pluginManager;

    public RegisterController(PluginManager pluginManager) {
        this.pluginManager = pluginManager;
    }

    public record RegisterRequest(String username, String password, String realName,
                                  String cardType, String cardNumber, String gender,
                                  String turnstileToken) {
    }

    @PostMapping("/register")
    public ResponseEntity<?> register(@RequestBody RegisterRequest req) {
        // 每次请求时再解析扩展点，避免 Bean 初始化顺序问题
        Optional<RegistrationHandler> handler = pluginManager.getExtension(RegistrationHandler.class);
        if (handler.isEmpty()) {
            return ResponseEntity.status(503).body(Map.of(
                    "success", false,
                    "message", "注册模块未加载：请安装 register 插件"));
        }

        RegistrationHandler.RegistrationRequest regReq =
                new RegistrationHandler.RegistrationRequest(
                        req.username(), req.password(), req.realName(),
                        req.cardType(), req.cardNumber(), req.gender(), req.turnstileToken());

        // 依次执行注册前置守卫（如 Turnstile 人机验证）；任一拦截即返回
        for (RegistrationGuard guard : pluginManager.getGuards()) {
            String reject = guard.validate(regReq);
            if (reject != null) {
                return ResponseEntity.badRequest().body(
                        RegistrationHandler.RegistrationResult.fail(reject));
            }
        }

        RegistrationHandler.RegistrationResult result;
        try {
            result = handler.get().register(regReq);
        } catch (RuntimeException ex) {
            // 兜底：避免向前端抛出 Whitelabel 500，保持错误提示格式一致
            return ResponseEntity.status(500).body(new RegistrationHandler.RegistrationResult(
                    false, null, "注册失败：服务端异常，请稍后重试或联系管理员"));
        }
        return ResponseEntity.status(result.success() ? 200 : 400).body(result);
    }
}
