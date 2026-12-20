-- ============================================================================
-- V4: Bổ sung Index còn thiếu cho truy vấn Live Connect & Daily Picks
-- Ghi chú:
--   - Không chạy ALTER TABLE ... AUTO_ID_CACHE=1 vì TiDB Cloud không cho phép
--     đổi AUTO_ID_CACHE giữa 1 và non-1 trên bảng đã tồn tại.
-- ============================================================================

CREATE INDEX idx_cs_proposed_at ON connect_sessions (proposed_at);
CREATE INDEX idx_cs_user2_status ON connect_sessions (user2_id, status);
CREATE INDEX idx_dp_impression_id ON daily_picks (impression_id);
