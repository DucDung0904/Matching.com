-- ============================================================================
-- V4: Tối ưu TiDB Cloud AUTO_INCREMENT & bổ sung Index còn thiếu (an toàn idempotent)
-- Ghi chú:
--   - Comment /*T![auto_id_cache] ...*/ được MySQL/MariaDB bỏ qua an toàn,
--     trong khi TiDB Cloud Serverless bật cache ID tập trung (đơn điệu theo thời gian).
-- ============================================================================

ALTER TABLE messages /*T![auto_id_cache] AUTO_ID_CACHE=1 */;

CREATE INDEX idx_cs_proposed_at ON connect_sessions (proposed_at);
CREATE INDEX idx_cs_user2_status ON connect_sessions (user2_id, status);
CREATE INDEX idx_dp_impression_id ON daily_picks (impression_id);
