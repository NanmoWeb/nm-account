package com.nm.core.config;

import javax.sql.DataSource;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.List;

import com.nm.plugin.api.SecretCipher;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 数据库启动检查与初始化。
 *
 * <p>关闭 Spring 自带的 {@code spring.sql.init} 自动执行，改为在本组件中手动完成：</p>
 * <ol>
 *   <li>主动获取一次连接，校验 PostgreSQL 是否可达；</li>
 *   <li>执行 schema.sql（建表）与 data.sql（种子数据，均为幂等脚本）。</li>
 * </ol>
 *
 * <p>目的：当数据库连接失败时，输出<b>带排查指引的友好日志</b>，
 * 而不是让 Spring 抛出十几层嵌套的 {@code UnsatisfiedDependencyException}。</p>
 *
 * <p>执行时机：{@link SmartInitializingSingleton#afterSingletonsInstantiated()}
 * 在所有单例实例化之后、Tomcat 启动之前运行，因此连接失败时日志干净、
 * 且不会先启动 Web 服务再关闭。</p>
 */
@Component
public class DatabaseInitializer implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(DatabaseInitializer.class);

    /** 花名册性别口径迁移的一次性标记（存在即表示已执行）。 */
    private static final String ROSTER_GENDER_MARKER = "migration.roster_gender_mapping_20261125";

    private final DataSource dataSource;
    private final Environment environment;
    private final SecretCipher secretCipher;

    public DatabaseInitializer(DataSource dataSource, Environment environment,
                               SecretCipher secretCipher) {
        this.dataSource = dataSource;
        this.environment = environment;
        this.secretCipher = secretCipher;
    }

    @Override
    public void afterSingletonsInstantiated() {
        String url = environment.getProperty("spring.datasource.url", "unknown");
        String host = environment.getProperty("DB_HOST", "localhost");
        String port = environment.getProperty("DB_PORT", "5432");
        String dbName = environment.getProperty("DB_NAME", "nm_account");
        String user = environment.getProperty("spring.datasource.username", "unknown");

        // 1) 连接测试
        try (Connection conn = dataSource.getConnection()) {
            DatabaseMetaData meta = conn.getMetaData();
            log.info("[db] 数据库连接成功: {} {} (host={}, port={}, db={}, user={})",
                    meta.getDatabaseProductName(), meta.getDatabaseProductVersion(),
                    host, port, dbName, user);
        } catch (Exception e) {
            printConnectionFailure(url, host, port, dbName, user, e);
            throw new IllegalStateException("数据库连接失败，已中止启动", e);
        }

        // 2) 建表 + 种子数据（幂等）
        try {
            ResourceDatabasePopulator populator = new ResourceDatabasePopulator();
            populator.addScript(new ClassPathResource("schema.sql"));
            populator.addScript(new ClassPathResource("data.sql"));
            populator.execute(dataSource);
            log.info("[db] 数据库初始化完成（schema.sql + data.sql 幂等执行）");
        } catch (Exception e) {
            log.error("[db] 数据库初始化脚本执行失败: {}", e.getMessage(), e);
            throw new IllegalStateException("数据库初始化脚本执行失败，已中止启动", e);
        }

        // 3) 空库引导管理员账号（不再由 data.sql 预置默认口令）
        bootstrapAdminIfEmpty();

        // 4) 历史明文 secret 迁移为密文
        encryptPlaintextSecrets();

        // 5) 花名册性别口径迁移（一次性）：01–50 女生 / 51–99 男生
        migrateRosterGenderMapping();

        // 6) 校验已有密文能否解开（密钥文件丢失/更换时给出明确告警）
        verifySecretsDecryptable();
    }

    /**
     * 检查库中已加密的 {@code *.secret} 能否用当前密钥解开。
     *
     * <p>典型触发场景：部署时误删/覆盖了 {@code data/secret.key}，进程重新生成新密钥。
     * 此时旧密文无法恢复，必须由管理员重新填写；这里提前把问题喊出来，而不是等用户
     * 发现人机验证静默失效。</p>
     */
    /**
     * 一次性迁移：把花名册的男女人数调换，使 01–50 号段为女生、51–99 号段为男生。
     *
     * <p>号段划分（每班 01–50 / 51–99）与各号段的人数保持不变，只是把两个号段对应的性别对调，
     * 因此男生人数随之变为原来第二段的规模（显著多于女生）。</p>
     *
     * <p>用 {@code nm_setting} 中的标记位保证只执行一次：PostgreSQL 的单条 UPDATE 中
     * 右侧表达式按旧行求值，所以 {@code SET male = female, female = male} 即为交换。</p>
     */
    private void migrateRosterGenderMapping() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        try {
            Integer done = jdbc.queryForObject(
                    "SELECT count(*) FROM nm_setting WHERE setting_key = ?",
                    Integer.class, ROSTER_GENDER_MARKER);
            if (done != null && done > 0) {
                return;
            }
            int updated = jdbc.update(
                    "UPDATE nm_class_roster SET male_count = female_count, female_count = male_count");
            jdbc.update("INSERT INTO nm_setting(setting_key, setting_value) VALUES (?,?) "
                            + "ON CONFLICT (setting_key) DO NOTHING",
                    ROSTER_GENDER_MARKER, "done");
            log.info("[db] 花名册性别口径迁移完成：{} 个班级已交换男女人数"
                    + "（01–50 女生 / 51–99 男生）", updated);
        } catch (org.springframework.dao.DataAccessException ex) {
            log.warn("[db] 花名册性别口径迁移跳过：{}", ex.getMessage());
        }
    }

    private void verifySecretsDecryptable() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT setting_key, setting_value FROM nm_setting WHERE setting_key LIKE '%.secret'");
        List<String> broken = new java.util.ArrayList<>();
        for (java.util.Map<String, Object> row : rows) {
            String value = (String) row.get("setting_value");
            if (value == null || value.isBlank() || !secretCipher.isEncrypted(value)) {
                continue;
            }
            if (SecretCipher.DECRYPT_FAILED.equals(secretCipher.decrypt(value))) {
                broken.add(String.valueOf(row.get("setting_key")));
            }
        }
        if (!broken.isEmpty()) {
            log.error("");
            log.error("==============================================================");
            log.error("  [secret] 有 {} 条配置无法用当前密钥解密", broken.size());
            log.error("    受影响键 : {}", String.join(", ", broken));
            log.error("    原因     : 密钥文件（data/secret.key）或 APP_SECRET 与加密时不一致");
            log.error("    影响     : 相关功能会读取到空值（如 Turnstile 校验将静默失效）");
            log.error("    处理     : 到管理后台「安全设置」重新填写这些配置后保存");
            log.error("    预防     : 备份 data/secret.key；部署同步时勿删除该目录");
            log.error("==============================================================");
            log.error("");
        }
    }

    /**
     * 仅在 {@code nm_user} 为空时创建初始管理员。
     *
     * <p>密码来源：环境变量 {@code INIT_ADMIN_PASSWORD}；未设置则生成一次性随机密码
     * 并输出到日志（WARN）。已存在的数据库不受影响，避免「重建库即回退弱口令」。</p>
     */
    private void bootstrapAdminIfEmpty() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM nm_user", Integer.class);
        if (count != null && count > 0) {
            return;
        }
        String username = environment.getProperty("INIT_ADMIN_USER", "admin");
        String configured = environment.getProperty("INIT_ADMIN_PASSWORD");
        boolean generated = configured == null || configured.isBlank();
        String password = generated ? randomPassword() : configured;

        jdbc.update("INSERT INTO nm_user(username, password_hash, real_name, role) VALUES (?,?,?,?)",
                username, new BCryptPasswordEncoder().encode(password), "系统管理员", "admin");

        if (generated) {
            log.warn("");
            log.warn("==============================================================");
            log.warn("  已初始化管理员账号（用户表为空，密码为一次性随机值）");
            log.warn("    用户名 : {}", username);
            log.warn("    密码   : {}", password);
            log.warn("  请登录后立即修改密码；也可通过环境变量 INIT_ADMIN_PASSWORD 指定初始密码。");
            log.warn("==============================================================");
            log.warn("");
        } else {
            log.info("[db] 已按 INIT_ADMIN_PASSWORD 初始化管理员账号: {}", username);
        }
    }

    /** 生成 16 位随机密码（去掉易混淆字符）。 */
    private static String randomPassword() {
        String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    /** 把 nm_setting 中仍是明文的 {@code *.secret} 就地加密（幂等）。 */
    private void encryptPlaintextSecrets() {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                "SELECT setting_key, setting_value FROM nm_setting WHERE setting_key LIKE '%.secret'");
        int migrated = 0;
        for (java.util.Map<String, Object> row : rows) {
            String value = (String) row.get("setting_value");
            if (value == null || value.isBlank() || secretCipher.isEncrypted(value)) {
                continue;
            }
            jdbc.update("UPDATE nm_setting SET setting_value = ? WHERE setting_key = ?",
                    secretCipher.encrypt(value), row.get("setting_key"));
            migrated++;
        }
        if (migrated > 0) {
            log.info("[secret] 已将 {} 条明文 secret 配置加密存储", migrated);
        }
    }

    /** 输出结构清晰、带排查指引的连接失败日志。 */
    private void printConnectionFailure(String url, String host, String port,
                                        String dbName, String user, Exception e) {
        log.error("");
        log.error("==============================================================");
        log.error("  [db] 数据库连接失败 (Database connection failed)");
        log.error("--------------------------------------------------------------");
        log.error("  连接目标 : {}", url);
        log.error("  主机     : {}", host);
        log.error("  端口     : {}", port);
        log.error("  数据库   : {}", dbName);
        log.error("  用户名   : {}", user);
        log.error("  异常信息 : {}", e.getMessage());
        log.error("  根因     : {}", rootMessage(e));
        log.error("--------------------------------------------------------------");
        log.error("  请按以下顺序排查：");
        log.error("   1. PostgreSQL 服务是否已启动？（是否监听 {}:{}）", host, port);
        log.error("   2. DB_HOST 是否正确？容器内请勿用 127.0.0.1 / localhost，");
        log.error("      应填数据库服务名，或宿主机 IP / host.docker.internal");
        log.error("   3. DB_PORT / DB_NAME / DB_USER / DB_PASSWORD 是否与实际配置一致？");
        log.error("   4. 数据库是否允许该来源的 TCP 连接（listen_addresses / pg_hba.conf）？");
        log.error("==============================================================");
        log.error("");
    }

    /** 取异常链最底层的 message。 */
    private static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getMessage();
    }
}
