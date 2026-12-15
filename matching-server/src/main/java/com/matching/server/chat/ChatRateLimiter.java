package com.matching.server.chat;

import com.matching.server.chat.ChatExceptions.ChatRateLimitException;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Giới hạn tần suất (Sliding Window 60 giây) riêng cho /api/chat/sync, lịch sử và media.
 * Toàn bộ ngưỡng đọc từ app.chat.rate-limit trong application.yml.
 */
@Component
public class ChatRateLimiter {

    public enum Bucket {
        SYNC,
        HISTORY,
        MEDIA
    }

    private final ChatProperties chatProperties;
    private final Map<String, Deque<Long>> windows = Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Deque<Long>> eldest) {
                    return size() > 5000;
                }
            }
    );

    public ChatRateLimiter(ChatProperties chatProperties) {
        this.chatProperties = chatProperties;
    }

    public void checkAllowed(Long userId, Bucket bucket) {
        int maxPerMinute = switch (bucket) {
            case SYNC -> Math.max(1, chatProperties.getRateLimit().getSyncPerMinute());
            case HISTORY -> Math.max(1, chatProperties.getRateLimit().getHistoryPerMinute());
            case MEDIA -> Math.max(1, chatProperties.getRateLimit().getMediaPerMinute());
        };

        String key = bucket.name() + ":" + userId;
        long nowMs = System.currentTimeMillis();
        long cutoffMs = nowMs - 60_000L;

        Deque<Long> deque = windows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (deque) {
            while (!deque.isEmpty() && deque.peekFirst() < cutoffMs) {
                deque.pollFirst();
            }
            if (deque.size() >= maxPerMinute) {
                long oldest = deque.peekFirst() != null ? deque.peekFirst() : nowMs;
                int retryAfter = (int) Math.max(1L, Math.ceil((oldest + 60_000L - nowMs) / 1000.0));
                throw new ChatRateLimitException(
                        "Vượt giới hạn tần suất gọi API chat (" + maxPerMinute + " lượt/phút). Vui lòng thử lại sau.",
                        retryAfter
                );
            }
            deque.addLast(nowMs);
        }
    }

    public void resetAll() {
        windows.clear();
    }
}
