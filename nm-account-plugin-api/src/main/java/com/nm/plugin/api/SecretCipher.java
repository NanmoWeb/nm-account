package com.nm.plugin.api;

/**
 * 敏感配置加解密能力。
 *
 * <p>某些第三方凭据（如 Cloudflare Turnstile 的 secret）必须能还原成明文去调用远端接口，
 * 因此不能像密码那样做单向哈希。这类值以 AES-GCM 加密后存入 {@code nm_setting}，
 * 由宿主统一提供密钥管理，插件只通过本接口加解密，不接触密钥本身。</p>
 *
 * <p>实现需保证：同一个明文重复加密得到不同密文（随机 IV），且 {@link #decrypt(String)}
 * 对非密文输入（历史遗留明文）原样返回，便于平滑迁移。</p>
 */
public interface SecretCipher {

    /** 加密明文，返回可直接入库的字符串。 */
    String encrypt(String plain);

    /** 解密入库值；若输入不是本实现产生的密文，则原样返回。 */
    String decrypt(String stored);

    /** 判断某个入库值是否已是密文。 */
    boolean isEncrypted(String stored);
}
