package com.tomato.dispatch.dispatch;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

@Component
@ConditionalOnProperty(name = "tomato.dispatch.redis-enabled", havingValue = "true")
public class RedisDispatchQueue implements DispatchQueue {

    private static final Logger log = LoggerFactory.getLogger(RedisDispatchQueue.class);
    private static final String QUEUE_KEY = "dispatch:jobs";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RedisDispatchQueue(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public void enqueue(DispatchJob job) {
        try {
            String json = objectMapper.writeValueAsString(job);
            redisTemplate.opsForList().rightPush(QUEUE_KEY, json);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to enqueue dispatch job to Redis", ex);
        }
    }

    @Override
    public Optional<DispatchJob> poll(Duration timeout) {
        try {
            String json = redisTemplate.opsForList().leftPop(QUEUE_KEY, timeout);
            if (json == null || json.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, DispatchJob.class));
        } catch (Exception ex) {
            log.warn("Error polling Redis dispatch queue: {}", ex.getMessage());
            try {
                Thread.sleep(1000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            return Optional.empty();
        }
    }

    @Override
    public int size() {
        Long sz = redisTemplate.opsForList().size(QUEUE_KEY);
        return sz != null ? sz.intValue() : 0;
    }
}
