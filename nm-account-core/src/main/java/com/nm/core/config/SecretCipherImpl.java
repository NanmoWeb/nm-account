package com.nm.core.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Set;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import com.nm.plugin.api.SecretCipher;

/**
 * 敏感配置加解密（AES-256-GCM）。
 *
 * <p>密文格式：{@code enc:v1:<base64(12 字节 IV || 密文 || 16 字节 tag)>}，
 * 带版本前缀便于将来轮换算法；{@link #decrypt(String)} 遇到非本格式的输入
 * （历史遗留明文）会原样返回，从而支持「先读后迁移」的平滑升级。</p>
 *
 * <p>密钥来源优先级：</p>
 * <ol>
 *   <li>环境变量 {@code APP_SECRET}（推荐生产使用，长度建议 ≥ 32 位随机串）；</li>
 *   <li>密钥文件 {@code app.secret-key-file}（默认 {@code ${APP_DATA_DIR:./data}/secret.key}），
 *       首次启动自动生成 32 字节随机密钥并以 600 权限落盘。</li>
 * </ol>
 *
 * <p>注意：更换 {@code APP_SECRET} 或密钥文件会导致历史密文无法解密，
 * 需要把相关配置重新保存一次。</p>
 */
@Component
public class SecretCipherImpl implements SecretCipher {

    private static final Logger log = LoggerFactory.getLogger(SecretCipherImpl.class);

    private static final String PREFIX = "enc:v1:";
    private static final String AAD = "nm-account";
    private static final int IV_LEN = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipherImpl(Environment environment) {
        this.key = new SecretKeySpec(resolveKey(environment), "AES");
    }

    private static byte[] resolveKey(Environment environment) {
        String appSecret = environment.getProperty("APP_SECRET");
        if (appSecret != null && !appSecret.isBlank()) {
            return sha256(("nm-account|" + appSecret).getBytes(StandardCharsets.UTF_8));
        }
        String dataDir = environment.getProperty("APP_DATA_DIR", "./data");
        String file = environment.getProperty("app.secret-key-file", dataDir + "/secret.key");
        Path path = Path.of(file);
        try {
            if (Files.exists(path)) {
                byte[] raw = Base64.getDecoder().decode(Files.readString(path).trim());
                if (raw.length == 32) {
                    return raw;
                }
                log.warn("[secret] 密钥文件长度异常（{} 字节），将重新生成: {}", raw.length, path);
            }
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.writeString(path, Base64.getEncoder().encodeToString(generated));
            restrictPermissions(path);
            log.info("[secret] 已生成配置加密密钥: {}（请纳入备份，丢失将导致密文无法解密）", path);
            return generated;
        } catch (IOException e) {
            throw new IllegalStateException(
                    "无法初始化配置加密密钥（APP_SECRET 或密钥文件 " + file + "）：" + e.getMessage(), e);
        }
    }

    private static void restrictPermissions(Path path) {
        try {
            Set<PosixFilePermission> perms = EnumSet.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            Files.setPosixFilePermissions(path, perms);
        } catch (UnsupportedOperationException | IOException ignored) {
            // 非 POSIX 文件系统（如部分 Windows 挂载）忽略
        }
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    @Override
    public String encrypt(String plain) {
        if (plain == null) {
            return null;
        }
        try {
            byte[] iv = new byte[IV_LEN];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));

            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (Exception e) {
            throw new IllegalStateException("配置加密失败: " + e.getMessage(), e);
        }
    }

    @Override
    public String decrypt(String stored) {
        if (stored == null || stored.isBlank() || !stored.startsWith(PREFIX)) {
            return stored;
        }
        try {
            byte[] raw = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, raw, 0, IV_LEN));
            cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(raw, IV_LEN, raw.length - IV_LEN);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.error("[secret] 配置解密失败（密钥可能已更换或不匹配）：{}。"
                    + "该值以哨兵值返回，不会覆盖库中原密文；请在管理后台重新保存该配置。",
                    e.getMessage());
            return DECRYPT_FAILED;
        }
    }

    @Override
    public boolean isEncrypted(String stored) {
        return stored != null && stored.startsWith(PREFIX);
    }
}
