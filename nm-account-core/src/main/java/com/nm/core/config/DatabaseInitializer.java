package com.nm.core.config;

import javax.sql.DataSource;

import java.sql.Connection;
import java.sql.DatabaseMetaData;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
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

    private final DataSource dataSource;
    private final Environment environment;

    public DatabaseInitializer(DataSource dataSource, Environment environment) {
        this.dataSource = dataSource;
        this.environment = environment;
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
