# Matching.com — Hệ thống Lịch sử Chat P2P (Local-First + Bản sao Server + Hàng đợi Offline + Ghi theo Lô)

Tài liệu hướng dẫn vận hành, cấu hình Feature Flag, triển khai mạng LAN và chạy kiểm thử/đo hiệu năng cho phân hệ lịch sử chat P2P của **Matching.com**.

> Chi tiết khảo sát thành phần, 4 sơ đồ tuần tự (Sequence Diagrams), báo cáo kiểm thử, kết quả benchmark 1.000.000 tin nhắn kèm `EXPLAIN` thực tế và kế hoạch hoàn tác xem tại:
> **[docs/CHAT-LOCAL-FIRST-ARCHITECTURE-AND-REPORT.md](docs/CHAT-LOCAL-FIRST-ARCHITECTURE-AND-REPORT.md)**

---

## 1. Kiến trúc tóm tắt

- **Đường giao nhanh (P2P)**: Hai `peer-agent` gửi trực tiếp qua TCP (`0x4D 0x50` header 7 byte) kèm `client_msg_id` (UUID v4) -> trả `TYPE_CHAT_ACK` (`0x02`) và `TYPE_READ_RECEIPT` (`0x04`) theo mốc watermark.
- **Kho cục bộ Local-First (`SQLite WAL`)**: Mỗi người dùng trên `peer-agent` có tệp SQLite riêng (`peer-agent/data/chat-user-<userId>.db`). Tin gửi đi luôn được ghi vào Outbox cục bộ **TRƯỚC** khi gửi TCP P2P và gửi lại theo backoff lũy tiến cho đến khi nhận ACK.
- **Đồng bộ theo lô lên Server (`POST /api/chat/sync`)**: Chỉ **người gửi** gom tin chưa đồng bộ theo chu kỳ `3 giây` hoặc khi đủ `20 tin` (cấu hình được). Server đưa vào `ArrayBlockingQueue` hữu hạn, ghi bằng `JdbcTemplate.batchUpdate` (`INSERT IGNORE`, `rewriteBatchedStatements=true`) và cập nhật `conversations` **đúng 1 lần/hội thoại/lô**.
- **Giao tin Offline (`GET /api/chat/sync?since=...` + `POST /api/chat/sync/ack`)**: Khi đối phương offline, Server giữ bản sao trong giới hạn TTL (mặc định `30 ngày`). Khi online lại, Agent kéo tin bù theo keyset (`id > since`), ghi idempotent vào SQLite và ACK theo mốc watermark. Tin quá TTL chưa giao sẽ kích hoạt thông báo hết hạn cho người gửi qua STOMP `/topic/chat-events/{userId}`.
- **Đọc lịch sử (`Local-First -> Keyset Server`)**: Giao diện đọc SQLite cục bộ trước; khi hết tin cục bộ hoặc đăng nhập trên thiết bị mới (chưa có Agent / DB trống), tự động tải thêm từ Server qua `GET /api/chat/conversations/{id}/messages?before=<id>&limit=30` (keyset `id < ?`, cấm `OFFSET`).
- **Vòng đời & Bảo mật**:
  - Job dọn tin quá hạn `app.chat.retention.days` (mặc định `90 ngày`) xóa theo lô nhỏ `5.000 dòng/lần` có nghỉ giữa các lô (`200ms`), tùy chọn xuất `NDJSON.gz` trước khi xóa.
  - Hủy ghép đôi (`DELETE /api/matches/{matchId}`) hoặc xóa tài khoản (`DELETE /api/users/me`) xóa **ngay lập tức** hội thoại, tin nhắn và tệp media vật lý.
  - Mọi API `/api/chat/**` bắt buộc JWT, kiểm tra thành viên chống IDOR, chặn tuyệt đối cặp người dùng đã chặn hai chiều, áp dụng rate limit và không ghi nội dung tin nhắn / JWT / mật khẩu vào log.

---

## 2. Bật / Tắt Feature Flag (`app.chat.sync.enabled`)

Tính năng mới được bọc hoàn toàn bởi Feature Flag để **không phá vỡ đường chat P2P trực tiếp hiện có**:

### Phía Server (`matching-server`)
- Cấu hình trong `matching-server/src/main/resources/application.yml`:
  ```yaml
  app:
    chat:
      sync:
        enabled: ${APP_CHAT_SYNC_ENABLED:true}
  ```
- Tắt nhanh bằng biến môi trường trước khi khởi động Server (không cần sửa code):
  ```powershell
  $env:APP_CHAT_SYNC_ENABLED = "false"
  .\scripts\start-server.ps1
  ```
- Khi `app.chat.sync.enabled=false`:
  - `GET /api/chat/config` trả `{ "enabled": false, ... }`.
  - Mọi endpoint `/api/chat/**` khác trả `503 Service Unavailable` (`CHAT_SYNC_DISABLED`), job Retention/Expiry tự động bỏ qua.
  - Chat P2P TCP trực tiếp, UDP Typing/Presence, truyền file P2P và toàn bộ chức năng Matching hoạt động hoàn toàn bình thường.

### Phía Peer Agent (`peer-agent`)
- Cấu hình trong `peer-agent/agent-a.properties` hoặc `peer-agent/agent-b.properties`:
  ```properties
  chat.sync.enabled=true
  agent.data.dir=data
  chat.sync.interval.ms=3000
  chat.sync.batch.size=20
  chat.sync.pull.interval.ms=5000
  chat.outbox.retry.base.ms=1000
  chat.outbox.retry.max.ms=30000
  ```
- Đặt `chat.sync.enabled=false` sẽ tắt SQLite/Sync và quay về hàng đợi RAM cũ (`legacyOfflineQueues`).

---

## 3. Bảng tham số cấu hình (`application.yml`)

Toàn bộ hằng số đều đọc từ `matching-server/src/main/resources/application.yml`, có giá trị mặc định trong `ChatProperties.java`:

| Nhóm | Khóa cấu hình | Mặc định | Ý nghĩa |
|---|---|---:|---|
| **Driver JDBC** | `spring.datasource.url` (`rewriteBatchedStatements=true`) | `true` | Bắt buộc để MySQL Connector/J gom `JdbcTemplate.batchUpdate` thành multi-row `INSERT` |
| **Feature Flag** | `app.chat.sync.enabled` | `true` | Bật/tắt toàn bộ phân hệ lịch sử & sync server |
| **Gom lô Agent** | `app.chat.sync.agent-batch-interval-ms` | `3000` | Chu kỳ Agent gom lô gửi lên server (3 giây) |
| **Gom lô Agent** | `app.chat.sync.agent-batch-size` | `20` | Ngưỡng số tin kích hoạt gửi lô ngay trên Agent |
| **Giới hạn lô** | `app.chat.sync.max-batch-size` | `100` | Số tin tối đa trong 1 yêu cầu `POST /api/chat/sync` |
| **Giới hạn tin** | `app.chat.sync.max-body-length` | `2000` | Độ dài ký tự tối đa của `body` |
| **Giới hạn gói** | `app.chat.sync.max-request-bytes` | `524288` | Kích thước tối đa payload sync (512 KB) |
| **Backpressure** | `app.chat.sync.write-queue-capacity` | `512` | Dung lượng `ArrayBlockingQueue` ghi lô phía server |
| **Backpressure** | `app.chat.sync.write-queue-offer-timeout-ms` | `100` | Thời gian chờ tối đa khi hàng đợi đầy trước khi trả `503` |
| **Backpressure** | `app.chat.sync.write-worker-threads` | `2` | Số worker thread tiêu thụ hàng đợi ghi lô |
| **Backpressure** | `app.chat.sync.retry-after-seconds` | `2` | Header `Retry-After` khi từ chối `503 CHAT_WRITE_QUEUE_FULL` |
| **Offline TTL** | `app.chat.sync.offline-ttl-days` | `30` | Thời hạn giữ tin chưa giao (ngày) trước khi hết hạn |
| **Phân trang** | `app.chat.sync.history-default-limit` / `history-max-limit` | `30` / `100` | Số tin mỗi trang keyset `before=<id>` |
| **Retention** | `app.chat.retention.days` | `90` | Thời hạn giữ bản sao lịch sử trên server (ngày) |
| **Retention** | `app.chat.retention.batch-delete-size` | `5000` | Kích thước mỗi lô `DELETE` (tránh khóa bảng lâu) |
| **Retention** | `app.chat.retention.batch-pause-ms` | `200` | Thời gian nghỉ giữa 2 lô xóa (ms) |
| **Retention** | `app.chat.retention.archive-before-delete` | `false` | Bật `true` để xuất `NDJSON.gz` vào `archive-dir` trước khi xóa |
| **Rate Limit** | `app.chat.rate-limit.sync-per-minute` | `120` | Lượt gọi `/api/chat/sync*` tối đa / phút / user |
| **Rate Limit** | `app.chat.rate-limit.history-per-minute` | `180` | Lượt gọi lịch sử & hội thoại tối đa / phút / user |
| **Rate Limit** | `app.chat.rate-limit.media-per-minute` | `30` | Lượt upload/download media tối đa / phút / user |
| **Media Quota** | `app.chat.media.max-file-bytes` / `max-total-storage-bytes` | `10 MB` / `512 MB` | Giới hạn từng tệp & tổng hạn mức thư mục `chat-media-storage` |

---

## 4. Hướng dẫn chạy thực tế trong mạng LAN

### Yêu cầu môi trường
- **Java 17+** (khuyến nghị JDK 17/21), **Node.js 18+**, **MySQL/MariaDB** (XAMPP cổng `3306`).
- Laptop và Điện thoại kết nối **cùng mạng Wi-Fi hoặc Mobile Hotspot** (không bật AP Isolation).

### Khởi động nhanh (3 terminal PowerShell tại thư mục gốc `Matching.com`)

1. **Terminal 1 — Khởi động MySQL + Spring Boot Server (tự chạy Flyway V3 lên `matching_p2p_db`):**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\start-server.ps1
   ```
   - Lắng nghe REST/STOMP tại `http://<LAN_IP>:8080`, UDP Discovery `8888`, UDP Heartbeat `8889`.
   - Kiểm tra cấu hình chat sync: `GET http://127.0.0.1:8080/api/chat/config` (yêu cầu Bearer JWT).

2. **Terminal 2 — Khởi động Peer Agent Dual Mode (tự biên dịch Maven + nạp `sqlite-jdbc`):**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\start-agents.ps1
   ```
   - Tự chạy `mvnw.cmd -f peer-agent\pom.xml compile -q` để tải `sqlite-jdbc` vào `peer-agent\target\dependency\*`.
   - Chạy đồng thời **Agent A** (`9001/9101/9201/9301`) cho Laptop và **Agent B** (`9002/9102/9202/9302`) cho Điện thoại.
   - Cơ sở dữ liệu SQLite cục bộ được tạo tự động tại `peer-agent\data\chat-user-<userId>.db` (WAL mode).

3. **Terminal 3 — Khởi động React Frontend (Vite LAN `0.0.0.0:5173`):**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\start-frontend.ps1
   ```
   - Laptop truy cập `http://<LAN_IP>:5173` (tự kết nối Agent A cổng `9001`).
   - Điện thoại truy cập `http://<LAN_IP>:5173` (tự kết nối Agent B cổng `9002`, hoặc chạy chế độ **Thiết bị mới / Chỉ đọc lịch sử Server** nếu không có Peer Agent cục bộ).

### Kiểm chứng 3 kịch bản E2E trong LAN
1. **Chat P2P trực tiếp + Local-First**: Mở 2 trình duyệt đăng nhập 2 tài khoản đã Match -> gửi tin -> tin hiển thị tức thì qua TCP P2P (`✓ Đã giao P2P`) và sau 3 giây chuyển sang `Đã đồng bộ Server`.
2. **Tắt 1 bên -> Gửi tin Offline -> Bật lại**: Tắt Agent/Trình duyệt User B -> User A gửi 5 tin (lưu Outbox SQLite + đồng bộ lên Server) -> Bật lại User B -> Agent B tự gọi `GET /api/chat/sync?since=...`, kéo đủ 5 tin theo đúng thứ tự và ACK mốc đã nhận.
3. **Mở trên thiết bị mới**: Đăng nhập tài khoản User B trên trình duyệt ẩn danh không gắn Peer Agent (hoặc xóa tệp SQLite) -> Mở tab **Tin Nhắn** -> Giao diện tự tải lịch sử từ Server bằng Keyset pagination (`before=<id>&limit=30`) và nút **Tải tin cũ hơn**.

---

## 5. Hướng dẫn chạy Kiểm thử & Benchmark (Tuyệt đối cô lập khỏi `matching_p2p_db`)

> **NGUYÊN TẮC BẮT BUỘC**: Mọi test tự động chạy trên schema `matching_p2p_qa_test`, và benchmark 1–5 triệu tin chạy trên schema tạm `matching_p2p_chat_bench` (tự động `DROP DATABASE` sau khi xong). **Không bao giờ nạp dữ liệu ảo vào `matching_p2p_db`.**

```powershell
# 1. Chạy kiểm thử Local-First SQLite + Outbox + Fault Tolerance trên Peer Agent
.\mvnw.cmd -f peer-agent\pom.xml test -Dtest=PeerAgentLocalFirstAndFaultToleranceTest

# 2. Chạy kiểm thử Tích hợp, Offline TTL, Bảo mật (IDOR/Block/RateLimit/503/Flag) & Retention trên Server
.\mvnw.cmd -f matching-server\pom.xml test -Dtest=ChatLocalFirstIntegrationTest

# 3. Chạy Benchmark 1.000.000 tin nhắn tổng hợp trên schema riêng matching_p2p_chat_bench
#    (có thể tăng lên tới 5.000.000 bằng "-Dchat.benchmark.rows=5000000")
.\mvnw.cmd -f matching-server\pom.xml test "-Dtest=ChatPerformanceBenchmarkTest" "-Dchat.benchmark.enabled=true" "-Dchat.benchmark.rows=1000000"
```

Kết quả benchmark thô sẽ được xuất ra `matching-server/target/chat-benchmark-results.md`.
