package com.superstar.web.service;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 课程进度缓存：优先用 Redis（多实例共享、重启不丢），
 * Redis 不可用时自动退回内存，功能不受影响。
 */
@Service
public class ProgressCache {

    private static final String PREFIX = "ss:progress:";
    private static final Duration TTL = Duration.ofHours(24);

    private final StringRedisTemplate redis;
    private final Map<String, String> local = new ConcurrentHashMap<>();
    private volatile boolean redisOk = true;

    public ProgressCache(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String get(Long userId, String courseKey) {
        String k = PREFIX + userId + ":" + courseKey;
        if (redisOk) {
            try {
                return redis.opsForValue().get(k);
            } catch (Exception e) {
                redisOk = false;
            }
        }
        return local.get(k);
    }

    /** 写入时补一个扫描时间戳（毫秒），命中时原样返回。 */
    public void put(Long userId, String courseKey, String json) {
        try {
            var node = (com.fasterxml.jackson.databind.node.ObjectNode)
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(json);
            node.put("scannedAt", System.currentTimeMillis());
            json = node.toString();
        } catch (Exception ignored) {
        }
        String k = PREFIX + userId + ":" + courseKey;
        if (redisOk) {
            try {
                redis.opsForValue().set(k, json, TTL);
                return;
            } catch (Exception e) {
                redisOk = false;
            }
        }
        local.put(k, json);
    }

    public void evict(Long userId, String courseKey) {
        String k = PREFIX + userId + ":" + courseKey;
        if (redisOk) {
            try {
                redis.delete(k);
            } catch (Exception ignored) {
            }
        }
        local.remove(k);
    }
}
