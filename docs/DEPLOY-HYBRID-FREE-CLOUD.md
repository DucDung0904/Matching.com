# Hướng dẫn Triển khai Hybrid Cloud \$0 (Vercel + Koyeb Free + TiDB Cloud Starter)

Tài liệu hướng dẫn đưa **Matching.com** (nhánh `feat/hybrid-internet`) lên Internet với chi phí **\$0, không cần thẻ tín dụng**, trong khi vẫn giữ nguyên **100% chế độ LAN P2P (`peer-agent` TCP/UDP)** khi chạy tại máy tính/phòng lab.

---

## 1. Cách chế độ Hybrid hoạt động tự động

| Tình huống sử dụng | Kênh truyền tin | Hiện diện Online | Lưu lịch sử & Ảnh/Tệp |
|---|---|---|---|
| **Mở trên Internet (Vercel HTTPS / Điện thoại 4G)** | Tự động chạy **Cloud Relay**: gửi qua `POST /api/chat/sync`, nhận real-time qua STOMP `/topic/chat-events/{userId}` + Typing STOMP `/app/chat/typing` | **STOMP WebSocket Presence** (tự động Online khi mở tab, Offline khi đóng tab) | Lưu trên **TiDB Cloud** (Keyset pagination `0.5ms`, Offline Queue 30 ngày) + Ảnh/Tệp qua `/api/chat/media` (hoặc **Cloudinary Free**) |
| **Chạy tại nhà / phòng Lab LAN (HTTP + Peer Agent)** | Tự động nâng cấp sang **LAN P2P trực tiếp**: TCP Framing `'MP'` (`9101`), UDP Typing & Reliable-UDP (`9201`), TCP File Chunking (`9301`) | **UDP Heartbeat (`8889`)** + fallback STOMP nếu tắt Agent | **SQLite WAL cục bộ** trên Peer Agent + gom lô 3s/20 tin đồng bộ lên Server |

---

## 2. Quy trình Deploy 3 bước (\$0, không cần thẻ tín dụng)

### Bước 1 — Tạo Database trên TiDB Cloud Starter (5 GiB miễn phí)
1. Truy cập https://tidbcloud.com -> đăng nhập bằng GitHub (không cần thẻ).
2. Tạo Cluster mới -> chọn gói **Starter (Free — 5 GiB)**, vùng **Singapore (`ap-southeast-1`)** cho độ trễ thấp nhất từ Việt Nam.
3. Trong SQL Editor của TiDB Cloud, chạy 1 lệnh tạo schema trống:
   ```sql
   CREATE DATABASE IF NOT EXISTS matching_p2p_db CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
   ```
4. Bấm **Connect** -> chọn **Java (JDBC)** để lấy **Host**, **Username**, và bấm **Generate Password** lưu lại mật khẩu.
5. Ghép chuỗi `DB_URL` theo đúng mẫu:
   ```text
   jdbc:mysql://<HOST_TIDB>:4000/matching_p2p_db?useSSL=true&requireSSL=true&enabledTLSProtocols=TLSv1.2,TLSv1.3&serverTimezone=Asia/Ho_Chi_Minh&characterEncoding=UTF-8&rewriteBatchedStatements=true
   ```

---

### Bước 2 — Deploy Backend (`matching-server`) trên Koyeb Free
1. Truy cập https://app.koyeb.com -> đăng nhập bằng GitHub (không cần thẻ).
2. Chọn **Create Web Service -> GitHub** -> chọn repo `DucDung0904/Matching.com`, nhánh **`feat/hybrid-internet`** (hoặc `main` sau khi merge).
3. Cấu hình Build & Instance:
   - **Instance**: `Free` (512 MB RAM, 0.1 vCPU)
   - **Region**: chọn vùng gần nhất khả dụng (ví dụ Singapore / Frankfurt)
   - **Builder**: `Dockerfile`
   - **Work directory (Root directory)**: `matching-server`
   - **Dockerfile location**: `Dockerfile` (tự động nhận `matching-server/Dockerfile`)
   - **Exposed port**: `8080`
   - **Health check path**: `/actuator/health` (HTTP `8080`)
4. Khai báo **Environment Variables** (tham khảo [matching-server/.env.cloud.example](../matching-server/.env.cloud.example)):
   - `PORT` = `8080`
   - `APP_UDP_ENABLED` = `false` *(tắt cổng UDP 8888/8889 trên Cloud PaaS)*
   - `DB_POOL_MAX` = `5` *(giữ RAM ổn định dưới 512 MB)*
   - `JPA_DDL_AUTO` = `validate` *(Flyway tự chạy V1 -> V2 -> V3 an toàn)*
   - `DB_URL` = *(chuỗi JDBC TiDB ở Bước 1)*
   - `DB_USER` = *(username TiDB)*
   - `DB_PASS` = *(password TiDB)*
   - `JWT_SECRET` = *(tự tạo chuỗi ngẫu nhiên dài tối thiểu 64 ký tự)*
   - `APP_CHAT_SYNC_ENABLED` = `true`
   - `APP_CORS_EXTRA_ORIGINS` = *(để trống tạm, sau Bước 3 điền link Vercel nếu dùng domain riêng)*
5. Bấm **Deploy**. Khi log hiển thị `Successfully applied 3 migrations` và trạng thái **Healthy**, ghi lại domain Backend (dạng `https://<ten-app>.koyeb.app`).
6. Kiểm tra nhanh bằng trình duyệt: mở `https://<ten-app>.koyeb.app/actuator/health` -> thấy `{"status":"UP"}` là thành công!

---

### Bước 3 — Deploy Frontend (`matching-frontend`) trên Vercel
1. Truy cập https://vercel.com -> đăng nhập bằng GitHub (không cần thẻ).
2. Chọn **Add New -> Project** -> Import repo `DucDung0904/Matching.com`, nhánh **`feat/hybrid-internet`**.
3. Cấu hình:
   - **Root Directory**: `matching-frontend`
   - **Framework Preset**: `Vite` (Build command `npm run build`, Output `dist`)
   - **Environment Variables**:
     - `VITE_API_BASE_URL` = `https://<ten-app>.koyeb.app/api`
     *(Không cần điền `VITE_SERVER_WS_URL` — ứng dụng tự suy diễn thành `wss://<ten-app>.koyeb.app/ws-matching`)*
4. Bấm **Deploy** -> nhận link công khai dạng **`https://<ten-du-an>.vercel.app`**!
5. Mở link trên Laptop và trên Điện thoại 4G -> tạo 2 tài khoản -> quẹt ghép đôi / Live Connect -> nhắn tin, thả tim, gửi ảnh & kiểm tra trạng thái "Đang nhập..." / "Đã xem" hoạt động real-time qua Internet!

---

### Bước 4 (Tùy chọn) — Lưu ảnh/tệp chat vĩnh viễn với Cloudinary Free
Do ổ đĩa cục bộ trên Koyeb Free sẽ bị làm sạch khi container ngủ đông, nếu muốn ảnh chat không bị mất sau khi server khởi động lại:
1. Tạo tài khoản miễn phí tại https://cloudinary.com (không cần thẻ).
2. Thêm 4 biến môi trường vào dịch vụ trên Koyeb:
   - `APP_CHAT_MEDIA_PROVIDER` = `cloudinary`
   - `CLOUDINARY_CLOUD_NAME` = `<cloud_name>`
   - `CLOUDINARY_API_KEY` = `<api_key>`
   - `CLOUDINARY_API_SECRET` = `<api_secret>`
3. Ảnh vẫn đi qua endpoint `/api/chat/media/{mediaRef}` có kiểm tra JWT + chống IDOR + chặn 2 chiều, và tự động xóa trên Cloudinary khi hủy match / xóa tài khoản / hết hạn Retention.

---

## 3. Lưu ý Vận hành & Cách quay lại Bản LAN Backup

- **Cold Start khi đi demo**: Koyeb Free ngủ sau 1 giờ không có HTTP/WebSocket nào hoạt động. Trước khi demo 3–5 phút, mở `https://<ten-app>.koyeb.app/actuator/health` để đánh thức container.
- **Không chạy Benchmark 1 triệu tin trên TiDB Free**: Bộ `ChatPerformanceBenchmarkTest` chỉ dành cho MariaDB cục bộ; chạy lên TiDB Starter sẽ tiêu tốn hết hạn mức Request Units tháng.
- **Quay về bản sao lưu LAN gốc bất kỳ lúc nào**:
  ```powershell
  git checkout main
  # hoặc về đúng tag backup:
  git checkout v1.0-lan-backup
  ```
