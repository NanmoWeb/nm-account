package com.nm.core.account;

import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import com.nm.plugin.api.SecretCipher;

/**
 * 核心账户业务：登录、令牌签发与校验、账户查询、角色判定。
 * 仅操作 nm_user / access_token / nm_setting 表。
 */
@Service
public class AccountService {

    /** 需要加密存储的配置键后缀（如 turnstile.secret）。 */
    private static final String SECRET_SUFFIX = ".secret";

    private final JdbcTemplate jdbc;
    private final SecretCipher secretCipher;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public AccountService(JdbcTemplate jdbc, SecretCipher secretCipher) {
        this.jdbc = jdbc;
        this.secretCipher = secretCipher;
    }

    public record LoginResult(boolean success, String token, String username, String message) {
    }

    public LoginResult login(String username, String password) {
        return login(username, password, null, null);
    }

    /** 登录并签发核心会话令牌，同时记录 IP 与设备信息供会话管理展示。 */
    public LoginResult login(String username, String password, String ip, String userAgent) {
        List<String> hashes = jdbc.queryForList(
                "SELECT password_hash FROM nm_user WHERE username = ?", String.class, username);
        if (hashes.isEmpty() || !encoder.matches(password, hashes.get(0))) {
            return new LoginResult(false, null, username, "用户名或密码错误");
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        SecurityService.DeviceInfo device = SecurityService.parseDevice(userAgent);
        String ua = userAgent == null ? "" : userAgent.substring(0, Math.min(500, userAgent.length()));
        jdbc.update("INSERT INTO access_token(token, username, expires_at, ip, user_agent, device, created_at) "
                        + "VALUES (?,?, now() + interval '7 days', ?, ?, ?, now())",
                token, username, ip, ua, device.device());
        return new LoginResult(true, token, username, "登录成功");
    }

    public void logout(String token) {
        if (token != null) {
            jdbc.update("DELETE FROM access_token WHERE token = ?", token);
        }
    }

    /** 校验令牌，返回对应用户名；无效返回 null。 */
    public String resolveToken(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        List<String> users = jdbc.queryForList(
                "SELECT username FROM access_token WHERE token = ? AND expires_at > now()",
                String.class, token);
        return users.isEmpty() ? null : users.get(0);
    }

    /** 查询用户角色，不存在返回 null。 */
    public String roleOf(String username) {
        List<String> roles = jdbc.queryForList(
                "SELECT role FROM nm_user WHERE username = ?", String.class, username);
        return roles.isEmpty() ? null : roles.get(0);
    }

    public List<Map<String, Object>> listAccounts() {
        return jdbc.queryForList(
                "SELECT id, username, email, real_name, card_type, card_number, student_no, gender, "
                        + "role, created_at FROM nm_user ORDER BY id");
    }

    public Map<String, Object> profile(String username) {
        return jdbc.queryForMap(
                "SELECT u.id, u.username, u.email, u.real_name, u.student_no, u.gender, u.card_type, "
                        + "u.card_number, u.role, u.created_at, u.school_id, u.is_rep, "
                        + "s.name AS school_name "
                        + "FROM nm_user u LEFT JOIN nm_school s ON s.code = u.school_id "
                        + "WHERE u.username = ?",
                username);
    }

    /** 用户名是否已被占用（忽略大小写：注册插件、后台建号与外校试点共用同一口径）。 */
    public boolean usernameExists(String username) {
        return !jdbc.queryForList(
                "SELECT 1 FROM nm_user WHERE lower(username) = lower(?)", username).isEmpty();
    }

    /**
     * 管理员手动创建账号。
     *
     * @param studentNo 学号（8 位：届数+班级+序号），可为 null/空（非学生账号）
     */
    public long createUser(String username, String password, String realName,
                           String studentNo, String role) {
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO nm_user(username, password_hash, real_name, student_no, role) "
                            + "VALUES (?,?,?,?,?)",
                    new String[] {"id"});
            ps.setString(1, username);
            ps.setString(2, encoder.encode(password));
            ps.setString(3, realName);
            ps.setString(4, studentNo == null || studentNo.isBlank() ? null : studentNo.trim());
            ps.setString(5, role);
            return ps;
        }, keyHolder);
        Number id = keyHolder.getKey();
        return id == null ? -1 : id.longValue();
    }

    /**
     * 创建不属于学号体系的普通账号（外校试点等）：可带学校归属与负责人标记。
     * 密码 BCrypt 哈希存储，role 固定为 user。
     */
    public long createUser(com.nm.plugin.api.AccountProvisioner.NewAccount account) {
        org.springframework.jdbc.support.GeneratedKeyHolder keyHolder =
                new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO nm_user(username, password_hash, real_name, student_no, "
                            + "school_id, is_rep, role) VALUES (?,?,?,?,?,?,'user')",
                    new String[] {"id"});
            ps.setString(1, account.username());
            ps.setString(2, encoder.encode(account.password()));
            ps.setString(3, account.realName());
            String studentNo = account.studentNo();
            ps.setString(4, studentNo == null || studentNo.isBlank() ? null : studentNo.trim());
            ps.setString(5, account.schoolId());
            ps.setBoolean(6, account.rep());
            return ps;
        }, keyHolder);
        Number id = keyHolder.getKey();
        return id == null ? -1 : id.longValue();
    }

    /** 学号是否已被占用。 */
    public boolean studentNoExists(String studentNo) {
        return !jdbc.queryForList(
                "SELECT 1 FROM nm_user WHERE student_no = ?", studentNo).isEmpty();
    }

    /** 「姓名 + 学号」组合是否已存在（同一学生的重复录入）。 */
    public boolean identityExists(String realName, String studentNo) {
        if (studentNo == null || studentNo.isBlank()) {
            return false;
        }
        return !jdbc.queryForList(
                "SELECT 1 FROM nm_user WHERE real_name = ? AND student_no = ?",
                realName, studentNo).isEmpty();
    }

    public void deleteUser(long id) {
        jdbc.update("DELETE FROM nm_user WHERE id = ?", id);
    }

    /**
     * 为注册成功的账号生成并保存申请查询码（NM- + 8 位，去掉易混淆字符）。
     * 查询码仅用于凭码自助查询审核进度，不作为登录凭据；已有查询码时原样返回。
     */
    public String issueApplyCode(long userId) {
        // 幂等：账号已有查询码（重复调用或并发注册）时直接返回已保存的值
        List<String> existing = jdbc.queryForList(
                "SELECT apply_code FROM nm_user WHERE id = ? AND apply_code IS NOT NULL",
                String.class, userId);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        final String alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        SecureRandom random = new SecureRandom();
        for (int attempt = 0; attempt < 8; attempt++) {
            StringBuilder sb = new StringBuilder("NM-");
            for (int i = 0; i < 8; i++) {
                sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String code = sb.toString();
            int updated = jdbc.update(
                    "UPDATE nm_user SET apply_code = ? WHERE id = ? AND apply_code IS NULL",
                    code, userId);
            if (updated > 0) {
                return code;
            }
        }
        return null;
    }

    /** 申请状态查询：按查询码返回受理时间与状态，查不到返回 null。 */
    public Map<String, Object> findApplicationByCode(String code) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT apply_code, real_name, card_type, created_at FROM nm_user WHERE apply_code = ?",
                code);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public record ChangePasswordResult(boolean success, String message) {
    }

    /** 用户自助修改密码：校验当前密码后更新哈希。 */
    public ChangePasswordResult changePassword(String username, String oldPassword, String newPassword) {
        if (newPassword == null || newPassword.length() < 6 || newPassword.length() > 64) {
            return new ChangePasswordResult(false, "新密码长度须为 6-64 位");
        }
        if (newPassword.equals(oldPassword)) {
            return new ChangePasswordResult(false, "新密码不能与当前密码相同");
        }
        List<String> hashes = jdbc.queryForList(
                "SELECT password_hash FROM nm_user WHERE username = ?", String.class, username);
        if (hashes.isEmpty()) {
            return new ChangePasswordResult(false, "用户不存在");
        }
        if (!encoder.matches(oldPassword == null ? "" : oldPassword, hashes.get(0))) {
            return new ChangePasswordResult(false, "当前密码不正确");
        }
        jdbc.update("UPDATE nm_user SET password_hash = ? WHERE username = ?",
                encoder.encode(newPassword), username);
        return new ChangePasswordResult(true, "密码修改成功");
    }

    /* ---------- 通用键值配置（供插件与后台共享，如 Turnstile sitekey/secret） ---------- */

    /** 读取配置；{@code *.secret} 类配置自动解密后返回（仅供管理员后台展示）。 */
    public Map<String, String> getSettings() {
        return jdbc.query("SELECT setting_key, setting_value FROM nm_setting ORDER BY setting_key",
                rs -> {
                    Map<String, String> map = new LinkedHashMap<>();
                    while (rs.next()) {
                        String key = rs.getString("setting_key");
                        String value = rs.getString("setting_value");
                        if (key != null && key.endsWith(SECRET_SUFFIX) && value != null) {
                            value = secretCipher.decrypt(value);
                        }
                        map.put(key, value);
                    }
                    return map;
                });
    }

    /** 批量写入配置（upsert）；{@code *.secret} 类配置加密后入库。 */
    public void saveSettings(Map<String, String> settings) {
        settings.forEach((k, v) -> {
            String value = v == null ? "" : v;
            boolean secret = k != null && k.endsWith(SECRET_SUFFIX);
            // 前端回传的是「解密失败哨兵值」时跳过：不能把无法解密误当成用户要清空
            if (secret && SecretCipher.DECRYPT_FAILED.equals(value)) {
                return;
            }
            if (secret && !value.isBlank()) {
                value = secretCipher.encrypt(value);
            }
            jdbc.update(
                    "INSERT INTO nm_setting(setting_key, setting_value) VALUES (?,?) "
                            + "ON CONFLICT (setting_key) DO UPDATE SET setting_value = EXCLUDED.setting_value",
                    k, value);
        });
    }
}
