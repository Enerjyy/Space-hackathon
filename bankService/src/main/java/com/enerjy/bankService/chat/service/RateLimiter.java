package com.enerjy.bankService.chat.service;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class RateLimiter {
    // Simple in-memory rate limiter: 20 messages per minute per conversation
    private static final int MAX_REQUESTS = 20;
    private static final long WINDOW_MS = 60_000; // 1 minute

    private final Map<String, WindowCounter> counters = new ConcurrentHashMap<>();

    public synchronized void checkLimit(String conversationId) {
        String key = conversationId;
        WindowCounter counter = counters.computeIfAbsent(key, k -> new WindowCounter());
        
        long now = Instant.now().toEpochMilli();
        counter.cleanup(now);
        
        if (counter.count >= MAX_REQUESTS) {
            throw new RateLimitedException("Rate limit exceeded: max " + MAX_REQUESTS + " messages per minute");
        }
        
        counter.count++;
        counter.lastRequest = now;
    }

    private static class WindowCounter {
        int count = 0;
        long lastRequest = 0;
        long windowStart = 0;

        void cleanup(long now) {
            if (windowStart == 0 || now - windowStart >= WINDOW_MS) {
                windowStart = now;
                count = 0;
            }
        }
    }

    public static class RateLimitedException extends RuntimeException {
        public RateLimitedException(String message) { super(message); }
    }
}