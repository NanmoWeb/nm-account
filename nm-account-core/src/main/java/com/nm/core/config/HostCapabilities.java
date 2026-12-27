package com.nm.core.config;

import com.nm.core.account.AccountService;
import com.nm.plugin.api.AccountProvisioner;
import com.nm.plugin.api.SessionAuth;

import jakarta.servlet.http.Cookie;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;

/**
 * 宿主向插件开放的基础能力实现：会话鉴权 + 账户创建。
 *
 * <p>由 {@link PluginManager} 在启动时装进扩展点表，插件通过
 * {@code context.getExtension(SessionAuth.class)} 等方式获取。
 * 这样插件不必自行解析 {@code nm_token} Cookie 或直接读写会话表，
 * 宿主调整会话存储或密码哈希策略时插件无需改动。</p>
 */
@Component
public class HostCapabilities implements SessionAuth, AccountProvisioner {

    private final AccountService accounts;

    public HostCapabilities(AccountService accounts) {
        this.accounts = accounts;
    }

    /* ---------- SessionAuth ---------- */

    @Override
    public String currentUsername(ServerRequest request) {
        String token = null;
        String auth = request.headers().asHttpHeaders().getFirst("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            token = auth.substring(7);
        } else {
            Cookie cookie = request.cookies().getFirst("nm_token");
            if (cookie != null) {
                token = cookie.getValue();
            }
        }
        return token == null ? null : accounts.resolveToken(token);
    }

    @Override
    public String roleOf(String username) {
        return username == null ? null : accounts.roleOf(username);
    }

    /* ---------- AccountProvisioner ---------- */

    @Override
    public boolean usernameExists(String username) {
        return accounts.usernameExists(username);
    }

    @Override
    public long createUser(NewAccount account) {
        return accounts.createUser(account);
    }

    @Override
    public String issueApplyCode(long userId) {
        return accounts.issueApplyCode(userId);
    }
}
