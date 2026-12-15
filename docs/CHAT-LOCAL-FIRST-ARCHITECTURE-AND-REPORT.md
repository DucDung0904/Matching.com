# Báo cáo Kiến trúc, Kiểm thử & Hiệu năng — Lịch sử Chat P2P Local-First (`Matching.com`)

> Kiến trúc đích: **LOCAL-FIRST (SQLite WAL tại Peer Agent) + BẢN SAO CÓ THỜI HẠN TRÊN SERVER (MariaDB/MySQL) + HÀNG ĐỢI GIAO TIN OFFLINE + GHI THEO LÔ JDBC (`rewriteBatchedStatements=true`)**.
>
> Hướng dẫn cài đặt, bật/tắt Feature Flag và chạy thực tế trong LAN xem tại: [README-CHAT-SYNC.md](../README-CHAT-SYNC.md)

---

## 1. Khảo sát thành phần hiện có & Bảng Tái sử dụng / Mở rộng / Thay thế

Trước khi triển khai, toàn bộ codebase (`matching-server`, `peer-agent`, `matching-frontend`, Flyway `V1`/`V2`) đã được khảo sát chi tiết. Nguyên tắc: **tái sử dụng tối đa thành phần đã chạy tốt, tuyệt đối không viết lại hay phá vỡ chat P2P trực tiếp hiện có**.

| Thành phần hiện có | Vai trò hiện tại | Quyết định | Chi tiết thay đổi / lý do |
|---|---|---|---|
| `V1__baseline_schema.sql`, `V2__matching_module_schema.sql` | Lược đồ `users`, `profiles`, `matches`, `user_blocks`, `connect_sessions`... | **Giữ nguyên 100%** | Tuyệt đối không sửa V1/V2; chỉ bổ sung `V3__chat_history_and_offline_sync.sql` + bản hoàn tác `U3`. |
| `SecurityConfig.java`, `JwtAuthenticationFilter.java`, `JwtService.java` | Xác thực JWT trên mọi `/api/**` | **Tái sử dụng 100%** | Toàn bộ `/api/chat/**` tự động được bảo vệ bằng JWT mà không cần cấu hình auth riêng. |
| `UserBlockRepository.findBlockedPartnerIdsBidirectional` | Kiểm tra chặn hai chiều | **Tái sử dụng 100%** | Dùng trong `ChatAuthorizationService` để cấm đọc/ghi/sync/media/hiển thị hội thoại giữa cặp bị chặn. |
| `MatchRecordRepository`, `ConnectSessionRepository` | Kiểm tra quan hệ ghép đôi & Live Connect | **Tái sử dụng 100%** | Cho phép tạo/đồng bộ hội thoại khi đã Match hoặc có phiên Live Connect `CONNECTED`. |
| `WebSocketStompConfig.java` (`/ws-signaling`, `/topic/**`) | Signaling STOMP real-time | **Tái sử dụng & Mở rộng** | Bổ sung kênh sự kiện `/topic/chat-events/{userId}` cho sự kiện `UNMATCHED` và `OFFLINE_MESSAGES_EXPIRED`. |
| `MatchingAppService.java`, `DiscoverySwipeController.java` | Xử lý Match/Swipe/User | **Mở rộng** | Thêm `DELETE /api/matches/{matchId}` (unmatch) và `DELETE /api/users/me` (xóa tài khoản), móc vào xóa ngay hội thoại + media vật lý. |
| `GlobalExceptionHandler.java` | Chuẩn hóa mã lỗi REST | **Mở rộng** | Bổ sung mapping `403 FORBIDDEN`, `413 PAYLOAD_TOO_LARGE`, `429 TOO_MANY_REQUESTS + Retry-After`, `503 CHAT_WRITE_QUEUE_FULL + Retry-After`, `503 CHAT_SYNC_DISABLED`. |
| `TcpChatFrameCodec.java` (`peer-agent`) | Khung TCP 7 byte `'MP'` (`0x01`, `0x02`, `0x03`) | **Mở rộng tương thích ngược** | Giữ nguyên header 7 byte `'MP'`; thêm `TYPE_READ_RECEIPT = 0x04` (dấu đã đọc theo mốc). |
| `TcpP2PChatManager.java` (`peer-agent`) | Kết nối TCP P2P, gửi tin, trả ACK | **Mở rộng tương thích ngược** | Tích hợp Outbox-First SQLite trước khi gửi TCP + backoff lũy tiến; giữ nguyên constructor 2 tham số & hàng đợi RAM dự phòng khi `chat.sync.enabled=false`. |
| `LocalWebSocketBridgeServer.java`, `PeerAgentMain.java` | Cầu nối WS cục bộ (`9001`/`9002`) giữa React & Agent | **Mở rộng tương thích ngược** | Nhận `authToken` (chỉ giữ trên RAM) trong `BIND_USER`; thêm lệnh `LOCAL_HISTORY_LOAD`, `CHAT_MARK_READ`, `CHAT_SYNC_NOW`. |
| `SimpleJson.java` (`peer-agent`) | Parser JSON phẳng | **Giữ nguyên** | Giữ nguyên cho các module cũ; thêm `JsonCodec.java` cho JSON lồng nhau (`messages[]`, `acceptedItems[]`). |
| `p2pStore.ts`, `peerAgentClient.ts`, `stompClient.ts`, `MessagesPage.tsx` | Giao diện & trạng thái chat P2P | **Mở rộng** | Sinh `clientMsgId` UUID v4; nạp lịch sử Local-First -> tự động fallback Keyset Server (kể cả thiết bị mới không có Agent); hiển thị trạng thái P2P/Sync/Read/TTL; nút Hủy ghép đôi. |
| **Thành phần mới (Server)** | Chưa có kho lịch sử & đồng bộ server | **Tạo mới (bọc Flag)** | Package `com.matching.server.chat.*` (`ChatProperties`, `ChatBatchWriteService`, `ChatHistoryAndSyncService`, `ChatAuthorizationService`, `ChatMediaService`, `ChatRateLimiter`, `ChatRetentionJob`, `ChatController`). |
| **Thành phần mới (Agent)** | Chưa có kho cục bộ bền vững | **Tạo mới (bọc Flag)** | `SqliteLocalChatStore.java` (SQLite WAL), `ServerChatSyncManager.java` (gom lô + kéo offline + ACK mốc), `sqlite-jdbc:3.46.1.3`. |

---

## 2. Kiến trúc lưu trữ & Ghi theo lô (Technical Deep-Dive)

### 2.1. Lược đồ Cơ sở dữ liệu (`V3__chat_history_and_offline_sync.sql`)

- **`conversations`**:
  - Chuẩn hóa cặp người dùng `user_a = MIN(u1, u2)`, `user_b = MAX(u1, u2)` kèm `UNIQUE KEY uk_conversations_users (user_a, user_b)`.
  - Lưu sẵn `last_message_id`, `last_message_at`, mốc watermark `last_read_a`, `last_read_b`, `delivered_a`, `delivered_b` và bộ đếm `unread_count_a`, `unread_count_b`.
  - **Không bao giờ chạy `COUNT(*)` trên bảng `messages`** để tính số tin chưa đọc.
- **`messages`**:
  - `id BIGINT AUTO_INCREMENT PRIMARY KEY` (Clustered Index InnoDB).
  - `client_msg_id BINARY(16) NOT NULL` (nén UUID 16 byte thay vì `CHAR(36)` giúp giảm hơn 50% dung lượng chỉ mục).
  - `UNIQUE KEY uk_messages_conv_client (conversation_id, client_msg_id)`: chốt chặn idempotent tuyệt đối ở tầng DB.
  - `KEY idx_messages_conv_id (conversation_id, id)`: phục vụ phân trang keyset `WHERE conversation_id = ? AND id < ? ORDER BY id DESC LIMIT ?` ở độ phức tạp $O(\log N + \text{limit})$, **cấm `OFFSET`**.
  - `KEY idx_messages_sent_at (sent_at)`: phục vụ Job Retention quét theo lô `WHERE sent_at < ? ORDER BY sent_at ASC LIMIT 5000` không full-scan, không `filesort`.
  - `KEY idx_messages_expires (expires_at, expired_notified)`: phục vụ quét tin offline quá TTL (`30 ngày`).
- **`chat_media`**:
  - Chỉ lưu siêu dữ liệu (`media_ref`, `size_bytes`, `mime_type`, `sha256`, `relative_path`); nhị phân tệp lưu trên đĩa tại `app.chat.media.storage-dir` có kiểm tra MIME allow-list + magic bytes + hạn mức từng tệp (`10 MB`) và hạn mức tổng (`512 MB`).

### 2.2. Cơ chế Ghi theo lô & Hàng đợi hữu hạn (Backpressure)

- **Driver JDBC thực tế**: Dự án dùng `com.mysql:mysql-connector-j:8.3.0` kết nối tới MariaDB 10.11.16 (XAMPP). Đã bật `&rewriteBatchedStatements=true` trong `spring.datasource.url` để MySQL Connector/J viết lại `JdbcTemplate.batchUpdate` thành câu lệnh `INSERT IGNORE INTO messages (...) VALUES (...),(...),...` thực sự.
- **Không dùng Hibernate Batch**: Do khóa chính `id` là `AUTO_INCREMENT` (`IDENTITY`), Hibernate tự động vô hiệu hóa batching. Toàn bộ luồng ghi tin nhắn dùng thuần `JdbcTemplate.batchUpdate` + `TransactionTemplate`.
- **Hàng đợi ghi hữu hạn (`ArrayBlockingQueue`)**:
  - `ChatBatchWriteService` nhận request `POST /api/chat/sync` (tối đa `100` tin/request, payload tối đa `512 KB`) và đẩy vào `ArrayBlockingQueue(capacity = 512)` với `offer(job, 100ms)`.
  - **Hành vi khi hàng đợi đầy**: Từ chối **tường minh** bằng HTTP `503 Service Unavailable` (`error = CHAT_WRITE_QUEUE_FULL`, header `Retry-After: 2`). Peer Agent giữ nguyên trạng thái `UNSYNCED` trong SQLite và gửi lại với backoff lũy tiến — **tuyệt đối không mất âm thầm**.
  - **Đảm bảo độ bền (Durability)**: `CompletableFuture` của HTTP request chỉ hoàn tất **sau khi transaction DB commit xong**.
  - **Cập nhật `conversations` 1 lần/lô**: Với mỗi hội thoại trong lô, server thực hiện đúng 1 truy vấn `SELECT` kiểm tra các `client_msg_id` đã tồn tại (để cộng `unread_count_*` chính xác cho các tin thực sự mới), 1 lệnh `batchUpdate(INSERT IGNORE)`, 1 truy vấn `SELECT` lấy `serverId` và **đúng 1 câu `UPDATE conversations`** cho cả lô.

---

## 3. Sơ đồ tuần tự (Sequence Diagrams)

### 3.1. Luồng Gửi tin (Outbox SQLite -> P2P TCP -> ACK -> Batch Sync lên Server)

```mermaid
sequenceDiagram
    autonumber
    actor UserA as Trình duyệt User A
    participant AgentA as Peer Agent A (SQLite WAL)
    participant AgentB as Peer Agent B (SQLite WAL)
    participant Server as Matching Server (/api/chat/sync)
    participant DB as MariaDB (V3)

    UserA->>AgentA: WS P2P_CHAT_SEND (clientMsgId UUID v4, body, sentAt)
    AgentA->>AgentA: Ghi SQLite Outbox TRƯỚC (p2p_state=PENDING, sync_state=UNSYNCED)
    AgentA->>AgentB: TCP Frame 0x01 ('MP' + JSON payload)
    alt Peer B đang Online trong LAN
        AgentB->>AgentB: Upsert SQLite idempotent (sync_state=SYNCED, không upload lại)
        AgentB-->>AgentA: TCP Frame 0x02 TYPE_CHAT_ACK (clientMsgId)
        AgentA->>AgentA: Cập nhật SQLite p2p_state=ACKED
        AgentA-->>UserA: WS P2P_CHAT_ACK (✓ Đã giao P2P)
    else Peer B đang Offline / Rớt mạng
        AgentA->>AgentA: Giữ p2p_state=PENDING, hẹn retry backoff (1s -> 30s)
    end

    Note over AgentA,Server: Mỗi 3 giây hoặc khi đủ 20 tin UNSYNCED (chỉ người GỬI upload)
    AgentA->>Server: POST /api/chat/sync (Bearer JWT, batch <= 100 tin)
    Server->>Server: Check Flag + JWT + RateLimit + ArrayBlockingQueue(512)
    alt Hàng đợi ghi đầy
        Server-->>AgentA: HTTP 503 CHAT_WRITE_QUEUE_FULL + Retry-After
        AgentA->>AgentA: Giữ nguyên UNSYNCED, backoff lũy tiến & thử lại
    else Xử lý bình thường
        Server->>DB: BEGIN TX -> SELECT existing -> batchUpdate(INSERT IGNORE) -> 1x UPDATE conversations -> COMMIT
        DB-->>Server: Danh sách (clientMsgId, serverId, conversationId)
        Server-->>AgentA: HTTP 200 acceptedClientMsgIds + acceptedItems
        AgentA->>AgentA: Đánh dấu SQLite sync_state=SYNCED + lưu server_id
        AgentA-->>UserA: WS CHAT_SYNC_ACKED (Đã đồng bộ Server)
    end
```

### 3.2. Luồng Nhận tin Offline & Thông báo hết hạn TTL (30 ngày)

```mermaid
sequenceDiagram
    autonumber
    participant AgentA as Peer Agent A (Người gửi)
    participant Server as Matching Server
    participant DB as MariaDB
    participant AgentB as Peer Agent B (Offline -> Online)
    actor UserA as Trình duyệt User A

    Note over AgentB: User B đang Offline (tắt máy / mất mạng)
    AgentA->>Server: POST /api/chat/sync (lô tin gửi cho B)
    Server->>DB: Lưu messages với expires_at = NOW + 30 ngày
    Server-->>AgentA: HTTP 200 acceptedItems

    alt User B online trở lại TRƯỚC 30 ngày
        AgentB->>Server: GET /api/chat/sync?since=<last_pull_since_id>&limit=100
        Server->>DB: Query m.id > since (lọc bỏ blocked 2 chiều & tin chưa giao đã quá TTL)
        DB-->>Server: Danh sách tin theo thứ tự id ASC + nextSinceId
        Server-->>AgentB: HTTP 200 ChatSyncPullResponse
        AgentB->>AgentB: Upsert idempotent vào SQLite (INSERT OR IGNORE) + cập nhật cursor
        AgentB->>Server: POST /api/chat/sync/ack (conversationId, deliveredMessageId=maxId)
        Server->>DB: UPDATE conversations SET delivered_* = GREATEST(delivered_*, maxId)
    else User B Offline QUÁ 30 ngày (Hết hạn TTL)
        Server->>DB: Job định kỳ quét expires_at <= NOW AND expired_notified = 0 AND delivered < m.id
        Server->>DB: UPDATE messages SET expired_notified = 1
        Server-->>UserA: STOMP /topic/chat-events/{userA} (OFFLINE_MESSAGES_EXPIRED)
        Note over UserA: Hiển thị cảnh báo tin chưa giao đã quá hạn TTL (không log nội dung)
    end
```

### 3.3. Luồng Đọc lịch sử (Local-First SQLite -> Fallback Keyset Server / Thiết bị mới)

```mermaid
sequenceDiagram
    autonumber
    actor UI as React MessagesPage
    participant Agent as Peer Agent (SQLite)
    participant Server as Matching Server
    participant DB as MariaDB (idx_messages_conv_id)

    UI->>UI: Mở hội thoại với Partner X
    alt Có kết nối Peer Agent cục bộ
        UI->>Agent: WS LOCAL_HISTORY_LOAD (partnerUserId, limit=30)
        Agent->>Agent: SELECT từ SQLite theo sent_at DESC LIMIT 30
        Agent-->>UI: WS LOCAL_HISTORY_RESULT (messages[], hasMoreLocal, oldestServerId)
        UI->>UI: Hiển thị ngay lập tức (<5ms từ kho cục bộ)
    end

    alt Thiết bị mới (chưa có Agent / SQLite trống) HOẶC người dùng bấm "Tải tin cũ hơn" khi hết kho cục bộ
        UI->>Server: GET /api/chat/conversations/{convId}/messages?before={oldestServerId}&limit=30
        Server->>Server: Kiểm tra JWT + Thành viên hội thoại (chống IDOR) + Chặn 2 chiều + Rate Limit
        Server->>DB: SELECT ... FROM messages WHERE conversation_id=? AND id < ? ORDER BY id DESC LIMIT 31
        DB-->>Server: Tối đa 31 dòng (Keyset Range Scan, O(log N))
        Server-->>UI: HTTP 200 KeysetHistoryResponse (messages ASC, nextBeforeId, hasMore, watermarks)
        UI->>UI: Gộp & khử trùng theo clientMsgId/serverId, giữ nguyên thứ tự thời gian
    end
```

### 3.4. Luồng Vòng đời dữ liệu (Retention Job theo lô & Xóa ngay khi Hủy Match / Xóa tài khoản)

```mermaid
sequenceDiagram
    autonumber
    participant Scheduler as ChatRetentionJob (Cron 03:15)
    actor User as Người dùng (Unmatch / Delete Account)
    participant Service as MatchingAppService / ChatHistoryAndSyncService
    participant DB as MariaDB
    participant Disk as Thư mục Media & Archive

    rect rgb(240, 248, 255)
        Note over Scheduler,Disk: Nhánh A — Job Retention định kỳ (mặc định 90 ngày)
        loop Lặp từng lô 5.000 dòng cho đến khi hết
            Scheduler->>DB: SELECT id, ..., media_ref FROM messages WHERE sent_at < cutoff ORDER BY sent_at ASC LIMIT 5000
            opt app.chat.retention.archive-before-delete = true
                Scheduler->>Disk: Ghi dòng JSON vào chat-retention-YYYYMMDD-HHmmss.ndjson.gz
            end
            Scheduler->>DB: DELETE FROM messages WHERE id IN (...5000 ids...)
            Scheduler->>Disk: Xóa tệp vật lý + metadata chat_media liên quan
            Scheduler->>Scheduler: Thread.sleep(batchPauseMs = 200ms) (nhả khóa InnoDB)
        end
    end

    rect rgb(255, 245, 245)
        Note over User,Disk: Nhánh B — Hủy ghép đôi (DELETE /api/matches/{id}) hoặc Xóa tài khoản (DELETE /api/users/me)
        User->>Service: Gửi yêu cầu có JWT hợp lệ
        Service->>Disk: Xóa ngay toàn bộ tệp media vật lý thuộc hội thoại / user
        Service->>DB: Xóa theo lô messages -> DELETE chat_media -> DELETE conversations -> DELETE match / user
        Service-->>User: HTTP 200 + đẩy STOMP UNMATCHED tới đối phương
    end
```

---

## 4. Báo cáo Kiểm thử & Đo hiệu năng Thực tế

> Toàn bộ kiểm thử chạy trên schema cô lập `matching_p2p_qa_test`, `matching_p2p_qa_mig_empty`, `matching_p2p_qa_mig_legacy` và bộ benchmark 1.000.000 tin nhắn chạy trên schema tạm `matching_p2p_chat_bench` (đã `DROP DATABASE` ngay sau khi đo). **0 dòng dữ liệu tổng hợp nào được nạp vào `matching_p2p_db`.**

### 4.1. Tổng hợp kết quả Kiểm thử Tự động (Unit / Integration / Fault Tolerance / Security / Retention / Regression)

| Bộ kiểm thử | Phạm vi kiểm chứng | Số ca | Kết quả | Thời gian |
|---|---|---:|:---:|---:|
| `PeerAgentLocalFirstAndFaultToleranceTest` (`peer-agent`) | 1. P2P trực tiếp (TCP Framing + ACK + Read Receipt `0x04` + Batch Sync idempotent, bên nhận không tự upload).<br>2. Chịu lỗi: **Kill Agent giữa Outbox và Sync**, Server trả `503`/`500`, gửi lặp cùng lô 2 lần, mất ACK -> bất biến **0 mất tin, 0 trùng tin**.<br>3. Nhận tin Offline & kéo bù trên thiết bị mới đúng thứ tự. | **3 / 3** | **PASS** | 4.92 s |
| `ChatLocalFirstIntegrationTest` (`matching-server`) | 1. Chèn lô idempotent + cập nhật `conversations` đúng 1 lần/lô (gửi lặp lại + gửi đan xen không tạo bản ghi thứ 2, `unread_count` chính xác).<br>2. Phân trang Keyset ổn định, không sót/không trùng khi có tin mới chen vào giữa lúc cuộn.<br>3. Kéo tin Offline (`GET /api/chat/sync?since=`) + ACK watermark + hết hạn TTL 30 ngày sinh thông báo cho người gửi.<br>4. Bảo mật: thiếu JWT (`401`), token giả, chống IDOR người ngoài (`403`), chặn 2 chiều (`403` & ẩn khỏi inbox), Rate Limit (`429 + Retry-After`), Backpressure đầy hàng đợi (`503 CHAT_WRITE_QUEUE_FULL + Retry-After`), Feature Flag `false` (`503 CHAT_SYNC_DISABLED`), kiểm tra loại & kích thước media.<br>5. Retention xóa theo lô nhỏ + xuất `NDJSON.gz` + xóa ngay khi `DELETE /api/matches/{id}` / `DELETE /api/users/me` kèm dọn tệp media vật lý. | **5 / 5** | **PASS** | 10.82 s |
| `QaGroupJDataIntegrityAndMigrationTest` (`matching-server`) | Migrate Flyway `V1 -> V2 -> V3` trên schema trống & schema legacy có sẵn dữ liệu (0 mất dữ liệu cũ), kiểm chứng hoàn tác `U3` không ảnh hưởng V1/V2, đối chiếu Hibernate strict `validate` khớp 100%. | **2 / 2** | **PASS** | 4.19 s |
| Toàn bộ hồi quy chức năng (`matching-server`, trừ benchmark & Monte Carlo 30-seed) | Toàn bộ nhóm QA A–J (Auth, Discovery, Swipe, Daily Picks, Live Connect, Safety, Migration) + Chat V3. | **52 / 52** | **PASS** | ~85 s |
| Kiểm tra biên dịch Frontend (`matching-frontend`) | `tsc --noEmit` + `vite build` sản phẩm (React + TypeScript). | **2 / 2** | **PASS** | 2.98 s |
| Kiểm tra nhật ký nhạy cảm (Audit Log) | Quét toàn bộ lệnh `log.*` và `console.*` trong Server, Peer Agent và Frontend: **0 nội dung tin nhắn, 0 JWT, 0 mật khẩu** bị ghi log. | **Pass** | **PASS** | — |

### 4.2. Kết quả Benchmark Hiệu năng trên 1.000.000 tin nhắn tổng hợp (`matching_p2p_chat_bench`)

**Môi trường đo thực tế**: Windows 11, Java 21, MariaDB `10.11.16` (XAMPP mặc định, `innodb_buffer_pool_size = 16 MB`), driver `com.mysql:mysql-connector-j:8.3.0` với `rewriteBatchedStatements=true`.

#### A. Thông lượng Ghi từng tin vs Ghi theo lô (`JdbcTemplate` / `PreparedStatement` batch + `INSERT IGNORE`)

| Chế độ ghi | Số tin mẫu | Thông lượng (tin/giây) | Tăng tốc so với ghi từng tin |
|---|---:|---:|---:|
| Row-by-row (`autoCommit=true`, từng lệnh đơn) | 3,000 | **1,385** | 1.0x |
| Batch JDBC (`batchSize=100`, `INSERT IGNORE`) | 10,000 | **52,705** | **38.0x** |
| Batch JDBC (`batchSize=1000`, `INSERT IGNORE`) | 20,000 | **91,706** | **66.2x** |

> Toàn bộ **1.000.000 tin nhắn** tổng hợp (kèm 3 chỉ mục phụ + `UNIQUE(conversation_id, client_msg_id)`) được nạp hoàn tất chỉ trong **17.24 giây** (~58.000 tin/giây duy trì kèm `ANALYZE TABLE` ở 5 mốc).

#### B. Tốc độ tăng trưởng kích thước CSDL theo số lượng tin (`information_schema.TABLES`)

| Mốc số tin | Thời gian nạp tích lũy (s) | Data (MB) | Index (MB) | Tổng (MB) | Trung bình (Bytes / tin) |
|---:|---:|---:|---:|---:|---:|
| 100,000 | 1.81 | 16.55 | 9.55 | **26.09** | 273.6 |
| 250,000 | 4.18 | 40.58 | 25.59 | **66.17** | 277.5 |
| 500,000 | 8.53 | 80.63 | 46.66 | **127.28** | 266.9 |
| 750,000 | 13.02 | 121.67 | 67.75 | **189.42** | 264.8 |
| **1,000,000** | **17.24** | **161.72** | **87.78** | **249.50** | **261.6** |

```mermaid
xychart-beta
    title "Tang truong kich thuoc bang messages (MB) tu 100k den 1M tin"
    x-axis ["100k", "250k", "500k", "750k", "1M"]
    y-axis "Tong dung luong Data + Index (MB)" 0 --> 280
    bar [26.09, 66.17, 127.28, 189.42, 249.50]
    line [16.55, 40.58, 80.63, 121.67, 161.72]
```
*(Cột: Tổng Data + Index MB; Đường: phần Data MB. Tăng trưởng tuyến tính hoàn hảo ~250 MB / 1 triệu tin văn bản ~75 ký tự, tương đương ~1.25 GB cho 5 triệu tin).*

#### C. Phân trang KEYSET (`id < ?`) vs `OFFSET` (hội thoại 200.000 tin trong bảng 1.000.000 tin, `limit = 30`)

| Độ sâu cuộn (bản ghi) | Keyset p50 (ms) | Keyset p95 (ms) | `OFFSET` p50 (ms) | `OFFSET` p95 (ms) | Tỉ lệ nhanh hơn (p95) |
|---:|---:|---:|---:|---:|---:|
| 0 (mở chat) | 0.224 | **0.321** | 0.217 | 0.302 | 0.9x |
| 10,000 | 0.240 | **0.400** | 14.372 | 24.676 | **61.7x** |
| 50,000 | 0.235 | **0.472** | 139.521 | 145.371 | **307.9x** |
| 100,000 | 0.231 | **0.520** | 288.682 | 396.588 | **762.2x** |
| 180,000 (cuộn sâu) | 0.162 | **0.227** | 506.852 | 577.204 | **2,545.0x** |

```mermaid
xychart-beta
    title "Do tre p95 (ms): OFFSET (cot) vs KEYSET (duong) theo do sau cuon"
    x-axis ["0", "10k", "50k", "100k", "180k"]
    y-axis "Do tre p95 (ms)" 0 --> 600
    bar [0.302, 24.676, 145.371, 396.588, 577.204]
    line [0.321, 0.400, 0.472, 0.520, 0.227]
```

> [!IMPORTANT]
> **Phát hiện thực tế về Optimizer của MariaDB 10.11 khi đo benchmark**:
> Ở lần đo đầu tiên không có index hint (`WHERE conversation_id = 1 AND id < ? ORDER BY id DESC LIMIT 30`), bộ tối ưu hóa MariaDB 10.11 đã hạ bậc kế hoạch truy vấn từ `range` (`key_len = 16`) xuống `ref` (`key_len = 8`, chỉ dùng cột `conversation_id`) tại độ sâu 50k–100k, khiến p95 tăng vọt lên **303.03 ms** do quét ngược từ cuối hội thoại. Sau khi bổ sung `FORCE INDEX (idx_messages_conv_id)` vào cả `ChatHistoryAndSyncService` và benchmark, MariaDB buộc phải dùng `type = range` với `key_len = 16` (nhảy B-tree trực tiếp vào `(conversation_id, beforeId)`), kéo p95 tại độ sâu 100k xuống chỉ còn **0.520 ms** (**nhanh hơn 582x** so với chưa tối ưu và **762.2x** so với `OFFSET`).

#### D. Kết quả `EXPLAIN` thực tế từ MariaDB 10.11.16

**1. Keyset tối ưu (`FROM messages FORCE INDEX (idx_messages_conv_id) WHERE conversation_id = 1 AND id < ? ORDER BY id DESC LIMIT 30`):**
```text
id | select_type | table    | type  | possible_keys        | key                  | key_len | ref  | rows   | Extra
1  | SIMPLE      | messages | range | idx_messages_conv_id | idx_messages_conv_id | 16      | null | 210186 | Using where
```
*(Khóa tổng hợp đủ 16 byte = `BIGINT conversation_id (8B)` + `BIGINT id (8B)` -> nhảy B-tree trực tiếp vào mốc `id < ?` và dừng ngay sau 30 dòng).*

**2. `OFFSET` (`WHERE conversation_id = 1 ORDER BY id DESC LIMIT 30 OFFSET 100000`):**
```text
id | select_type | table    | type  | possible_keys                                | key                  | key_len | ref  | rows   | Extra
1  | SIMPLE      | messages | range | uk_messages_conv_client,idx_messages_conv_id | idx_messages_conv_id | 8       | null | 421304 | Using where
```
*(Chỉ dùng `key_len = 8`, buộc phải đọc và bỏ qua 100.000 bản ghi trước khi trả 30 dòng -> độ trễ tăng tuyến tính $O(\text{offset})$).*

**3. Retention Batch SELECT (`WHERE sent_at < ? ORDER BY sent_at ASC LIMIT 5000`):**
```text
id | select_type | table    | type  | possible_keys        | key                  | key_len | ref  | rows | Extra
1  | SIMPLE      | messages | index | idx_messages_sent_at | idx_messages_sent_at | 7       | null | 5000 | Using where; Using index
```
*(Quét chỉ mục bao phủ đúng `5000` dòng trên `idx_messages_sent_at`, không full-scan, không `Using filesort`).*

#### E. Hiệu năng Job Retention (xóa 50.000 dòng quá hạn theo lô 5.000 dòng/lần)
- Tổng số dòng quá hạn đã xóa: **50,000** (`10 lô x 5,000`).
- Tổng thời gian thực thi (đã gồm nghỉ 20 ms/lô): **0.74 giây** (**67,398 dòng/giây**).
- Thời gian giữ khóa InnoDB mỗi lô: trung bình **48.9 ms**, tối đa **55.3 ms** (không gây treo hay khóa bảng kéo dài).

### 4.3. Danh sách Giới hạn đã biết & Khuyến nghị Vận hành

1. **`innodb_buffer_pool_size` mặc định của XAMPP (16 MB)**: Khi bảng `messages` vượt quá hàng triệu dòng (~250 MB / 1M tin), buffer pool 16 MB sẽ gây đổi trang đĩa thường xuyên cho truy vấn nguội. Khuyến nghị sản phẩm đặt `innodb_buffer_pool_size` tối thiểu `512M–2G`.
2. **Rate Limiter & BlockingQueue hiện ở phạm vi 1 node (In-Memory)**: `ChatRateLimiter` và `ChatBatchWriteService.ArrayBlockingQueue` dùng bộ nhớ JVM, rất nhanh cho triển khai 1 server LAN/vừa. Khi mở rộng nhiều instance `matching-server` sau Load Balancer, cần chuyển Rate Limit sang Redis và hàng đợi ghi sang Kafka/RabbitMQ (hoặc partition theo `conversation_id`).
3. **Đồng hồ lệch (Clock Skew) trên thiết bị người dùng**: `sent_at` do máy gửi tạo phục vụ hiển thị thời điểm gửi cục bộ, còn thứ tự đồng bộ/keyset trên Server luôn căn cứ theo `messages.id` tăng đơn điệu phía Server nên không bị ảnh hưởng bởi lệch giờ client.
4. **Học thiết bị mới không có Peer Agent cục bộ**: Khi đăng nhập trên trình duyệt chưa cài Peer Agent, người dùng vẫn đọc được lịch sử đầy đủ từ Server bằng Keyset pagination (`GET /api/chat/conversations/{id}/messages`), nhưng gửi tin P2P trực tiếp vẫn cần kết nối Peer Agent cục bộ (thiết kế P2P LAN của ứng dụng).
5. **Tệp Media lưu cục bộ đĩa Server**: Hiện lưu tại `matching-server/chat-media-storage` có hạn mức tổng 512 MB. Với quy mô lớn nên chuyển lớp lưu trữ trong `ChatMediaService` sang Object Storage (S3/MinIO) và giữ nguyên hợp đồng `media_ref`.

---

## 5. Danh sách Thay đổi Giao thức / Lược đồ & Kế hoạch Hoàn tác

### 5.1. Danh sách thay đổi Lược đồ CSDL (Flyway `V3`)
- **Tệp thêm mới**: `matching-server/src/main/resources/db/migration/V3__chat_history_and_offline_sync.sql`
- **Không chỉnh sửa**: `V1__baseline_schema.sql`, `V2__matching_module_schema.sql` giữ nguyên checksum 100%.
- **Bảng mới**: `conversations`, `messages` (`BINARY(16)` `client_msg_id`, `UNIQUE(conversation_id, client_msg_id)`, `KEY(conversation_id, id)`, `KEY(sent_at)`, `KEY(expires_at, expired_notified)`), `chat_media`.
- **Tham số kết nối DB**: Bổ sung `&rewriteBatchedStatements=true` trên URL JDBC MySQL Connector/J.

### 5.2. Danh sách thay đổi Giao thức P2P & Local WebSocket Bridge (Tương thích ngược 100%)
1. **TCP P2P Framing (`TcpChatFrameCodec` & `TcpP2PChatManager`)**:
   - Giữ nguyên Header 7 byte (`0x4D 0x50` + 1B `TYPE` + 4B Big-Endian `LENGTH`).
   - Frame `0x01` (`TYPE_CHAT_MESSAGE`): bổ sung các trường JSON tùy chọn `clientMsgId` (UUID v4), `conversationId`, `sentAt`, `msgType`, `mediaRef`, `mediaSize`, `mediaMime`, `mediaSha256` (vẫn giữ `messageId`, `content`, `senderUserId` để Agent cũ đọc bình thường).
   - Frame mới `0x04` (`TYPE_READ_RECEIPT`): gửi dấu đã đọc theo mốc (`conversationId`, `lastReadServerId`, `lastReadClientMsgId`, `readAt`) thay vì từng tin.
2. **Local WebSocket Bridge (`LocalWebSocketBridgeServer`)**:
   - `BIND_USER`: thêm trường tùy chọn `authToken` (chỉ giữ trong RAM của `AgentConfig`, tuyệt đối không ghi xuống đĩa hay log).
   - Lệnh mới từ Frontend -> Agent: `LOCAL_HISTORY_LOAD`, `CHAT_MARK_READ`, `CHAT_SYNC_NOW`.
   - Sự kiện mới từ Agent -> Frontend: `LOCAL_HISTORY_RESULT`, `CHAT_SYNC_ACKED`, `OFFLINE_MESSAGES_PULLED`, `OFFLINE_MESSAGES_EXPIRED`, `P2P_READ_RECEIPT`.
3. **REST API & STOMP mới (`matching-server`)**:
   - REST `/api/chat/*`: `GET /config`, `GET /conversations`, `POST /conversations/ensure`, `POST /sync`, `GET /sync`, `POST /sync/ack`, `GET /conversations/{id}/messages`, `POST /media`, `GET /media/{mediaRef}`.
   - REST bổ sung vòng đời: `DELETE /api/matches/{matchId}`, `DELETE /api/users/me`.
   - STOMP topic mới: `/topic/chat-events/{userId}` (`UNMATCHED`, `OFFLINE_MESSAGES_EXPIRED`).
4. **Thư viện bổ sung cho `peer-agent`**:
   - `org.xerial:sqlite-jdbc:3.46.1.3`, `org.slf4j:slf4j-nop:2.0.13` (được `maven-dependency-plugin` copy vào `peer-agent/target/dependency/`).

### 5.3. Kế hoạch Hoàn tác (Rollback Plan)

Nếu cần tắt tính năng hoặc hoàn tác hoàn toàn về trạng thái V2 mà **không ảnh hưởng dữ liệu người dùng/match hay đường chat P2P trực tiếp**:

1. **Bước 1 — Tắt tức thời không cần downtime DB (Kill Switch)**:
   - Đặt `APP_CHAT_SYNC_ENABLED=false` (hoặc `app.chat.sync.enabled: false` trong `application.yml`) và khởi động lại `matching-server`.
   - Đặt `chat.sync.enabled=false` trong `peer-agent/agent-a.properties` và `agent-b.properties`, khởi động lại `peer-agent`.
   - Hiệu lực ngay lập tức: toàn bộ `/api/chat/**` ngừng ghi/đọc, job Retention dừng, Agent quay về đường TCP P2P + RAM queue cũ.
2. **Bước 2 — Sao lưu dữ liệu (tùy chọn)**:
   - Dump 3 bảng `conversations`, `messages`, `chat_media` bằng `mysqldump` và sao lưu thư mục `matching-server/chat-media-storage`.
3. **Bước 3 — Chạy script hoàn tác DB (`U3`)**:
   - Thực thi [U3__undo_chat_history_and_offline_sync.sql](../matching-server/src/main/resources/db/migration/U3__undo_chat_history_and_offline_sync.sql):
     ```sql
     DROP TABLE IF EXISTS chat_media;
     DROP TABLE IF EXISTS messages;
     DROP TABLE IF EXISTS conversations;
     ```
   - Xóa bản ghi version `'3'` trong `flyway_schema_history` (nếu dự định áp dụng lại V3 sau khi sửa):
     ```sql
     DELETE FROM flyway_schema_history WHERE version = '3';
     ```
4. **Bước 4 — Dọn kho cục bộ (tùy chọn)**:
   - Xóa thư mục `peer-agent/data/chat-user-*.db*` và `matching-server/chat-media-storage`.
   - Toàn bộ dữ liệu `users`, `profiles`, `swipes`, `matches`, `daily_picks`, `connect_sessions` (V1/V2) được bảo toàn 100% (đã kiểm chứng tự động trong `QaGroupJDataIntegrityAndMigrationTest`).
