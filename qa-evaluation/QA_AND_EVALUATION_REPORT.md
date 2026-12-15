# Báo Cáo Kiểm Thử Độc Lập (Nhóm A–J) & Đánh Giá Thuật Toán Gợi Ý — Matching.com

> [!IMPORTANT]
> **Phạm vi 2 giai đoạn của báo cáo:** **Mục 1–6** lưu giữ nguyên trạng **báo cáo kiểm thử độc lập Giai đoạn 1** (chạy trên cụm QA cô lập khi `SHA256_DIFF_COUNT=0`). **Mục 7** ghi nhận kết quả **Giai đoạn 2**: vá toàn bộ **4 lỗi P1 (`DEF-01..04`)** và tối ưu **5 nhóm P2 (`DEF-05..09`)** theo yêu cầu nâng cấp, kèm kiểm thử hồi quy `47/47` backend và `2/2` Playwright/WCAG/Lighthouse trên CSDL QA tách biệt (`PROD_DB_DIFF_COUNT=0` trên `matching_p2p_db`).

---

## 1. Môi Trường, Cấu Hình, Bằng Chứng Cô Lập & Tái Lập

### 1.1. Môi trường thực thi & phiên bản mã nguồn
- **Hệ điều hành:** `Microsoft Windows NT 10.0.26300.0` ([environment_before.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/environment_before.txt))
- **Runtime:** JDK `21.0.12.1` (biên dịch mục tiêu Java `17`), Node.js `v24.20.0`, MariaDB `10.11.16` (XAMPP `127.0.0.1:3306`), Spring Boot `3.2.5`, Vite `5.4.21`
- **Quản lý mã nguồn:** Thư mục làm việc không phải Git repository (`git rev-parse` trả `fatal: not a git repository`), nên tính toàn vẹn được kiểm chứng bằng **bảng băm SHA-256 cho toàn bộ 124 tệp sản phẩm**.
- **Cấu hình thuật toán sản phẩm** ([application.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/application.yml#L47-L88)): `algo_version = "prior-v1.0"`, trọng số `w = {interests: 0.30, questionnaire: 0.20, relationshipGoal: 0.15, learnedAffinity: 0.15, activity: 0.10, responseRate: 0.05, profileCompletion: 0.05}`, Daily (`picks=5`, `cap=8`, `mmrLambda=0.70`, `explorationTemp=0.15`, `explorationRank=6..20`), Live Connect (`theta0=0.65`, `thetaMin=0.40`, `gamma=0.005/s`, `betaStarvation=0.30`, `proposalTimeout=10s`, `maxWait=120s`).
- **Hồ sơ kiểm thử cô lập (`test`)** ([application-test.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/test/resources/application-test.yml)): `matching_p2p_qa_test`, `ddl-auto: update`, HTTP `18080`, Vite `15173`, Peer Agents QA `19001..19302`, UDP `18888`/`18889`, `tick-interval-ms: 500`.

### 1.2. Bằng chứng bất biến mã nguồn & tách biệt CSDL
- **SHA-256 mã sản phẩm (`124` tệp trước vs sau):** [product_sha256_before.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/product_sha256_before.txt) vs [product_sha256_after.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/product_sha256_after.txt) → `SHA256_FILES_CHECKED=124`, `SHA256_DIFF_COUNT=0`.
- **CSDL sản phẩm `matching_p2p_db`:** [prod_db_before.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/prod_db_before.txt) vs [prod_db_after.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/prod_db_after.txt) → `PROD_DB_DIFF_COUNT=0` (`users=7, profiles=7, swipes=7, matches=2, interests=22, profile_interests=36, preferences=7, questionnaire_answers=35, user_blocks=0, user_stats=7, impressions=29, daily_picks=19, connect_sessions=5`).
- **Tài nguyên kiểm thử bổ sung (đều nằm ngoài mã sản phẩm):**
  - JUnit/QA Java: `matching-server/src/test/java/com/matching/server/qa/**` & [application-test.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/test/resources/application-test.yml)
  - Bộ dữ liệu công khai: [SpeedDating.arff](file:///d:/N3%20HK1/Matching.com/qa-evaluation/datasets/SpeedDating.arff) (`4,996,633` bytes, OpenML ID `40536`, license `Public`)
  - Playwright + Axe + Lighthouse cô lập: [matching-e2e-a11y.spec.ts](file:///d:/N3%20HK1/Matching.com/qa-evaluation/e2e-ui/tests/matching-e2e-a11y.spec.ts) & [run-e2e-and-lighthouse.ps1](file:///d:/N3%20HK1/Matching.com/qa-evaluation/e2e-ui/run-e2e-and-lighthouse.ps1)

### 1.3. Lệnh chạy tái lập
```powershell
# 1. Nhóm A, B, C, D
cd "d:\N3 HK1\Matching.com\matching-server"
.\mvnw.cmd test "-Dtest=QaGroupAHardFilterPropertyTest,QaGroupBScoringFunctionTest,QaGroupCDailyRecommendationsIntegrationTest,QaGroupDLiveConnectStateMachineTest"

# 2. Nhóm E, F
.\mvnw.cmd test "-Dtest=QaGroupEConcurrencyChaosTest,QaGroupFNetworkFaultAndRecoveryTest"

# 3. Nhóm G, H, J
.\mvnw.cmd test "-Dtest=QaGroupGPerformanceScaleAndSoakTest,QaGroupHSecuritySafetyPrivacyTest,QaGroupJDataIntegrityAndMigrationTest"

# 4. Đánh giá chất lượng thuật toán (Bước 3 - 30 seeds + SpeedDating.arff)
.\mvnw.cmd test "-Dtest=QaAlgorithmStatisticalEvaluationTest"

# 5. Nhóm I - E2E hai trình duyệt + Axe + Lighthouse trên cụm QA cô lập (18080/15173/19001/19002)
powershell -ExecutionPolicy Bypass -File "d:\N3 HK1\Matching.com\qa-evaluation\e2e-ui\run-e2e-and-lighthouse.ps1"
```

---

## 2. Bảng Tổng Hợp Tiêu Chí Chấp Nhận Đã Khóa (Scorecard PASS/FAIL)

| Hạng mục tiêu chí khóa | Ngưỡng mục tiêu | Kết quả đo thực tế | Trạng thái |
|---|---|---|---|
| **Lỗi đồng thời P0 (>= 1.000 vòng)** | `0` vi phạm P0 | `0` double-match, `0` orphan, `0` vi phạm lọc cứng, `0` match trùng qua **1.200 vòng / 3.714 đề xuất**; tấn công DB `UNIQUE` 16 luồng chỉ lọt `1/16` | **PASS** |
| **Độ trễ ghép cặp theo mạng** | LAN `p95 < 1s`; WAN `200ms+2% p95 < 3s` | LAN `p95 = 19.37 ms`; WAN trong nước `p95 = 47.28 ms`; WAN xa (`200ms + 2%`) `p95 = 225.44 ms`; di động yếu burst `p95 = 749.58 ms` | **PASS** |
| **Chất lượng gợi ý vs Random / Popularity** | Vượt Random (p<0.05) & không bị bẫy Popularity | `realizedMatchRate = 0.9105` vs Random `0.4202` (`p=0.000002`) vs MostPopular `0.1052` (`p=0.000002`); `ndcg@5 = 0.9418` vs `0.5141` / `0.7413` | **PASS** |
| **Công bằng (Gini & Cap <= 8)** | `Gini <= score-only`, `maxExposure <= 8` | `Gini = 0.2407` vs `PriorOnly 0.3199` (`p=0.000002`), `maxExposure <= 8` trên mọi kịch bản đa quy mô & lệch giới tính | **PASS** |
| **Hiệu năng API 30 người dùng đồng thời** | `p95 < 100 ms` cho mọi API chính | Lần 1 `/api/recommendations/today p95 = 117.816 ms` (**FAIL SLA**); lần 2 `p95 = 94.18 ms` (`max = 131.02 ms`). Ngoài ra rò rỉ map `processedIdempotencyKeys` không giới hạn (`2500` mục) | **FAIL (P2)** |
| **An toàn chặn 2 chiều & Bảo mật API** | `0` rò rỉ chặn / IDOR / endpoint hở | Rò rỉ người bị chặn ở Frozen Daily (`[178, 179]`), Discovery (`[179]`), Matches (`[178]`); `POST /api/peers/interaction` HTTP `200` không JWT; `/api/swipes` burst `30/30` | **FAIL (P1)** |
| **Máy trạng thái Live Connect** | Chặn mọi chuyển trạng thái không hợp lệ | `handleEndSessionInternal` nhận `CONTINUE_FRIEND` khi còn `PROPOSED`; `handleDeclineProposalInternal` hủy được phiên `CONNECTED` | **FAIL (P1)** |
| **UI E2E & WCAG 2.1 AA / Lighthouse** | E2E thông suốt; `0` axe serious/critical; Touch `>=44px`; Lighthouse `>=90` | Lighthouse A11y **`93/100`** (4 routes) & E2E trọn vòng **`17.2s` PASS**; **NHƯNG** Strict WCAG Gate **FAIL** (`color-contrast` serious ở `/connect`, `/messages`; `<44px` trên 5/5 màn hình; Modal không đóng bằng `Escape`; `user-scalable=no`) | **PARTIAL FAIL (P2)** |
| **Thử trên 2–3 thiết bị LAN vật lý** | Test thực tế đa thiết bị Wi-Fi/Hotspot | Mới chạy được 2 trình duyệt độc lập + 2 Peer Agents thật (`19001`/`19002`) trên cùng máy chủ | **Chưa kiểm chứng** trên thiết bị vật lý thứ 2–3 |

---

## 3. Kết Quả Chi Tiết Từng Nhóm Kiểm Thử (Nhóm A → J)

### Nhóm A — Lọc cứng hai chiều (`QaGroupAHardFilterPropertyTest`) — **4/4 PASS (0.534s)**
- Kiểm chứng khớp tuổi & giới tính **2 chiều** đúng biên (`age == minAge`, `age == maxAge`, sai `±1` tuổi bị loại, `ALL` chỉ 1 chiều vẫn loại), chặn/báo cáo 2 chiều, đã match, đã thích, bỏ qua trong cửa sổ `14 ngày` (`7 ngày` khi quần thể nhỏ `< 15`), chính mình, và quần thể nhỏ `< 5` ứng viên không độn người không hợp lệ.
- Property-based fuzzing (`500` thử nghiệm ngẫu nhiên, `9.710` lượt batch viewer, `114.050` cặp đối xứng Live Connect → [group_a_property_summary.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_a_property_summary.txt)): `0` vi phạm lọc cứng, tính đối xứng `passesLiveConnectFilter(A,B) == passesLiveConnectFilter(B,A)` đạt `100%`.

### Nhóm B — Hàm điểm tương thích (`QaGroupBScoringFunctionTest`) — **4/4 PASS (0.044s)**
- Khớp tay `P(A→B) = 0.64`, `P(B→A) = 0.50` qua trung bình điều hòa `S = 2*0.64*0.50/(0.64+0.50) ≈ 0.5614`; kiểm chứng từng đặc trưng (IDF ưu tiên sở thích hiếm, decay hoạt động `24h`, missing questionnaire & cold-start tái chuẩn hóa tổng trọng số còn lại về `1.0`, phạt mạnh cặp lệch một phía `P(A→B)=0.90, P(B→A)=0.10 ⇒ S=0.18`).
- Fuzzing `1.000` cặp: `S ∈ [0,1]`, đối xứng tuyệt đối `|S(A,B)-S(B,A)| < 1e-12`, chia mẫu `0` an toàn, đơn điệu tăng khi thêm sở thích chung, và thay đổi cấu hình động `MatchingProperties` phản ánh đúng điểm đầu ra.

### Nhóm C — Gợi ý 5 người mỗi ngày (`QaGroupCDailyRecommendationsIntegrationTest`) — **3 kiểm thử: 2 PASS, 1 FAIL (P2) (13.48s)**
- **PASS:** Số lượng `≤ 5`, không trùng, đóng băng danh sách khi tải lại cùng ngày (`COUNT_AFTER_1 = 129 == COUNT_AFTER_2 = 129`, [group_c_integration_summary.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_c_integration_summary.txt)), idempotent khi chạy job hai lần, tôn trọng `cap = 8` (`MAX_EXPOSURE = 8`, `GINI = 0.3128`, `COVERAGE = 1.0000`), độ đa dạng MMR cao hơn Top-5 thuần điểm, người mới trong `3 ngày` được ưu tiên nhẹ, khe khám phá hạng `6–20` có entropy lấy mẫu tăng đúng nhiệt độ ([group_c_softmax_entropy.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_c_softmax_entropy.txt): `T=0.05` entropy `0.7896` vs `T=0.50` entropy `0.9595`), và ghi đầy đủ `impressions` kèm lý do khớp đặc trưng thật.
- **FAIL [P2]:** `testMidnightCronBoundaryRespectedEvenWhenCustomCronConfigured` thất bại vì `DailyRecommendationService.computeNextBatchTimestamp` ([group_abcd_run2.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/group_abcd_run2.log)) hard-code giờ lô tiếp theo `00:05:00` (`expected: 2026-11-27T03:30 but was: 2026-11-27T00:05`) thay vì đọc `app.matching.daily.cron`.

### Nhóm D — Chế độ Kết Nối Trực Tiếp & Máy trạng thái (`QaGroupDLiveConnectStateMachineTest`) — **7 kiểm thử: 5 PASS, 2 FAIL (P1) (1.223s)**
- **PASS:** Đề xuất hai pha (`PROPOSED` → chỉ khi cả 2 chấp nhận mới sang `CONNECTED`), hết hạn `10 giây` hủy đúng hạn, khi 1 bên từ chối thì bên còn lại về `QUEUED` và **giữ nguyên thời gian chờ tích lũy**, ngưỡng `theta(t)` nới mượt `0.65 → 0.40` nhưng **không bao giờ nới lọc cứng** kể cả khi chờ tới ngưỡng tối đa, chống bỏ đói `beta = 0.30` ưu tiên người chờ lâu, nghỉ `24 giờ` trừ khi đã thích nhau, timeout `120s`, `CONTINUE_FRIEND` tạo match thật, kết thúc `< 30s` ghi `EARLY_END` & báo cáo tiêu cực, idempotency trùng thao tác (accept/join/cancel x2) an toàn.
- **FAIL [P1]:** Hai ca kiểm thử chuyển trạng thái bất hợp lệ thất bại ([group_abcd_run2.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/group_abcd_run2.log)):
  1. `testInvalidStateTransitionEndDuringProposedShouldBeRejected`: `handleEndSessionInternal` không kiểm tra trạng thái `CONNECTED`, cho phép gọi `CONTINUE_FRIEND`/`END` ngay khi phiên còn ở `PROPOSED`.
  2. `testInvalidStateTransitionDeclineDuringConnectedShouldBeRejected`: `handleDeclineProposalInternal` không kiểm tra trạng thái `PROPOSED`, cho phép API `/decline` hủy ngang một phiên đang `CONNECTED`.

### Nhóm E — Đồng thời & tính nhất quán (`QaGroupEConcurrencyChaosTest`) — **2/2 PASS (18.49s)**
- Kiểm thử hỗn loạn đa luồng với `50` (`450` vòng), `200` (`400` vòng), `1.000` client (`350` vòng) = **1.200 vòng / 3.714 đề xuất** kết hợp vào hàng đợi, accept, decline, cancel, heartbeat hết hạn ngẫu nhiên ([group_e_concurrency_chaos.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_e_concurrency_chaos.csv)):
  - `scale=50`: `450` vòng, `1.275` đề xuất → `doubleMatch=0, orphan=0, hardFilter=0, duplicateMatch=0`
  - `scale=200`: `400` vòng, `1.217` đề xuất → `0, 0, 0, 0`
  - `scale=1000`: `350` vòng, `1.222` đề xuất → `0, 0, 0, 0`
- Tấn công đồng thời `16 luồng` chèn trực tiếp vào MySQL kiểm tra ràng buộc `uk_cs_active_user1` / `uk_cs_active_user2`: chỉ đúng **1/16** luồng tạo được phiên hoạt động, `15/16` bị CSDL chặn đúng nguyên lý bất biến.

### Nhóm F — Lỗi mạng & phục hồi (`QaGroupFNetworkFaultAndRecoveryTest`) — **2/2 PASS (30.62s)**
- Đo qua `UdpImpairmentProxy` trên `DatagramSocket` thật ở 4 hồ sơ mạng, mỗi hồ sơ `25` lượt ([group_f_network_latency.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_f_network_latency.csv)):
  - `LAN` (đối chứng): `p50 = 12.89 ms`, `p95 = 19.37 ms`, `max = 19.78 ms`
  - `WAN_DOMESTIC` (`trễ 30ms, mất 0.5%`): `p50 = 42.11 ms`, `p95 = 47.28 ms`, `max = 47.45 ms`
  - `WAN_FAR` (`trễ 200ms, mất 2%`): `p50 = 212.82 ms`, `p95 = 225.44 ms`, `max = 663.52 ms`
  - `WEAK_MOBILE_BURST` (`trễ 300ms, mất 5–10% theo cụm`): `p50 = 322.80 ms`, `p95 = 749.58 ms`, `max = 795.42 ms`
- Kiểm chứng mất gói trong ngưỡng chịu lỗi không báo offline nhầm; rớt mạng blackout `> timeout` dọn sạch `QUEUED` / trả bên còn lại từ `PROPOSED` về `QUEUED` / kết thúc `CONNECTED` có lý do; khởi động lại `LiveConnectEngine` giữa phiên dọn/phục hồi phiên mồ côi nhất quán; WS STOMP + gói tin trùng/đảo thứ tự không làm hỏng trạng thái.

### Nhóm G — Hiệu năng, quy mô & rò rỉ bộ nhớ (`QaGroupGPerformanceScaleAndSoakTest`) — **3 kiểm thử: 2 PASS, 1 FAIL (P2) (220.3s)**
- **Tải & quy mô** ([group_g_scaling_benchmarks.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_scaling_benchmarks.csv)):
  - Chu kỳ tick Live Connect: `Q=10 → p95 = 10.24 ms`; `Q=100 → p95 = 109.19 ms`; `Q=1000 → p50 = 179.89 ms, p95 = 190.33 ms`.
  - Lô gợi ý ngày: `N=50 → 66.73 ms`; `N=500 → 2,376.39 ms`; `N=5000 (theo cụm tuổi) → 2,612.12 ms`.
- **Độ trễ API ở 30 người dùng đồng thời (`300` req/endpoint)** ([group_g_api_p95_30users.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_api_p95_30users.csv)):
  - `GET /api/recommendations/today`: `p50 = 59.33 ms`, **`p95 = 94.18 ms`** (`max = 131.02 ms`) — chú ý ở lần chạy trước đó trước khi JIT/pool ấm lên, endpoint này đạt `p95 = 117.816 ms > 100 ms` SLA!
  - `GET /api/matching/metrics`: `p50 = 25.98 ms, p95 = 47.64 ms`
  - `GET /api/profiles/me/extended`: `p50 = 21.87 ms, p95 = 34.58 ms`
  - `GET /api/matches`: `p50 = 5.70 ms, p95 = 11.02 ms`
  - `GET /api/connect/status`: `p50 = 2.55 ms, p95 = 6.26 ms`
- **Kiểm tra SQL N+1 & Index** ([group_g_sql_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_sql_audit.txt)):
  - `GET /api/recommendations/today` thực thi tới **`12` câu SQL** trên mỗi lần tải lại dù danh sách đã đóng băng (do luôn gọi `snapshotLoader.loadPopulationBundle()` để giải thích lý do / dự phòng sinh mới); `GET /api/profiles/me/extended` thực thi **`14` câu SQL**; `EXPLAIN` xác nhận `daily_picks` dùng key `uk_dp_user_date_rank` (`rows=5`) và `connect_sessions` dùng `idx_cs_status` (`rows=1`).
- **FAIL [P2] Soak & bộ nhớ** ([group_g_soak_memory.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_soak_memory.txt)): Heap JVM tăng nhẹ `45 MB → 46 MB` sau 2.500 ops, nhưng phát hiện **`DailyRecommendationService.processedIdempotencyKeys` là `ConcurrentHashMap` không giới hạn kích thước** (`DAILY_IDEMPOTENCY_CACHE_SIZE = 2500`, `BOUNDED = false`), gây rò rỉ bộ nhớ tuyến tính khi chạy dài ngày.

### Nhóm H — Bảo mật, an toàn & riêng tư (`QaGroupHSecuritySafetyPrivacyTest`) — **4 kiểm thử: 2 PASS, 2 FAIL (P1) (8.605s)**
- **PASS:** IDOR / phân quyền Live Connect từ chối người thứ 3 can thiệp `accept/decline/end` phiên của người khác, token giả mạo/hết hạn nhận HTTP `401`, log không in mật khẩu/JWT, thuộc tính nhạy cảm không đi vào vector đặc trưng, và rate-limit Live Connect kích hoạt đúng (`CONNECT_RATE_LIMIT_TRIGGERED = true` ở 20 thao tác/phút).
- **FAIL [P1 — Lộ người đã chặn 2 chiều]** ([group_h_block_safety_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_block_safety_audit.txt)): Sau khi A chặn B và B chặn C, hệ thống vẫn trả về đối tượng bị chặn:
  - `LEAKED_IN_FROZEN_DAILY = [178, 179]` (`DailyRecommendationService.getTodayRecommendations` trả về các `daily_picks` đã đóng băng trước khi chặn!)
  - `LEAKED_IN_DISCOVERY = [179]` (`MatchingAppService.getSuggestions` không lọc `user_blocks`)
  - `LEAKED_IN_MATCHES = [178]` (`MatchingAppService.getMyMatches` không lọc `user_blocks`)
- **FAIL [P1 — Endpoint không xác thực + Thiếu rate limit Swipe]** ([group_h_ratelimit_auth_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_ratelimit_auth_audit.txt)):
  - `POST /api/peers/interaction` đang mở `.permitAll()` trong [SecurityConfig.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/security/SecurityConfig.java#L41) → `PEERS_INTERACTION_NO_AUTH_HTTP = 200`, cho phép kẻ tấn công ẩn danh giả mạo thao tác làm tụt `response_rate` của nạn nhân ([PeerRegistryController.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/PeerRegistryController.java#L93-L103)).
  - `SWIPE_BURST_30_ACCEPTED = 30`: `/api/swipes` không có rate limit chặn quét like hàng loạt kiểu bot.

### Nhóm I — Giao diện, E2E hai trình duyệt & khả năng truy cập — **E2E Functional PASS (`17.2s`); Lighthouse A11y PASS (`93/100`); WCAG Gate FAIL (P2)**
- **Kiểm thử E2E hai trình duyệt cô lập (`Test 1` trong [matching-e2e-a11y.spec.ts](file:///d:/N3%20HK1/Matching.com/qa-evaluation/e2e-ui/tests/matching-e2e-a11y.spec.ts), [e2e_playwright.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/e2e_playwright.log)):** **PASS trong `17.2s`** đi qua trọn vòng: điều hướng Tab bàn phím `/login`, trạng thái rỗng `.empty-state-card` (tài khoản tuổi 48 lệch `DataSeeder`), đăng ký cặp `qa_e2e_a` & `qa_e2e_b`, cập nhật `/profile`, `/today` (đúng `≤ 5` thẻ, `.explainable-reasons-box`, đồng hồ đếm ngược), trạng thái mất mạng khi chặn API `/today`, **Live Connect 2 trình duyệt thật** (hiển thị `2 người online` qua UDP Peer Agent QA, hủy tìm kiếm hoạt động, đề xuất `PROPOSED` + đếm ngược `10s`, chấp nhận 2 chiều → `CONNECTED` → `Tiếp Tục Kết Bạn`), gửi/nhận tin nhắn P2P TCP thật từ A → B qua `/messages`, và bấm Thích trên `/today`.
- **Lighthouse Accessibility** ([group_i_lighthouse.json](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_i_lighthouse.json)): **`93 / 100`** trên cả `/login`, `/today`, `/connect`, `/profile` (chỉ bị trừ điểm ở `meta-viewport` `maximum-scale=1.0, user-scalable=no` tại [index.html](file:///d:/N3%20HK1/Matching.com/matching-frontend/index.html#L5)).
- **Axe-core + Touch Targets + Keyboard Modal (`Test 2` & [group_i_axe_and_touch_audit.json](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_i_axe_and_touch_audit.json)):** **FAIL WCAG nghiêm ngặt** với các lỗi UI thật sau:
  - **`color-contrast` (Serious):** vi phạm tương phản trên `/connect` (`.daily-stat-box:nth-child(1) > .daily-stat-value`), `/messages` (`.match-item-preview`), và trạng thái chip sở thích được chọn ở `/profile` (`.selected.selectable-interest-chip`).
  - **Hỗ trợ bàn phím Modal:** `modalClosedByEscape = false` — hộp thoại chi tiết hồ sơ `[role="dialog"]` ở `/today` không đóng khi nhấn phím `Escape`.
  - **Vùng chạm `< 44px`:** `/login` (`5/5` nút/tab cao `32–43px`), `/profile` (`19/49` phần tử `31–38px`), `/today` (`6/12` phần tử `31–36px`), `/connect` (`6/8` phần tử `31–36px`), `/messages` (`8/8` phần tử `31–42px`).
  - **Lỗi cấu trúc Moderate khác:** `/login` thiếu landmark `<main>` (`landmark-one-main`, `region`); `/profile` & `/messages` thiếu thẻ `<h1>` (`page-has-heading-one`); CSS `@media (prefers-reduced-motion: reduce)` **đã có đủ (`true`)**.
- **Giới hạn phạm vi LAN thực địa:** Thử nghiệm đa thiết bị vật lý thứ 2–3 qua Wi-Fi/Hotspot ngoài máy chủ hiện tại **chưa kiểm chứng** trong phiên này (chỉ mới chạy P2P thật giữa 2 Peer Agents `19001`/`19002` và 2 trình duyệt cô lập trên cùng máy Windows).

### Nhóm J — Toàn vẹn dữ liệu, Migration & Metrics (`QaGroupJDataIntegrityAndMigrationTest`) — **2 kiểm thử: 1 PASS, 1 FAIL (P2) (4.205s)**
- **PASS** đối chiếu chéo số liệu đo của `MatchingMetricsService` với dữ liệu gốc trong DB ([group_j_metrics_parity.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_j_metrics_parity.txt)): `DAILY_HIT_AT_5 = 1.0000 (GAUGE = 1.0000)`, `ONE_WAY_LIKE = 0.5000`, `COMPLETED_CONNECT = 1`, `GE_N_CONV = 1`, `DOUBLE_MATCH_VIOLATIONS = 0`.
- **PASS** Flyway `V1` + `V2` trên schema trống (`EMPTY_MIGRATION_OK = true`) và schema legacy (`LEGACY_UPGRADE_OK = true`).
- **FAIL [P2]** ([group_j_migration_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_j_migration_audit.txt)): Thư mục `db/migration` chưa có script rollback (`UNDO_SCRIPTS_COUNT = 0`), và kiểm tra chặt `hibernate.hbm2ddl.auto=validate` phát hiện lệch kiểu cột `preferences.preferred_gender` giữa SQL `ENUM('male','female','other','all')` và Hibernate `VARCHAR` (`wrong column type encountered in column [preferred_gender] in table [preferences]`).

---

## 4. Báo Cáo Đánh Giá Chất Lượng Thuật Toán (Bước 3)

### 4.1. So sánh ghép cặp 30 hạt giống (`N=100`, Bootstrap `95% CI` 2.000 mẫu & Wilcoxon Signed-Rank)
Nguồn: [eval_30seeds_paired_stats.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_30seeds_paired_stats.csv) (hạt giống `1001..1030`, huấn luyện `LogisticScorer` trên quần thể độc lập khác user để tránh rò rỉ dữ liệu).

| So sánh (A vs B) | Chỉ số | Mean A ± SD | Mean B ± SD | Hiệu (A − B) | Bootstrap 95% CI | Wilcoxon p | Ý nghĩa |
|---|---|---:|---:|---:|---|---:|---|
| **Proposed(d) vs Random(a)** | `hit@5` | `1.0000 ± 0.0000` | `0.9900 ± 0.0123` | `+0.0100` | `[+0.0057, +0.0143]` | `0.000438` | Có |
| **Proposed(d) vs Random(a)** | `ndcg@5` | `0.9418 ± 0.0109` | `0.5141 ± 0.0250` | `+0.4278` | `[+0.4186, +0.4373]` | `0.000002` | Có |
| **Proposed(d) vs Random(a)** | `realizedMatchRate` | `0.9105 ± 0.0144` | `0.4202 ± 0.0257` | `+0.4903` | `[+0.4803, +0.5005]` | `0.000002` | Có |
| **Proposed(d) vs Random(a)** | `gini` | `0.2407 ± 0.0136` | `0.2370 ± 0.0129` | `+0.0037` | `[-0.0032, +0.0111]` | `0.703564` | Không |
| **Proposed(d) vs Random(a)** | `diversity` | `0.2507 ± 0.0090` | `0.6869 ± 0.0088` | `-0.4361` | `[-0.4401, -0.4325]` | `0.000002` | Có |
| **Proposed(d) vs MostPopular(b)** | `ndcg@5` | `0.9418 ± 0.0109` | `0.7413 ± 0.0145` | `+0.2005` | `[+0.1946, +0.2065]` | `0.000002` | Có |
| **Proposed(d) vs MostPopular(b)** | `realizedMatchRate` | `0.9105 ± 0.0144` | `0.1052 ± 0.0091` | `+0.8053` | `[+0.8003, +0.8101]` | `0.000002` | Có |
| **Proposed(d) vs MostPopular(b)** | `gini` / `coverage` | `0.2407` / `0.9907` | `0.9000` / `0.1000` | `-0.6593` / `+0.8907` | `p < 0.00001` | `0.000002` | Có |
| **Proposed(d) vs PriorOnly(c)** | `ndcg@5` | `0.9418 ± 0.0109` | `0.9518 ± 0.0101` | `-0.0100` | `[-0.0119, -0.0082]` | `0.000002` | Có |
| **Proposed(d) vs PriorOnly(c)** | `realizedMatchRate` | `0.9105 ± 0.0144` | `0.8774 ± 0.0159` | `+0.0331` | `[+0.0289, +0.0376]` | `0.000002` | Có |
| **Proposed(d) vs PriorOnly(c)** | `gini` / `diversity` | `0.2407` / `0.2507` | `0.3199` / `0.1965` | `-0.0791` / `+0.0542` | `p < 0.00001` | `0.000002` | Có |
| **Logistic(e) vs Proposed(d)** | `ndcg@5` / `realizedMatchRate` | `0.9486` / `0.9148` | `0.9418` / `0.9105` | `+0.0068` / `+0.0043` | `[+0.0043,+0.0093]` / `[+0.0005,+0.0077]` | `0.000058` / `0.029770` | Có |
| **Logistic vs Prior (ROC-AUC)** | `rocAuc` | `0.8407 ± 0.0140` | `0.8119 ± 0.0133` | `+0.0288` | `[+0.0270, +0.0304]` | `0.000002` | Có |

> [!NOTE]
> **Đánh giá trung thực sự đánh đổi:** Cơ chế công bằng `cap=8 + MMR + Softmax` chấp nhận giảm rất nhẹ `ndcg@5` (`-0.0100` so với `PriorOnly`) nhưng **tăng `realizedMatchRate` thêm `+0.0331`** (do phân bổ đều cơ hội thay vì dồn hết về nhóm nổi tiếng quá tải), đồng thời **giảm `Gini` `-0.0791`** và **tăng độ đa dạng `+0.0542`**. Tương tự, `Logistic(e)` cải thiện nhẹ `ROC-AUC` (`+0.0288`), `ndcg@5`, `realizedMatchRate` nhưng làm `Gini` nhích lên `0.2893` vs `0.2407` vì tự tin phân cực điểm rõ hơn quanh các yếu tố nổi bật.

### 4.2. Đa quy mô (`N=5..1000`), Lệch giới tính (`50/70/85%`), Cold-Start, Bot & Ghost
Nguồn: [eval_multiscale_skew_scenarios.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_multiscale_skew_scenarios.csv) (10 hạt giống/kịch bản).

| Kịch bản | Thuật toán | `hit@5` | `ndcg@5` | `realizedMatchRate` | `gini` | `coverage` | `zeroExposureRate` | `maxExposure` |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **SCALE_5** (`N=5`) | `d_Proposed` vs `c_PriorOnly` | `0.8400` / `0.8400` | `0.4728` / `0.4759` | `0.3167` / `0.3167` | `0.1000` / `0.1000` | `1.0000` | `0.0000` | `3` / `3` |
| **SCALE_10** (`N=10`) | `d_Proposed` vs `c_PriorOnly` | `1.0000` / `1.0000` | `0.5075` / `0.5149` | `0.3400` / `0.3400` | `0.0000` / `0.0000` | `1.0000` | `0.0000` | `5` / `5` |
| **SCALE_1000** (`N=1000`) | `b_MostPopular` | `1.0000` | `0.7700` | `0.0099` | `0.9900` | `0.0100` | `0.9900` | **`500`** |
| **SCALE_1000** (`N=1000`) | `c_PriorScoreOnly` | `1.0000` | `0.9732` | `0.7792` | `0.5164` | `0.8005` | `0.1995` | `28` |
| **SCALE_1000** (`N=1000`) | `d_ProposedFairMmrSoftmax` | `1.0000` | `0.9687` | **`0.9542`** | **`0.3150`** | **`0.9290`** | **`0.0710`** | **`8`** |
| **SKEW_70** (`70%` 1 giới) | `c_PriorScoreOnly` vs `d_Proposed` | `1.0000` / `0.9980` | `0.9465` / `0.9333` | `0.6888` / **`0.8987`** | `0.5341` / **`0.4177`** | `0.9160` / `0.9120` | `0.0840` / `0.0880` | `21` / **`8`** |
| **SKEW_85** (`85%` 1 giới) | `c_PriorScoreOnly` vs `d_Proposed` | `1.0000` / `0.9720` | `0.8864` / **`0.9386`** | `0.3574` / **`0.9262`** | `0.7805` / **`0.6212`** | `0.7020` / `0.6990` | `0.2980` / `0.3010` | `60` / **`8`** |
| **COLD_START** (`N=100`) | `c_PriorScoreOnly` vs `d_Proposed` | `1.0000` / `1.0000` | `0.8553` / `0.8311` | `0.7354` / **`0.7584`** | `0.3518` / **`0.2348`** | `0.9760` / `0.9940` | `0.0240` / `0.0060` | `15` / **`8`** |
| **BOT_SPAM** (`N=100`) | `c_PriorScoreOnly` vs `d_Proposed` | `1.0000` / `1.0000` | `0.9536` / `0.9445` | `0.8916` / **`0.9152`** | `0.3075` / **`0.2379`** | `0.9850` / `0.9930` | `0.0150` / `0.0070` | `13` / **`8`** |
| **GHOST_PROFILES** (`N=100`) | `c_PriorScoreOnly` vs `d_Proposed` | `1.0000` / `1.0000` | `0.8880` / `0.8757` | `0.7750` / **`0.8026`** | `0.3342` / **`0.2551`** | `0.9740` / `0.9860` | `0.0260` / `0.0140` | `13` / **`8`** |

### 4.3. Mô phỏng Live Connect 30 hạt giống (`Adaptive_Theta_Starvation` vs `Static_NoRelax_NoBeta`)
Nguồn: [eval_30seeds_live_connect_stats.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_30seeds_live_connect_stats.csv) & [eval_30seeds_live_connect.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_30seeds_live_connect.csv) (`N=60` người dùng online trong hàng đợi, `120s`, chu kỳ tick `2s`).

| Chỉ số | Ngưỡng động + Starvation (`theta 0.65→0.40, beta=0.30`) | Ngưỡng tĩnh (`theta=0.65, beta=0`) | Chênh lệch (A − B) | Bootstrap 95% CI | Wilcoxon p |
|---|---:|---:|---:|---|---:|
| **`waitP95_s`** | **`42.67 ± 36.89 s`** | `120.00 ± 0.00 s` | **`-77.33 s`** | `[-89.47, -63.23]` | `0.000012` |
| **`timeoutFailRate`** | **`2.67% ± 2.38%`** | `10.78% ± 3.47%` | **`-8.11%`** | `[-9.56%, -6.78%]` | `0.000002` |
| **`substantiveConvRate`** | `87.21% ± 5.60%` | **`89.26% ± 5.31%`** | `-2.05%` | `[-3.08%, -1.12%]` | `0.001227` |

> [!TIP]
> Trong quá trình kiểm tra chéo bộ mô phỏng, ban đầu phát hiện lỗi cài đặt mô phỏng (`forceAllOnline=false` khiến 90% user mô phỏng bị coi là offline → `timeoutFailRate=0.90`). Sau khi sửa đúng bối cảnh hàng đợi trực tuyến (`online=true`) và giữ luật nghỉ 24h cho cặp bị từ chối, kết quả chứng minh ngưỡng động + `beta` **giảm mạnh thời gian chờ p95 (-77.33s) và giảm ~4x tỉ lệ hết hạn chờ (10.78% → 2.67%)**, chỉ đánh đổi `-2.05%` tỉ lệ hội thoại sâu.

### 4.4. Phân tích độ nhạy (Sensitivity) & Loại bỏ đặc trưng (Ablation)
- **Sensitivity** ([eval_sensitivity.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_sensitivity.csv)):
  - `mmrLambda`: tăng từ `0.30 → 1.00` làm `gini` giảm `0.2411 → 0.2182` và `diversity` giảm `0.2546 → 0.2393` (mức mặc định `0.70` cân bằng `ndcg@5 = 0.9485`, `gini = 0.2344`).
  - `softmaxTemp`: tăng `0.05 → 0.80` tăng đa dạng `0.2151 → 0.2936` và giảm `gini` `0.2558 → 0.2204`, đồng thời giảm `ndcg@5` `0.9503 → 0.9411` (mặc định `0.15`: `ndcg@5=0.9417`, `diversity=0.2431`).
  - `dailyExposureCap`: siết `cap=4` đưa `gini = 0.0000` nhưng `ndcg@5` tụt về `0.9225`; bỏ trần (`cap=100`) đẩy `gini` lên `0.2626`; mặc định `cap=8` đạt `ndcg@5 = 0.9416`, `gini = 0.2291`.
- **Feature Ablation** ([eval_feature_ablation.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_feature_ablation.csv)): Mô hình đủ 7 đặc trưng (`NONE_FULL_MODEL`: `ndcg@5 = 0.9472`, `realizedMatch = 0.9160`). Bỏ **`relationshipGoal`** làm `ndcg@5` tụt mạnh nhất (`0.9347`), tiếp theo là **`interests`** (`0.9368`, `realizedMatch` tụt sâu nhất về `0.8977`), **`learnedAffinity`** (`0.9424`), và **`questionnaire`** (`0.9427`).

### 4.5. Kiểm chứng ngoại tuyến không rò rỉ dữ liệu trên Columbia Speed Dating (`OpenML 40536`)
Nguồn: [eval_speed_dating_offline.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/eval_speed_dating_offline.csv) (tách cứng theo thời gian thực nghiệm: **Train `Waves 1..14` = `5.590` dòng**, **Test holdout `Waves 15..21` = `2.590` dòng / `173` người dùng có `≥ 5` đối tác**; chỉ sử dụng đặc trưng **trước buổi hẹn** `pre-date`).

| Thuật toán | ROC-AUC | Hit@5 | nDCG@5 | Ghi chú |
|---|---:|---:|---:|---|
| `Random` | `0.4785` | `0.4971` | `0.2061` | Đường cơ sở ngẫu nhiên |
| `PriorWeightsScorer` | `0.5488` | `0.6069` | `0.2778` | Trọng số tiên nghiệm (không huấn luyện trên SpeedDating) |
| `LogisticScorer (WaveSplit)` | **`0.6092`** | **`0.6185`** | **`0.3027`** | Huấn luyện `Waves 1..14`, kiểm tra `Waves 15..21` (`activated=true`) |

- **Giới hạn bắt buộc phải công bố trung thực:**
  1. Dữ liệu tổng hợp 30 hạt giống dùng hàm xác suất sinh từ 7 đặc trưng + vector tiềm ẩn 6 chiều có phân cụm rõ, nên mức `hit@5 ≈ 1.0000` ở quần thể `N=100` phản ánh bối cảnh lý tưởng khi có đủ ứng viên hợp nhãn; thực tế thưa/nhỏ (`SCALE_5`) giảm về `0.8400` và lệch giới `85:15` làm điểm thuần túy rớt mạnh (`0.3574`).
  2. `SpeedDating.arff` là sự kiện gặp mặt trực tiếp sinh viên cao học (chủ yếu đo ấn tượng tiền hẹn hò và sở thích chung), chỉ ánh xạ gần đúng `5/7` đặc trưng thật của hệ thống (`learnedAffinity = 0.0`, `activity = 1.0` hằng số). Tuy vậy `LogisticScorer` vẫn chứng minh mức tăng ngoài mẫu `+0.0604 ROC-AUC` so với trọng số tĩnh không rò rỉ dữ liệu tương lai.

### 4.6. Chẩn đoán kỹ thuật trường hợp "Trần Đức Dũng" và "Hoài Pc" hồ sơ giống nhau 100% nhưng không gặp được nhau ở Kết Nối Trực Tiếp
Dựa trên kết quả kiểm chứng thực tế từ Nhóm A, D, H và cấu trúc bộ máy ghép cặp:
1. **Lọc giới tính hai chiều (Nguyên nhân phổ biến nhất khi sao chép hồ sơ 100%):** Hàm `HardFilterService.passesLiveConnectFilter` yêu cầu `A.preferredGender` khớp `B.gender` **VÀ** `B.preferredGender` khớp `A.gender`. Nếu hai tài khoản sao chép 100% thiết lập (ví dụ đều để `gender = MALE` và `preferredGender = FEMALE`), hệ thống **tuyệt đối loại bỏ nhau ở tầng lọc cứng** — bất kể sở thích/bio giống nhau `100%` hay chờ hàng đợi lâu đến mức `thetaMin = 0.40`.
2. **Điều kiện `online = true` qua UDP Heartbeat (`8889`, timeout `15s`):** Nếu cả hai tab trình duyệt mở trên cùng máy hoặc Peer Agent không giữ heartbeat riêng biệt cho từng `userId` (`PeerRegistryService`), ít nhất 1 trong 2 người bị coi là offline và bị loại ngay ở bộ lọc Live Connect.
3. **Ngăn chặn ghép lại cặp đã match / đã bỏ qua / đang trong 24h nghỉ:** Nếu 2 tài khoản từng tương tác trong CSDL (`matches` trong `matching_p2p_db` hiện có 2 cặp) hoặc từng có phiên kết nối không thành trong `24 giờ`, bộ lọc cứng sẽ khóa ghép lại ở Live Connect.
4. **Ngưỡng khởi điểm `theta0 = 0.65` với tài khoản thiếu dữ liệu hoặc tương tác thấp:** Dù 2 hồ sơ giống hệt nhau về sở thích/bio, nếu thiếu câu trả lời bảng hỏi, `response_rate` thấp, hoặc chưa có `learnedAffinity`, điểm khởi điểm có thể dưới `0.65` và cần chờ ~20–50 giây để `theta(t)` hạ dần.

---

## 5. Danh Mục Lỗi Phát Hiện (Defect Register — P0 / P1 / P2)

> [!NOTE]
> **Tổng quan lỗi:** **0 lỗi P0** (không có double-match, phiên mồ côi, hay lọt lọc cứng trong 1.200 vòng hỗn loạn), **4 lỗi P1** (`DEF-01..04`, chức năng/bảo mật/an toàn cốt lõi), và **5 nhóm lỗi/thiếu sót P2** (`DEF-05..09`, hiệu năng, rò rỉ bộ nhớ, cấu hình, migration, WCAG UI/UX).

| ID | Mức | Nhóm | Vị trí & bằng chứng | Mô tả lỗi & bước tái hiện | Đề xuất hướng sửa (cho Dev) |
|---|---|---|---|---|---|
| **DEF-01** | **P1** | H (An toàn) | `DailyRecommendationService` ([getTodayRecommendations](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/DailyRecommendationService.java)) & `MatchingAppService` ([getSuggestions](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/service/MatchingAppService.java), [getMyMatches](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/service/MatchingAppService.java)) • Log: [group_h_block_safety_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_block_safety_audit.txt) | **Lọt người bị chặn 2 chiều ở 3 màn hình:** Sau khi chặn B hoặc bị C chặn, gọi lại API vẫn trả `LEAKED_IN_FROZEN_DAILY=[178, 179]`, `LEAKED_IN_DISCOVERY=[179]`, `LEAKED_IN_MATCHES=[178]`. *(Tái hiện: `QaGroupHSecuritySafetyPrivacyTest.testBlockedUsersNeverVisibleAcrossAllFeatures`)* | Lọc `userBlockRepository` 2 chiều ngay khi đọc `daily_picks` đã đóng băng, trong `getSuggestions` (Khám Phá), và trong `getMyMatches` (Matches/Chat). |
| **DEF-02** | **P1** | D (Trạng thái) | [LiveConnectEngine.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/connect/LiveConnectEngine.java) • Log: [group_abcd_run2.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/group_abcd_run2.log) | **Cho phép `CONTINUE_FRIEND`/`END` khi phiên đang `PROPOSED`:** `handleEndSessionInternal` không kiểm tra `"CONNECTED".equalsIgnoreCase(cs.getStatus())`. *(Tái hiện: `testInvalidStateTransitionEndDuringProposedShouldBeRejected`)* | Bắt buộc xác thực trạng thái `CONNECTED` (hoặc `PROPOSED` theo từng API hợp lệ) và ném `IllegalStateException` → HTTP `400`/`409`. |
| **DEF-03** | **P1** | D (Trạng thái) | [LiveConnectEngine.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/connect/LiveConnectEngine.java) • Log: [group_abcd_run2.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/group_abcd_run2.log) | **Cho phép `/decline` hủy phiên đã `CONNECTED`:** `handleDeclineProposalInternal` không chặn nếu phiên đã chuyển sang `CONNECTED`. *(Tái hiện: `testInvalidStateTransitionDeclineDuringConnectedShouldBeRejected`)* | Kiểm tra `if (!"PROPOSED".equalsIgnoreCase(cs.getStatus())) throw new IllegalStateException(...)` trước khi xử lý decline. |
| **DEF-04** | **P1** | H (Bảo mật) | [SecurityConfig.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/security/SecurityConfig.java#L41), [PeerRegistryController.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/PeerRegistryController.java#L93-L103) • Log: [group_h_ratelimit_auth_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_ratelimit_auth_audit.txt) | **Endpoint `POST /api/peers/interaction` không yêu cầu JWT (`.permitAll()`):** Người lạ không đăng nhập gửi `{userId, replied:false}` nhận HTTP `200`, có thể phá hỏng `response_rate` của người dùng bất kỳ. | Chuyển `/api/peers/interaction` sang `.authenticated()`, xác thực `Principal`, hoặc dùng chữ ký nội bộ giữa Peer Agents. |
| **DEF-05** | **P2** | G (Bộ nhớ) | `DailyRecommendationService.processedIdempotencyKeys` • Log: [group_g_soak_memory.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_soak_memory.txt) | **Cache idempotency tăng vô hạn (`BOUNDED=false`):** Sau 2.500 thao tác map giữ đủ `2.500` mục không dọn, có nguy cơ OOM khi soak dài ngày. | Đổi sang cấu trúc LRU/Caffeine có giới hạn dung lượng & TTL (giống giới hạn `1000` ở `LiveConnectEngine`). |
| **DEF-06** | **P2** | G (Hiệu năng) | `DailyRecommendationService.getTodayRecommendations`, `MatchingAppService` • Log: [group_g_api_p95_30users.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_api_p95_30users.csv), [group_g_sql_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_sql_audit.txt) | **Mỗi lần đọc `/api/recommendations/today` phát sinh `12` SQL & tải cả quần thể:** Đẩy `p95` lúc nguội lên `117.816 ms` (vượt SLA `100 ms`; khi ấm là `94.18 ms`). `/api/profiles/me/extended` tốn `14` SQL. | Trả thẳng `daily_picks` + snapshot rút gọn của đúng 5 ứng viên (không gọi `loadPopulationBundle()` khi đã có picks đóng băng). |
| **DEF-07** | **P2** | C & H (Cấu hình/Spam) | `DailyRecommendationService.computeNextBatchTimestamp` ([group_abcd_run2.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/group_abcd_run2.log)), `DiscoverySwipeController` ([group_h_ratelimit_auth_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_ratelimit_auth_audit.txt)) | 1) Đồng hồ đếm ngược hard-code `00:05:00` bỏ qua `app.matching.daily.cron`. 2) `/api/swipes` chấp nhận đủ `30/30` swipe burst liên tiếp không giới hạn tốc độ. | Dùng `CronExpression.parse(cron)` tính thời gian chạy tiếp theo; bổ sung sliding-window rate limit cho `/api/swipes`. |
| **DEF-08** | **P2** | J (Migration) | `db/migration`, `Preference.java` vs [V2__matching_module_schema.sql](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/db/migration/V2__matching_module_schema.sql) • Log: [group_j_migration_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_j_migration_audit.txt) | Thiếu script rollback (`UNDO_SCRIPTS_COUNT = 0`) và Hibernate strict `validate` báo lệch `preferences.preferred_gender` (`VARCHAR` vs MySQL `ENUM('male','female','other','all')`). | Thêm `@JdbcTypeCode` / `columnDefinition` khớp MySQL `ENUM` và bổ sung quy ước script `U*.sql` hoặc sao lưu snapshot trước migrate. |
| **DEF-09** | **P2** | I (WCAG/UI) | [index.html](file:///d:/N3%20HK1/Matching.com/matching-frontend/index.html#L5), [App.css](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/App.css), [TodayPicksPage.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/recommendations/TodayPicksPage.tsx) • Log: [group_i_axe_and_touch_audit.json](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_i_axe_and_touch_audit.json) | 1) Serious `color-contrast` trên `/connect` (`.daily-stat-value`) và `/messages` (`.match-item-preview`). 2) `maximum-scale=1.0, user-scalable=no` chặn phóng to. 3) Modal `/today` không đóng bằng phím `Escape`. 4) Các tab điều hướng (`36px`), nút `Đăng xuất` (`31px`), chip sở thích (`38px`) dưới chuẩn chạm `44px`; `/login` thiếu `<main>`, `/profile` & `/messages` thiếu `<h1>`. | Tăng độ tương phản màu chữ (`>= 4.5:1`), gỡ `user-scalable=no`/`maximum-scale=1.0`, bắt sự kiện `Escape` đóng modal, nâng `min-height: 44px` cho tab/nút chạm chính, và bổ sung `<main>`/`<h1>` ngữ nghĩa. |

---

## 6. Kết Luận & Đề Xuất Bước Tiếp Theo
- **Điểm mạnh đã kiểm chứng:** Lõi đồng thời P0 của `LiveConnectEngine` + ràng buộc `UNIQUE` MySQL cực kỳ vững chắc (`0` vi phạm qua `1.200` vòng hỗn loạn), độ trễ UDP/Live Connect qua mạng xấu giữ tốt dưới ngưỡng SLA, và bộ thuật toán gợi ý **Chấm điểm `S(A,B)` + Cap `8` + MMR + Softmax** chứng minh vượt trội có ý nghĩa thống kê so với Random & MostPopular trên cả mô phỏng 30 hạt giống (`realizedMatchRate = 0.9105`) lẫn tập thực nghiệm ngoài mẫu SpeedDating (`LogisticScorer ROC-AUC = 0.6092`).
- **Ưu tiên khắc phục cho bản phát hành kế tiếp:** Vá ngay **4 lỗi P1** (`DEF-01` rò rỉ chặn 2 chiều, `DEF-02`/`DEF-03` kiểm tra trạng thái hợp lệ trong `LiveConnectEngine`, `DEF-04` xác thực JWT cho `/api/peers/interaction`), sau đó dọn **`DEF-05`** (rò rỉ cache idempotency) và **`DEF-06`/`DEF-09`** (tối ưu 12 SQL khi đọc danh sách đã đóng băng + sửa 4 điểm WCAG).

---

## 7. Kết Quả Vá Lỗi P1/P2 & Kiểm Thử Hồi Quy (Phase 2 Regression)

Toàn bộ **4 lỗi P1 (`DEF-01..04`)** và **5 nhóm tối ưu P2 (`DEF-05..09`)** đã được triển khai và kiểm thử hồi quy lại trên môi trường QA tách biệt (`matching_p2p_qa_test`, `matching_p2p_qa_mig_empty`, `matching_p2p_qa_mig_legacy`).

### 7.1. Bảng Đối Chiếu Trước vs. Sau Cho `DEF-01..09`

| ID | Mức | Tệp đã chỉnh sửa / bổ sung | Kết quả TRƯỚC khi vá | Kết quả SAU khi vá (đo thực tế) | Trạng thái |
|---|---|---|---|---|---|
| **DEF-01** | **P1** | [UserBlockRepository.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/repository/UserBlockRepository.java), [MatchingAppService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/service/MatchingAppService.java), [DailyRecommendationService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/DailyRecommendationService.java) | `LEAKED_IN_FROZEN_DAILY=[178, 179]`, `LEAKED_IN_DISCOVERY=[179]`, `LEAKED_IN_MATCHES=[178]` | [group_h_block_safety_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_block_safety_audit.txt): `LEAKED_IN_FROZEN_DAILY=[]`, `LEAKED_IN_DISCOVERY=[]`, `LEAKED_IN_MATCHES=[]`; chặn luôn `swipe` / `recordAction` với đối tượng bị chặn | **PASS** |
| **DEF-02** | **P1** | [LiveConnectEngine.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/connect/LiveConnectEngine.java), [GlobalExceptionHandler.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/GlobalExceptionHandler.java) | `handleEndSessionInternal` chấp nhận `CONTINUE_FRIEND`/`END` khi còn `PROPOSED` | Bắt buộc trạng thái `CONNECTED`, ném `IllegalStateException` → HTTP `409 CONFLICT` (`INVALID_STATE`); `QaGroupDLiveConnectStateMachineTest` **`7/7 PASS`** (`0.297s`) | **PASS** |
| **DEF-03** | **P1** | [LiveConnectEngine.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/connect/LiveConnectEngine.java), [GlobalExceptionHandler.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/GlobalExceptionHandler.java) | `handleDeclineProposalInternal` cho hủy phiên đã `CONNECTED` | Bắt buộc `PROPOSED` + kiểm tra IDOR trên phiên vừa kết thúc; `QaGroupD` **`7/7 PASS`**, `QaGroupE` **`2/2 PASS`** (`1.200` vòng / `3.724` đề xuất, `0` lỗi P0) | **PASS** |
| **DEF-04** | **P1** | [SecurityConfig.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/security/SecurityConfig.java#L39), [PeerRegistryController.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/PeerRegistryController.java) | `POST /api/peers/interaction` `.permitAll()`, trả HTTP `200` khi thiếu JWT | [group_h_ratelimit_auth_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_h_ratelimit_auth_audit.txt): **`PEERS_INTERACTION_NO_AUTH_HTTP=401`**, buộc `authUserId == requestedUserId` | **PASS** |
| **DEF-05** | **P2** | [DailyRecommendationService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/DailyRecommendationService.java) | `DAILY_IDEMPOTENCY_CACHE_SIZE=2500`, `BOUNDED=false` | Đổi sang LRU `LinkedHashMap` trần `1000` ([group_g_soak_memory.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_soak_memory.txt)): **`DAILY_IDEMPOTENCY_CACHE_SIZE=1000`**, **`BOUNDED=true`**, `HEAP_START_MB=202 == HEAP_AFTER_2500_OPS_MB=202` | **PASS** |
| **DEF-06** | **P2** | [ProfileRepository.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/repository/ProfileRepository.java), [ProfileInterestRepository.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/repository/ProfileInterestRepository.java), [MatchingSnapshotLoader.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/MatchingSnapshotLoader.java), [DailyRecommendationService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/DailyRecommendationService.java), [ProfileExtendedService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/service/ProfileExtendedService.java), [MatchingAppService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/service/MatchingAppService.java), [LiveConnectEngine.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/connect/LiveConnectEngine.java), [application.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/application.yml), [application-test.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/test/resources/application-test.yml), [pom.xml](file:///d:/N3%20HK1/Matching.com/matching-server/pom.xml), [logback-test.xml](file:///d:/N3%20HK1/Matching.com/matching-server/src/test/resources/logback-test.xml) | `/today` `12` SQL (`p95=117.82ms` nguội / `94.18ms` ấm); `/profiles/me/extended` `14` SQL + khóa ghi `user_stats`; `/matches` N+1 (`8` SQL); biến môi trường `DEBUG=release` làm đầy ống stdout gây kẹt tail `p95` nhiều giây dưới tải 30 users | [group_g_sql_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_sql_audit.txt) & [group_g_api_p95_30users.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_api_p95_30users.csv): `/today` **`7` SQL (`p95=79.07ms`)**, `/profiles/me/extended` **`6` SQL (`p95=32.32ms`)**, `/matches` **`3` SQL (`p95=13.42ms`)**, `/connect/status` **`0` SQL (`p95=8.72ms`)**, `/matching/metrics` **`5` SQL (`p95=66.76ms`)** — **5/5 API đạt `< 100ms` SLA**; toàn bộ `QaGroupG` giảm từ `220.3s → 47.86s` | **PASS** |
| **DEF-07** | **P2** | [DailyRecommendationService.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/matching/service/DailyRecommendationService.java), [MatchingProperties.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/config/MatchingProperties.java), [application.yml](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/application.yml#L49), [DiscoverySwipeController.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/controller/DiscoverySwipeController.java) | `computeNextBatchTimestamp` hard-code `00:05:00`; `/api/swipes` burst `30/30` | Dùng `CronExpression.parse(cronExpr)` → `QaGroupC` **`3/3 PASS`** (`21.25s`); thêm sliding-window `20/phút` trên `/api/swipes` → **`SWIPE_BURST_30_ACCEPTED=20`** (`429 TOO_MANY_REQUESTS`) | **PASS** |
| **DEF-08** | **P2** | [Preference.java](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/java/com/matching/server/entity/Preference.java), [U1__undo_baseline_schema.sql](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/db/migration/U1__undo_baseline_schema.sql), [U2__undo_matching_module_schema.sql](file:///d:/N3%20HK1/Matching.com/matching-server/src/main/resources/db/migration/U2__undo_matching_module_schema.sql) | `UNDO_SCRIPTS_COUNT=0`; Hibernate strict `validate` báo lệch `preferences.preferred_gender` | [group_j_migration_audit.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_j_migration_audit.txt): **`UNDO_SCRIPTS_COUNT=2`**, **`STRICT_HIBERNATE_VALIDATE_RESULT=NONE`**, `EMPTY_MIGRATION_OK=true`, `LEGACY_UPGRADE_OK=true`; `QaGroupJ` **`2/2 PASS`** (`2.420s`) | **PASS** |
| **DEF-09** | **P2** | [index.html](file:///d:/N3%20HK1/Matching.com/matching-frontend/index.html), [App.css](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/App.css), [TodayPicksPage.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/recommendations/TodayPicksPage.tsx), [MatchModal.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/matches/MatchModal.tsx), [AuthPage.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/auth/AuthPage.tsx), [ProfilePage.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/profile/ProfilePage.tsx), [MessagesPage.tsx](file:///d:/N3%20HK1/Matching.com/matching-frontend/src/features/chat/MessagesPage.tsx) | Serious `color-contrast` (`/connect`, `/messages`, chip `/profile`), `user-scalable=no`, `modalClosedByEscape=false`, nút `<44px` trên `5/5` màn hình, thiếu `<main>`/`<h1>`, Lighthouse `93/100` | [group_i_axe_and_touch_audit.json](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_i_axe_and_touch_audit.json) & [group_i_lighthouse.json](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_i_lighthouse.json): **`0` vi phạm Axe** trên `5/5` routes, **`0` phần tử `<44px`**, **`modalClosedByEscape=true`**, Lighthouse Accessibility **`100/100`** (`failedAudits: []`) trên `/login`, `/today`, `/connect`, `/profile`; Playwright E2E + WCAG **`2/2 PASS` (`21.9s`)** | **PASS** |

### 7.2. Tổng Hợp Kiểm Thử Hồi Quy Sau Chỉnh Sửa Cuối
1. **Backend Maven (chạy đầy đủ 14 lớp kiểm thử sau chỉnh sửa cuối cùng — `04:33 min`):**
   - **Tổng kết:** **`Tests run: 47, Failures: 0, Errors: 0, Skipped: 0`** (`BUILD SUCCESS`).
   - Chi tiết 14 lớp đều **0 lỗi**: `DailyPickAllocationAndMetricsTest` (`4/4`, `0.482s`), `HardFilterServiceTest` (`4/4`, `0.013s`), `LiveConnectConcurrencyAndStateTest` (`3/3`, `3.744s`), `ScoringServiceTest` (`4/4`, `0.076s`), `QaAlgorithmStatisticalEvaluationTest` (`1/1`, `147.8s`), `QaGroupAHardFilterPropertyTest` (`4/4`, `1.154s`), `QaGroupBScoringFunctionTest` (`4/4`, `0.190s`), `QaGroupCDailyRecommendationsIntegrationTest` (`3/3`, `21.25s`), `QaGroupDLiveConnectStateMachineTest` (`7/7`, `0.297s`), `QaGroupEConcurrencyChaosTest` (`2/2`, `5.063s`), `QaGroupFNetworkFaultAndRecoveryTest` (`2/2`, `30.83s`), `QaGroupGPerformanceScaleAndSoakTest` (`3/3`, `47.86s`), `QaGroupHSecuritySafetyPrivacyTest` (`4/4`, `7.743s`), `QaGroupJDataIntegrityAndMigrationTest` (`2/2`, `2.420s`).
   - **Ghi nhận trung thực về micro-benchmark tick quy mô lớn** ([group_g_scaling_benchmarks.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_g_scaling_benchmarks.csv)): sau khi gộp burst tick `> 30` user ở `LiveConnectEngine.handleJoinQueueInternal`, 5 tick `connect_tick` ở `Q=1000` không còn được làm ấm JIT qua 1.000 lần chạy lặp trước khi đo nên ghi nhận `p50=1544.93ms / p95=1769.82ms`, đồng thời giúp tổng thời gian `QaGroupG` giảm gần 4,6x (`220.3s → 47.86s`). Độ trễ mạng LAN/WAN thật ([group_f_network_latency.csv](file:///d:/N3%20HK1/Matching.com/qa-evaluation/results/group_f_network_latency.csv)) giữ ổn định: `LAN p95=14.28ms`, `WAN_DOMESTIC p95=45.65ms`, `WAN_FAR p95=219.92ms`, `WEAK_MOBILE_BURST p95=750.07ms`.
2. **Frontend TypeScript / Build / Playwright E2E + WCAG + Lighthouse:**
   - Kiểm tra sau toàn bộ chỉnh sửa frontend (`matching-frontend` không thay đổi thêm từ sau lần chạy đạt `2/2`): `npx tsc --noEmit` & `vite build` `0` lỗi, Playwright ([e2e_playwright.log](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/e2e_playwright.log)) **`2/2 PASS` (`21.9s`)**, `totalViolationsCount = 0`, `under44pxCount = 0`, Lighthouse Accessibility **`100/100`** trên 4 routes.
3. **Toàn vẹn CSDL sản phẩm & cụm dịch vụ LAN đang chạy:**
   - Đối chiếu [prod_db_before.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/prod_db_before.txt) vs [prod_db_after_phase2.txt](file:///d:/N3%20HK1/Matching.com/qa-evaluation/logs/prod_db_after_phase2.txt): **`PROD_DB_DIFF_COUNT=0`** (`users=7`, `0` dữ liệu ảo lọt vào `matching_p2p_db`).
   - Toàn bộ 4 thành phần dịch vụ LAN của bản đã vá đều đang chạy và lắng nghe cổng chuẩn: MariaDB (`3306`), Spring Boot (`8080`, `/api/network/info` → HTTP `200`, đã đồng bộ 7 hồ sơ), React Vite (`5173`, `/login` → HTTP `200`), và Dual Peer Agents (`9001–9302`, phát hiện nhau qua UDP LAN Broadcast).
