-- ============================================================================
-- V3: Hệ thống Lịch sử Chat P2P (Local-First + Bản sao có thời hạn + Hàng đợi Offline)
-- Ghi chú:
--   - KHÔNG sửa V1/V2, chỉ thêm bảng mới để bảo toàn 100% dữ liệu cũ.
--   - Không lưu nhị phân ảnh/tệp trong DB (chỉ lưu media_ref + metadata).
--   - Phân trang dùng keyset (conversation_id, id), chưa đọc dùng mốc watermark.
-- ============================================================================

CREATE TABLE IF NOT EXISTS conversations (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_a BIGINT NOT NULL,
    user_b BIGINT NOT NULL,
    last_message_id BIGINT NULL,
    last_message_at DATETIME(3) NULL,
    last_read_a BIGINT NOT NULL DEFAULT 0,
    last_read_b BIGINT NOT NULL DEFAULT 0,
    delivered_a BIGINT NOT NULL DEFAULT 0,
    delivered_b BIGINT NOT NULL DEFAULT 0,
    unread_count_a INT NOT NULL DEFAULT 0,
    unread_count_b INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_conversations_users (user_a, user_b),
    KEY idx_conversations_user_a_last (user_a, last_message_at),
    KEY idx_conversations_user_b_last (user_b, last_message_at),
    CONSTRAINT fk_conversations_user_a FOREIGN KEY (user_a) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_conversations_user_b FOREIGN KEY (user_b) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS messages (
    id BIGINT NOT NULL AUTO_INCREMENT,
    conversation_id BIGINT NOT NULL,
    sender_id BIGINT NOT NULL,
    client_msg_id BINARY(16) NOT NULL,
    type TINYINT NOT NULL DEFAULT 1,
    body VARCHAR(2000) NOT NULL DEFAULT '',
    media_ref VARCHAR(255) NULL,
    media_size BIGINT NULL,
    media_mime VARCHAR(100) NULL,
    media_sha256 CHAR(64) NULL,
    sent_at DATETIME(3) NOT NULL,
    expires_at DATETIME(3) NULL,
    expired_notified BIT(1) NOT NULL DEFAULT b'0',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (id),
    UNIQUE KEY uk_messages_conv_client (conversation_id, client_msg_id),
    KEY idx_messages_conv_id (conversation_id, id),
    KEY idx_messages_sent_at (sent_at),
    KEY idx_messages_expires (expires_at, expired_notified),
    CONSTRAINT fk_messages_conversation FOREIGN KEY (conversation_id) REFERENCES conversations (id) ON DELETE CASCADE,
    CONSTRAINT fk_messages_sender FOREIGN KEY (sender_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS chat_media (
    media_ref VARCHAR(255) NOT NULL,
    conversation_id BIGINT NOT NULL,
    uploader_id BIGINT NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    relative_path VARCHAR(512) NOT NULL,
    mime_type VARCHAR(100) NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 CHAR(64) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (media_ref),
    KEY idx_chat_media_conv (conversation_id),
    KEY idx_chat_media_created (created_at),
    CONSTRAINT fk_chat_media_conv FOREIGN KEY (conversation_id) REFERENCES conversations (id) ON DELETE CASCADE,
    CONSTRAINT fk_chat_media_uploader FOREIGN KEY (uploader_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
