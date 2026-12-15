-- ============================================================================
-- U3: Kế hoạch hoàn tác V3__chat_history_and_offline_sync.sql
-- Quy trình hoàn tác an toàn:
--   1. Đặt app.chat.sync.enabled=false (hoặc biến môi trường APP_CHAT_SYNC_ENABLED=false)
--      và khởi động lại matching-server để ngắt toàn bộ API /api/chat/** và job dọn dẹp.
--   2. (Tùy chọn) Sao lưu dữ liệu conversations, messages, chat_media + thư mục chat-media-storage.
--   3. Chạy script dưới đây để xóa sạch 3 bảng V3 theo đúng thứ tự khóa ngoại ngược.
--   4. Xóa bản ghi version='3' trong bảng flyway_schema_history nếu muốn chạy lại V3 sau này.
--   5. Không ảnh hưởng bất kỳ bảng nào thuộc V1/V2 và đường chat P2P trực tiếp vẫn hoạt động bình thường.
-- ============================================================================

DROP TABLE IF EXISTS chat_media;
DROP TABLE IF EXISTS messages;
DROP TABLE IF EXISTS conversations;
