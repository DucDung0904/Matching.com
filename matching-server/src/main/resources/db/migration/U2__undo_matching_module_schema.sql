-- Undo V2__matching_module_schema.sql (xóa các bảng theo thứ tự phụ thuộc khóa ngoại ngược)
DROP TABLE IF EXISTS connect_sessions;
DROP TABLE IF EXISTS daily_picks;
DROP TABLE IF EXISTS impressions;
DROP TABLE IF EXISTS user_stats;
DROP TABLE IF EXISTS user_blocks;
DROP TABLE IF EXISTS questionnaire_answers;
DROP TABLE IF EXISTS preferences;
DROP TABLE IF EXISTS profile_interests;
DROP TABLE IF EXISTS interests;
