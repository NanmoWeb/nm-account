package com.nm.core.account;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 登录失败限流（内存实现）。
 *
 * <p>维度：客户端 IP + 用户名（均做归一化）。同一组合连续失败达到阈值后锁定一段时间，
 * 期间即使密码正确也拒绝登录；登录成功即清零。</p>
 *
 * <p>阈值与时长可在管理后台配置（存入 {@code nm_setting}，键见下方常量），
 * 因此无需重启即可调整。配置读取带 10 秒缓存：正常登录不会每次都查库，
 * 遭到爆破时也不会把压力放大到数据库。</p>
 *
 * <p>注意：单实例内存实现，重启即清空；多实例部署需换成 Redis 等共享存储。</p>
 */
@Component
public class LoginRateLimiter {

    /** 连续失败阈值（次）。 */
    public static final String KEY_MAX_FAILURES = "security.login.max-failures";
    /** 锁定时长（分钟）。 */
    public static final String KEY_LOCK_MINUTES = "security.login.lock-minutes";
    /** 失败计数窗口（分钟）：超过该时长未再失败则重新计数。 */
    public static final String KEY_WINDOW_MINUTES = "security.login.window-minutes";

    /** 默认阈值 / 锁定 / 窗口。 */
    public static final int DEFAULT_MAX_FAILURES = 5;
    public static final int DEFAULT_LOCK_MINUTES = 15;
    public static final int DEFAULT_WINDOW_MINUTES = 15;

    private static final long CACHE_TTL_MS = 10_000L;
    private static final int MAX_ENTRIES = 20_000;

    private final JdbcTemplate jdbc;
    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

    private volatile Limits cachedLimits = new Limits(
            DEFAULT_MAX_FAILURES, DEFAULT_LOCK_MINUTES, DEFAULT_WINDOW_MINUTES);
    private volatile long cachedAt = 0L;

    public LoginRateLimiter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 生效中的限流参数。 */
    public record Limits(int maxFailures, int lockMinutes, int windowMinutes) {
    }

    /** 读取限流参数（带 10 秒缓存，数据库异常时沿用上次值/默认值）。 */
    public Limits limits() {
        long now = System.currentTimeMillis();
        if (now - cachedAt < CACHE_TTL_MS) {
            return cachedLimits;
        }
        synchronized (this) {
            if (System.currentTimeMillis() - cachedAt < CACHE_TTL_MS) {
                return cachedLimits;
            }
            Limits loaded = loadLimits();
            cachedLimits = loaded;
            cachedAt = System.currentTimeMillis();
            return loaded;
        }
    }

    private Limits loadLimits() {
        Map<String, String> values = new HashMap<>();
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT setting_key, setting_value FROM nm_setting "
                            + "WHERE setting_key LIKE 'security.login.%'");
            for (Map<String, Object> row : rows) {
                values.put(String.valueOf(row.get("setting_key")),
                        row.get("setting_value") == null ? null
                                : String.valueOf(row.get("setting_value")));
            }
        } catch (RuntimeException ex) {
            // 表未就绪或数据库抖动时不影响登录，沿用旧值
            return cachedLimits;
        }
        return new Limits(
                clamp(parse(values.get(KEY_MAX_FAILURES), DEFAULT_MAX_FAILURES), 1, 100),
                clamp(parse(values.get(KEY_LOCK_MINUTES), DEFAULT_LOCK_MINUTES), 1, 1440),
                clamp(parse(values.get(KEY_WINDOW_MINUTES), DEFAULT_WINDOW_MINUTES), 1, 1440));
    }

    private static int parse(String value, int fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private record Attempt(int failures, Instant lastFailure, Instant lockedUntil) {
    }

    /** 若当前处于锁定期，返回剩余锁定时间。 */
    public Optional<Duration> lockedFor(String clientIp, String username) {
        Attempt attempt = attempts.get(key(clientIp, username));
        if (attempt == null || attempt.lockedUntil() == null) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        if (now.isBefore(attempt.lockedUntil())) {
            return Optional.of(Duration.between(now, attempt.lockedUntil()));
        }
        return Optional.empty();
    }

    /** 记录一次失败；达到阈值则开启锁定。 */
    public void recordFailure(String clientIp, String username) {
        Limits limits = limits();
        Duration window = Duration.ofMinutes(limits.windowMinutes());
        Duration lock = Duration.ofMinutes(limits.lockMinutes());
        Instant now = Instant.now();

        if (attempts.size() > MAX_ENTRIES) {
            purgeExpired(now, window);
        }
        attempts.compute(key(clientIp, username), (k, old) -> {
            int failures = 1;
            if (old != null && old.lastFailure() != null
                    && Duration.between(old.lastFailure(), now).compareTo(window) < 0) {
                failures = old.failures() + 1;
            }
            Instant lockedUntil = failures >= limits.maxFailures() ? now.plus(lock) : null;
            return new Attempt(failures, now, lockedUntil);
        });
    }

    /** 登录成功：清空该组合的失败记录。 */
    public void reset(String clientIp, String username) {
        attempts.remove(key(clientIp, username));
    }

    /** 清理已过窗口且未锁定的条目。 */
    private void purgeExpired(Instant now, Duration window) {
        attempts.entrySet().removeIf(entry -> {
            Attempt attempt = entry.getValue();
            boolean locked = attempt.lockedUntil() != null && now.isBefore(attempt.lockedUntil());
            boolean expired = attempt.lastFailure() != null
                    && Duration.between(attempt.lastFailure(), now).compareTo(window) > 0;
            return !locked && expired;
        });
    }

    private static String key(String clientIp, String username) {
        String ip = clientIp == null ? "unknown" : clientIp;
        String user = username == null ? "" : username.trim().toLowerCase(java.util.Locale.ROOT);
        return ip + "|" + user;
    }
}
