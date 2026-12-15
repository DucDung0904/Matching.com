-- Undo V1__baseline_schema.sql (xóa các bảng nền tảng theo thứ tự phụ thuộc khóa ngoại ngược)
DROP TABLE IF EXISTS matches;
DROP TABLE IF EXISTS swipes;
DROP TABLE IF EXISTS profiles;
DROP TABLE IF EXISTS users;
