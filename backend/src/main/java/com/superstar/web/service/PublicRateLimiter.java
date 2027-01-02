package com.superstar.web.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 公共接口限流/短期封禁（Redis 固定窗口计数）。
 *
 * - 多实例部署时由 Redis 统一计数；
 * - Redis 暂时不可用时降级为本机内存计数，保证登录入口不直接 500；
 * - 用于验证码创建/校验、背景图代理、人脸上传等匿名或高频入口。
 */
@Service
public class PublicRateLimiter {
    private static final Logger log = LoggerFactory.getLogger(PublicRateLimiter.class);
    private static final long MAX_LOCAL_KEYS = 10_000L;
    private static final DefaultRedisScript<Long> INCR_SCRIPT = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]); "
                    + "if c == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end; "
                    + "return c",
            Long.class);

    private final StringRedisTemplate redis;
    private final Map<String, LocalCounter> localCounters = new ConcurrentHashMap<>();
    private final Map<String, Long> localBans = new ConcurrentHashMap<>();

    public PublicRateLimiter(@Nullable StringRedisTemplate redis) {
        this.redis = redis;
    }

    private static final class LocalCounter {
        long count;
        long expireAt;

        LocalCounter(long count, long expireAt) {
            this.count = count;
            this.expireAt = expireAt;
        }
    }

    /** 在 windowMs 窗口内计数并返回是否未超过 limit。 */
    public boolean allow(String key, int limit, long windowMs) {
        if (key == null || key.isBlank() || limit <= 0 || windowMs <= 0) return true;
        return increment(key, windowMs) <= limit;
    }

    /** 失败计数；达到 maxFailures 后把 banKey 封禁 banMs 毫秒。 */
    public void recordFailure(String failKey, String banKey, int maxFailures, long windowMs, long banMs) {
        if (failKey == null || failKey.isBlank() || maxFailures <= 0) return;
        long count = increment(failKey, windowMs);
        if (count >= maxFailures && banKey != null && !banKey.isBlank()) {
            ban(banKey, banMs);
            log.warn("[security] rate-limit ban key={} seconds={} failures={}", banKey, banMs / 1000, count);
        }
    }

    public void ban(String key, long banMs) {
        if (key == null || key.isBlank() || banMs <= 0) return;
        long until = System.currentTimeMillis() + banMs;
        if (redis != null) {
            try {
                redis.opsForValue().set(key, String.valueOf(until), java.time.Duration.ofMillis(banMs));
                return;
            } catch (Exception e) {
                log.debug("redis ban failed, fallback local: {}", e.toString());
            }
        }
        localBans.put(key, until);
    }

    public boolean isBanned(String key) {
        if (key == null || key.isBlank()) return false;
        if (redis != null) {
            try {
                if (Boolean.TRUE.equals(redis.hasKey(key))) return true;
            } catch (Exception e) {
                log.debug("redis isBanned failed, fallback local: {}", e.toString());
            }
        }
        Long until = localBans.get(key);
        if (until == null) return false;
        if (until <= System.currentTimeMillis()) {
            localBans.remove(key, until);
            return false;
        }
        return true;
    }

    public void clear(String key) {
        if (key == null || key.isBlank()) return;
        localCounters.remove(key);
        localBans.remove(key);
        if (redis != null) {
            try {
                redis.delete(key);
            } catch (Exception e) {
                log.debug("redis clear failed: {}", e.toString());
            }
        }
    }

    private long increment(String key, long windowMs) {
        if (redis != null) {
            try {
                Long count = redis.execute(INCR_SCRIPT, List.of(key), String.valueOf(windowMs));
                if (count != null) return count;
            } catch (Exception e) {
                log.warn("[security] redis rate limiter unavailable, using local fallback: {}", e.toString());
            }
        }
        long now = System.currentTimeMillis();
        if (localCounters.size() > MAX_LOCAL_KEYS) {
            localCounters.entrySet().removeIf(e -> e.getValue().expireAt <= now);
            localBans.entrySet().removeIf(e -> e.getValue() <= now);
        }
        long[] out = new long[1];
        localCounters.compute(key, (k, old) -> {
            long count = 1;
            long expireAt = now + windowMs;
            if (old != null && old.expireAt > now) {
                count = old.count + 1;
                expireAt = old.expireAt;
            }
            out[0] = count;
            return new LocalCounter(count, expireAt);
        });
        return out[0];
    }
}
