package com.nm.core.account;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * 登录失败限流（内存实现）。
 *
 * <p>维度：客户端 IP + 用户名（均做归一化）。同一组合连续失败 {@value #MAX_FAILURES} 次后
 * 锁定 {@link #LOCK_DURATION}，期间即使密码正确也拒绝登录；登录成功后清零。</p>
 *
 * <p>说明：单实例内存实现，重启即清空；多实例部署需换成 Redis 等共享存储。
 * 表大小设上限并在写入时清理过期条目，避免被大量随机用户名撑爆内存。</p>
 */
@Component
public class LoginRateLimiter {

    /** 连续失败阈值。 */
    public static final int MAX_FAILURES = 5;

    /** 锁定时长。 */
    public static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    /** 失败计数窗口（超过该时长未再失败则重新计数）。 */
    private static final Duration WINDOW = Duration.ofMinutes(15);

    /** 表大小上限，超过后清理过期条目。 */
    private static final int MAX_ENTRIES = 20_000;

    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();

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
        Instant now = Instant.now();
        if (attempts.size() > MAX_ENTRIES) {
            purgeExpired(now);
        }
        attempts.compute(key(clientIp, username), (k, old) -> {
            int failures = 1;
            if (old != null && old.lastFailure() != null
                    && Duration.between(old.lastFailure(), now).compareTo(WINDOW) < 0) {
                failures = old.failures() + 1;
            }
            Instant lockedUntil = failures >= MAX_FAILURES ? now.plus(LOCK_DURATION) : null;
            return new Attempt(failures, now, lockedUntil);
        });
    }

    /** 登录成功：清空该组合的失败记录。 */
    public void reset(String clientIp, String username) {
        attempts.remove(key(clientIp, username));
    }

    /** 清理已过窗口且未锁定的条目。 */
    private void purgeExpired(Instant now) {
        attempts.entrySet().removeIf(entry -> {
            Attempt attempt = entry.getValue();
            boolean locked = attempt.lockedUntil() != null && now.isBefore(attempt.lockedUntil());
            boolean expired = attempt.lastFailure() != null
                    && Duration.between(attempt.lastFailure(), now).compareTo(WINDOW) > 0;
            return !locked && expired;
        });
    }

    private static String key(String clientIp, String username) {
        String ip = clientIp == null ? "unknown" : clientIp;
        String user = username == null ? "" : username.trim().toLowerCase(java.util.Locale.ROOT);
        return ip + "|" + user;
    }
}
