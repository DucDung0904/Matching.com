package com.matching.server.chat;

/**
 * Các ngoại lệ chuyên biệt cho phân hệ Chat Sync / History / Media (không chứa nội dung tin nhắn).
 */
public final class ChatExceptions {

    private ChatExceptions() {}

    public static class ChatForbiddenException extends RuntimeException {
        public ChatForbiddenException(String message) {
            super(message);
        }
    }

    public static class ChatRateLimitException extends RuntimeException {
        private final int retryAfterSeconds;

        public ChatRateLimitException(String message, int retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
        }

        public int getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public static class ChatBackpressureException extends RuntimeException {
        private final int retryAfterSeconds;

        public ChatBackpressureException(String message, int retryAfterSeconds) {
            super(message);
            this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
        }

        public int getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    public static class ChatFeatureDisabledException extends RuntimeException {
        public ChatFeatureDisabledException() {
            super("Tính năng đồng bộ lịch sử chat trên server đang tắt (app.chat.sync.enabled=false)");
        }
    }

    public static class ChatPayloadTooLargeException extends RuntimeException {
        public ChatPayloadTooLargeException(String message) {
            super(message);
        }
    }
}
