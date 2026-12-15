-- ============================================================================
-- V2: Module Matching (Sở thích IDF, Bảng hỏi, Tùy chọn tìm kiếm, An toàn,
--     Thống kê người dùng, Impressions, Daily Picks 5 người/ngày, Connect Sessions)
-- ============================================================================

-- 1. Danh mục sở thích chuẩn hóa
CREATE TABLE IF NOT EXISTS interests (
    id BIGINT NOT NULL AUTO_INCREMENT,
    code VARCHAR(64) NOT NULL,
    name_vi VARCHAR(100) NOT NULL,
    category VARCHAR(64) NOT NULL DEFAULT 'GENERAL',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_interests_code (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. Bảng nối Hồ sơ <-> Sở thích (hỗ trợ tính IDF nhanh trên toàn quần thể)
CREATE TABLE IF NOT EXISTS profile_interests (
    user_id BIGINT NOT NULL,
    interest_id BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id, interest_id),
    KEY idx_pi_interest_id (interest_id),
    CONSTRAINT fk_pi_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_pi_interest FOREIGN KEY (interest_id) REFERENCES interests (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. Tùy chọn tìm kiếm & Mục tiêu mối quan hệ (Lọc cứng 2 chiều + Đặc trưng Relationship Goal)
CREATE TABLE IF NOT EXISTS preferences (
    user_id BIGINT NOT NULL,
    preferred_gender VARCHAR(16) NOT NULL DEFAULT 'ALL',
    min_age INT NOT NULL DEFAULT 18,
    max_age INT NOT NULL DEFAULT 35,
    relationship_goal VARCHAR(32) NOT NULL DEFAULT 'SERIOUS_DATING',
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id),
    KEY idx_pref_gender_age (preferred_gender, min_age, max_age),
    CONSTRAINT fk_preferences_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. Bảng hỏi tương thích (Mỗi câu có giá trị trả lời 1..5 và trọng số quan trọng 1..3)
CREATE TABLE IF NOT EXISTS questionnaire_answers (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    question_code VARCHAR(32) NOT NULL,
    answer_value INT NOT NULL,
    importance_weight INT NOT NULL DEFAULT 2,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_qa_user_question (user_id, question_code),
    KEY idx_qa_user_id (user_id),
    CONSTRAINT fk_qa_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. Bảng Chặn / Báo cáo an toàn (Lọc cứng 2 chiều không bao giờ nới lỏng)
CREATE TABLE IF NOT EXISTS user_blocks (
    id BIGINT NOT NULL AUTO_INCREMENT,
    actor_id BIGINT NOT NULL,
    target_id BIGINT NOT NULL,
    action_type VARCHAR(16) NOT NULL DEFAULT 'BLOCK',
    reason VARCHAR(255) NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_blocks_actor_target (actor_id, target_id),
    KEY idx_blocks_target_actor (target_id, actor_id),
    CONSTRAINT fk_blocks_actor FOREIGN KEY (actor_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_blocks_target FOREIGN KEY (target_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 6. Thống kê hoạt động & độ hoàn thiện hồ sơ của từng người dùng
CREATE TABLE IF NOT EXISTS user_stats (
    user_id BIGINT NOT NULL,
    impressions_today INT NOT NULL DEFAULT 0,
    impressions_date DATE NULL,
    impressions_total INT NOT NULL DEFAULT 0,
    inbound_sessions_count INT NOT NULL DEFAULT 0,
    replied_sessions_count INT NOT NULL DEFAULT 0,
    response_rate DOUBLE NOT NULL DEFAULT 0.50,
    last_online_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    profile_completion DOUBLE NOT NULL DEFAULT 0.60,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id),
    KEY idx_user_stats_last_online (last_online_at),
    CONSTRAINT fk_user_stats_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 7. Bảng Impressions (Lưu vết giải thích mọi lượt hiển thị, đặc trưng JSON, lý do, nhãn hành động)
CREATE TABLE IF NOT EXISTS impressions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    candidate_id BIGINT NOT NULL,
    source VARCHAR(16) NOT NULL,
    shown_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    dwell_ms BIGINT NOT NULL DEFAULT 0,
    action VARCHAR(24) NOT NULL DEFAULT 'SHOWN',
    skip_reason VARCHAR(120) NULL,
    score_at_show DOUBLE NOT NULL,
    p_a_to_b DOUBLE NOT NULL DEFAULT 0.0,
    p_b_to_a DOUBLE NOT NULL DEFAULT 0.0,
    features_json TEXT NOT NULL,
    reasons_json TEXT NOT NULL,
    algo_version VARCHAR(32) NOT NULL,
    action_at DATETIME(6) NULL,
    PRIMARY KEY (id),
    KEY idx_imp_user_cand_time (user_id, candidate_id, shown_at),
    KEY idx_imp_cand_source_time (candidate_id, source, shown_at),
    KEY idx_imp_action (action),
    CONSTRAINT fk_imp_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_imp_candidate FOREIGN KEY (candidate_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 8. Bảng Daily Picks (Đóng băng danh sách tối đa 5 gợi ý mỗi ngày + lý do cấu trúc)
CREATE TABLE IF NOT EXISTS daily_picks (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    pick_date DATE NOT NULL,
    rank_order INT NOT NULL,
    candidate_id BIGINT NOT NULL,
    is_exploration_slot BIT(1) NOT NULL DEFAULT b'0',
    score DOUBLE NOT NULL,
    p_a_to_b DOUBLE NOT NULL DEFAULT 0.0,
    p_b_to_a DOUBLE NOT NULL DEFAULT 0.0,
    features_json TEXT NOT NULL,
    reasons_json TEXT NOT NULL,
    algo_version VARCHAR(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    skip_reason VARCHAR(120) NULL,
    impression_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    UNIQUE KEY uk_dp_user_date_cand (user_id, pick_date, candidate_id),
    UNIQUE KEY uk_dp_user_date_rank (user_id, pick_date, rank_order),
    KEY idx_dp_date_cand (pick_date, candidate_id),
    CONSTRAINT fk_dp_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_dp_candidate FOREIGN KEY (candidate_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 9. Bảng Connect Sessions (Phiên kết nối trực tiếp: PROPOSED -> CONNECTED -> ENDED)
--    active_guard_user1 và active_guard_user2 dùng UNIQUE (chỉ khác NULL khi phiên đang hoạt động)
--    để đảm bảo ở tầng CSDL một người không bao giờ nằm trong 2 phiên đang hoạt động cùng lúc.
CREATE TABLE IF NOT EXISTS connect_sessions (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user1_id BIGINT NOT NULL,
    user2_id BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    compatibility_score DOUBLE NOT NULL,
    common_reasons_json TEXT NOT NULL,
    features_json TEXT NULL,
    algo_version VARCHAR(32) NOT NULL DEFAULT 'prior-v1.0',
    user1_accepted BIT(1) NULL,
    user2_accepted BIT(1) NULL,
    user1_end_choice VARCHAR(24) NULL,
    user2_end_choice VARCHAR(24) NULL,
    end_reason VARCHAR(120) NULL,
    active_guard_user1 BIGINT NULL,
    active_guard_user2 BIGINT NULL,
    proposed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    connected_at DATETIME(6) NULL,
    ended_at DATETIME(6) NULL,
    duration_seconds BIGINT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_cs_active_user1 (active_guard_user1),
    UNIQUE KEY uk_cs_active_user2 (active_guard_user2),
    KEY idx_cs_pair_time (user1_id, user2_id, proposed_at),
    KEY idx_cs_status (status),
    CONSTRAINT fk_cs_user1 FOREIGN KEY (user1_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_cs_user2 FOREIGN KEY (user2_id) REFERENCES users (id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Khởi tạo danh mục Sở thích chuẩn (20 sở thích đa lĩnh vực)
INSERT IGNORE INTO interests (code, name_vi, category) VALUES
('coding', 'Lập trình & Công nghệ', 'TECH'),
('coffee', 'Cà phê & Quán xá', 'LIFESTYLE'),
('photography', 'Nhiếp ảnh', 'ARTS'),
('music', 'Âm nhạc & Indie', 'ARTS'),
('travel', 'Du lịch & Khám phá', 'OUTDOORS'),
('art', 'Nghệ thuật & Triển lãm', 'ARTS'),
('books', 'Đọc sách', 'CULTURE'),
('cooking', 'Nấu ăn & Ẩm thực', 'LIFESTYLE'),
('cats', 'Thú cưng & Yêu mèo', 'LIFESTYLE'),
('movie', 'Điện ảnh & Phim', 'ARTS'),
('badminton', 'Cầu lông', 'SPORTS'),
('guitar', 'Đàn Guitar & Acoustic', 'ARTS'),
('gaming', 'Trò chơi điện tử', 'TECH'),
('fitness', 'Gym & Thể hình', 'SPORTS'),
('hiking', 'Leo núi & Cắm trại', 'OUTDOORS'),
('running', 'Chạy bộ', 'SPORTS'),
('design', 'Thiết kế UI/UX', 'TECH'),
('languages', 'Ngoại ngữ & Giao lưu', 'CULTURE'),
('yoga', 'Thiền & Yoga', 'SPORTS'),
('boardgames', 'Board Games', 'LIFESTYLE');

-- Khởi tạo preferences mặc định cho các tài khoản đã có sẵn trong bảng profiles
INSERT IGNORE INTO preferences (user_id, preferred_gender, min_age, max_age, relationship_goal, updated_at)
SELECT
    p.user_id,
    CAST(p.interested_in AS CHAR),
    GREATEST(18, p.age - 5),
    LEAST(60, p.age + 7),
    'SERIOUS_DATING',
    NOW(6)
FROM profiles p;

-- Khởi tạo user_stats mặc định cho các tài khoản đã có sẵn
INSERT IGNORE INTO user_stats (user_id, impressions_today, impressions_total, inbound_sessions_count, replied_sessions_count, response_rate, last_online_at, profile_completion, updated_at)
SELECT
    u.id,
    0,
    0,
    0,
    0,
    0.50,
    NOW(6),
    0.75,
    NOW(6)
FROM users u;
