package com.matching.server.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.DailyRecommendationDtos.DailyPickCardDto;
import com.matching.server.dto.DailyRecommendationDtos.RecommendationActionRequest;
import com.matching.server.entity.*;
import com.matching.server.matching.connect.GreedyMaxWeightPairMatcher;
import com.matching.server.matching.connect.LiveConnectEngine;
import com.matching.server.matching.daily.GreedyCappedMmrDailyPickAllocator;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.matching.service.MatchingSnapshotLoader;
import com.matching.server.matching.service.MatchingSnapshotLoader.LoadedPopulationBundle;
import com.matching.server.repository.*;
import com.matching.server.security.JwtService;
import com.matching.server.service.MatchingAppService;
import com.matching.server.service.PeerRegistryService;
import com.matching.server.service.ProfileExtendedService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * NHÓM KIỂM THỬ G: HIỆU NĂNG, QUY MÔ, N+1 SQL, INDEX & ĐỘ BỀN BỘ NHỚ (SOAK)
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class QaGroupGPerformanceScaleAndSoakTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private EntityManagerFactory emf;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DailyRecommendationService dailyService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private PreferenceRepository preferenceRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private ProfileInterestRepository profileInterestRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private ImpressionRepository impressionRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private ConnectSessionRepository connectSessionRepository;
    @Autowired private ProfileExtendedService profileExtendedService;

    @Test
    void testConnectTickScale10_100_1000AndDailyBatchScale50_500_5000() throws Exception {
        MatchingProperties props = new MatchingProperties();
        props.getConnect().setTickIntervalMs(60_000L);
        props.getConnect().setTheta0(0.99); // Ngăn không chuyển sang PROPOSED để mỗi tick đánh giá đủ Q*(Q-1)/2 cặp cạnh
        props.getConnect().setThetaMin(0.99);

        FeatureExtractor ext = new FeatureExtractor(props);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, props);
        HardFilterService hf = new HardFilterService(props);
        GreedyCappedMmrDailyPickAllocator dailyAlloc = new GreedyCappedMmrDailyPickAllocator(hf, scorer, ext, props);

        StringBuilder perfCsv = new StringBuilder();
        perfCsv.append("benchmark,size,runs,p50_ms,p95_ms,max_ms,notes\n");

        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 12, 0);
        Random rng = new Random(20261126L);

        // 1. Live Connect Tick scaling: Q = 10, 100, 1000
        for (int qSize : new int[]{10, 100, 1000}) {
            Map<Long, UserMatchingSnapshot> pop = buildSyntheticPop(qSize, rng, now, false);
            ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), now);
            HardFilterContext hCtx = new HardFilterContext(qSize, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

            MatchingSnapshotLoader loader = mock(MatchingSnapshotLoader.class);
            when(loader.loadPopulationBundle(any(), any())).thenReturn(new LoadedPopulationBundle(pop, sCtx, hCtx));
            ConnectSessionRepository csRepo = mock(ConnectSessionRepository.class);
            when(csRepo.findAllActiveSessions()).thenReturn(Collections.emptyList());
            when(csRepo.findSessionsProposedSince(any())).thenReturn(Collections.emptyList());

            LiveConnectEngine engine = new LiveConnectEngine(
                    loader, hf, scorer, new GreedyMaxWeightPairMatcher(),
                    csRepo, mock(ImpressionRepository.class), mock(PeerRegistryService.class),
                    mock(ProfileExtendedService.class), mock(MatchingAppService.class),
                    mock(SimpMessagingTemplate.class), props, new ObjectMapper()
            );
            engine.setBypassPeerRegistryOnlineCheckForTest(true);
            engine.startActorLoop();
            try {
                for (long uid = 1; uid <= qSize; uid++) {
                    engine.joinQueue(uid, null);
                }
                int runs = (qSize == 1000) ? 5 : 15;
                List<Double> times = new ArrayList<>(runs);
                for (int r = 0; r < runs; r++) {
                    long t0 = System.nanoTime();
                    engine.triggerMatchingTickForTest();
                    times.add((System.nanoTime() - t0) / 1_000_000.0);
                }
                double p50 = LiveConnectEngine.computePercentile(times, 50);
                double p95 = LiveConnectEngine.computePercentile(times, 95);
                double max = times.stream().mapToDouble(Double::doubleValue).max().orElse(0);
                perfCsv.append(String.format(Locale.US, "connect_tick,%d,%d,%.2f,%.2f,%.2f,50:50 M/F cohort%n",
                        qSize, runs, p50, p95, max));
            } finally {
                engine.shutdownActor();
            }
        }

        // 2. Daily Batch allocation scaling: N = 50, 500, 5000 (với các nhóm tuổi thực tế để đo khả năng mở rộng)
        for (int n : new int[]{50, 500, 5000}) {
            // Với N=5000 dùng 20 nhóm tuổi hẹp (~125 ứng viên hợp lệ mỗi người) đại diện ứng dụng phân mảnh theo độ tuổi
            Map<Long, UserMatchingSnapshot> pop = buildSyntheticPop(n, new Random(2026L + n), now, n >= 1000);
            ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), now);
            HardFilterContext hCtx = new HardFilterContext(n, Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

            int runs = (n >= 5000) ? 1 : 3;
            List<Double> times = new ArrayList<>();
            for (int r = 0; r < runs; r++) {
                long t0 = System.nanoTime();
                dailyAlloc.allocateDailyBatch(pop, hCtx, sCtx, Map.of(), 100L + r);
                times.add((System.nanoTime() - t0) / 1_000_000.0);
            }
            double p50 = LiveConnectEngine.computePercentile(times, 50);
            double p95 = LiveConnectEngine.computePercentile(times, 95);
            double max = times.stream().mapToDouble(Double::doubleValue).max().orElse(0);
            perfCsv.append(String.format(Locale.US, "daily_batch,%d,%d,%.2f,%.2f,%.2f,%s%n",
                    n, runs, p50, p95, max, n >= 1000 ? "age-segmented cohorts" : "single age cohort"));
        }

        Path out = Path.of("..", "qa-evaluation", "results", "group_g_scaling_benchmarks.csv");
        Files.createDirectories(out.getParent());
        Files.writeString(out, perfCsv.toString(), StandardCharsets.UTF_8);
    }

    @Test
    void testApiP95LatencyConcurrent30UsersAndSqlNPlusOneAndIndexes() throws Exception {
        cleanDb();
        List<Long> userIds = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            Gender g = (i % 2 == 0) ? Gender.FEMALE : Gender.MALE;
            Gender pref = (i % 2 == 0) ? Gender.MALE : Gender.FEMALE;
            User u = userRepository.save(new User("qa_g_u" + i, "qag" + i + "@qa.local", "h"));
            Profile p = new Profile();
            p.setUser(u);
            p.setDisplayName("Perf User " + i);
            p.setAge(23);
            p.setGender(g);
            p.setInterestedIn(pref);
            p.setBio("Bio perf check >= 20 chars for completion");
            p.setInterests("coding,coffee,music");
            profileRepository.save(p);
            profileExtendedService.syncUserInterests(u.getId(), List.of("coding", "coffee", "music"));
            preferenceRepository.save(new Preference(u.getId(), pref, 18, 30, RelationshipGoal.SERIOUS_DATING));
            qaRepository.save(new QuestionnaireAnswer(u.getId(), "q_weekend", 3, 2));
            profileExtendedService.recalculateAndSaveUserStats(p);
            userIds.add(u.getId());
        }
        // Tạo sẵn 1 số match để test GET /api/matches
        User firstM = userRepository.findById(userIds.get(0)).orElseThrow();
        for (int k = 1; k <= 5; k++) {
            matchRecordRepository.save(new MatchRecord(firstM, userRepository.findById(userIds.get(k)).orElseThrow()));
        }
        dailyService.runScheduledDailyBatch();

        // Warmup JVM & Hibernate pool
        String sampleJwt = jwtService.generateToken(userIds.get(0), "qa_g_u1");
        mockMvc.perform(get("/api/recommendations/today").header("Authorization", "Bearer " + sampleJwt))
                .andExpect(status().isOk());

        // 1. Đo chính xác số lượng SQL statements trên mỗi endpoint chính bằng Hibernate Statistics
        SessionFactory sf = emf.unwrap(SessionFactory.class);
        Statistics stats = sf.getStatistics();
        stats.setStatisticsEnabled(true);

        StringBuilder sqlAudit = new StringBuilder();
        sqlAudit.append("endpoint,sqlStatementsCount\n");

        String[][] endpoints = {
                {"GET", "/api/recommendations/today"},
                {"GET", "/api/connect/status"},
                {"GET", "/api/matching/metrics"},
                {"GET", "/api/profiles/me/extended"},
                {"GET", "/api/matches"}
        };
        for (String[] ep : endpoints) {
            stats.clear();
            mockMvc.perform(request(org.springframework.http.HttpMethod.valueOf(ep[0]), ep[1])
                            .header("Authorization", "Bearer " + sampleJwt))
                    .andExpect(status().isOk());
            sqlAudit.append(ep[0]).append(" ").append(ep[1]).append(",").append(stats.getPrepareStatementCount()).append("\n");
        }

        // 2. Đo latency p50 / p95 / max dưới tải 30 người dùng đồng thời x 10 lượt (= 300 reqs mỗi endpoint)
        ExecutorService pool = Executors.newFixedThreadPool(16);
        StringBuilder apiLatencyCsv = new StringBuilder();
        apiLatencyCsv.append("endpoint,requests,p50_ms,p95_ms,max_ms\n");

        List<String> failedSlaEndpoints = new ArrayList<>();
        try {
            for (String[] ep : endpoints) {
                List<Double> lats = Collections.synchronizedList(new ArrayList<>());
                List<Future<?>> futs = new ArrayList<>();
                for (int r = 0; r < 10; r++) {
                    for (Long uid : userIds) {
                        final String tok = jwtService.generateToken(uid, "qa_g_u");
                        futs.add(pool.submit(() -> {
                            long t0 = System.nanoTime();
                            try {
                                mockMvc.perform(request(org.springframework.http.HttpMethod.valueOf(ep[0]), ep[1])
                                                .header("Authorization", "Bearer " + tok))
                                        .andExpect(status().isOk());
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                            lats.add((System.nanoTime() - t0) / 1_000_000.0);
                        }));
                    }
                }
                for (Future<?> f : futs) f.get(30, TimeUnit.SECONDS);
                double p50 = LiveConnectEngine.computePercentile(lats, 50);
                double p95 = LiveConnectEngine.computePercentile(lats, 95);
                double max = lats.stream().mapToDouble(Double::doubleValue).max().orElse(0);
                apiLatencyCsv.append(String.format(Locale.US, "%s %s,%d,%.2f,%.2f,%.2f%n",
                        ep[0], ep[1], lats.size(), p50, p95, max));

                if (p95 >= 100.0) {
                    failedSlaEndpoints.add(String.format(Locale.US, "%s p95=%.2fms (>=100ms)", ep[1], p95));
                }
            }
        } finally {
            pool.shutdownNow();
        }

        // 3. Kiểm tra EXPLAIN plan trên MySQL cho các truy vấn chính
        List<Map<String, Object>> expDp = jdbcTemplate.queryForList(
                "EXPLAIN SELECT * FROM daily_picks WHERE user_id = ? AND pick_date = CURDATE() ORDER BY rank_order",
                userIds.get(0));
        List<Map<String, Object>> expCs = jdbcTemplate.queryForList(
                "EXPLAIN SELECT * FROM connect_sessions WHERE status IN ('PROPOSED', 'CONNECTED')");
        sqlAudit.append("\nEXPLAIN_daily_picks=").append(expDp)
                .append("\nEXPLAIN_connect_sessions=").append(expCs).append("\n");

        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_g_api_p95_30users.csv"),
                apiLatencyCsv.toString(), StandardCharsets.UTF_8);
        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_g_sql_audit.txt"),
                sqlAudit.toString(), StandardCharsets.UTF_8);

        assertTrue(failedSlaEndpoints.isEmpty(),
                "Các API vượt ngưỡng p95 < 100ms dưới tải 30 users đồng thời: " + failedSlaEndpoints);
    }

    @Test
    void testSustainedMemorySoakAndCacheBoundsAudit() throws Exception {
        // Kiểm tra bộ nhớ heap qua 2.500 chu kỳ hoạt động liên tục + kiểm tra kích thước cache in-memory
        cleanDb();
        User u1 = userRepository.save(new User("soak1", "s1@qa.local", "h"));
        User u2 = userRepository.save(new User("soak2", "s2@qa.local", "h"));
        for (User u : List.of(u1, u2)) {
            Profile p = new Profile();
            p.setUser(u);
            p.setDisplayName(u.getUsername());
            p.setAge(23);
            p.setGender(u == u1 ? Gender.MALE : Gender.FEMALE);
            p.setInterestedIn(u == u1 ? Gender.FEMALE : Gender.MALE);
            p.setInterests("coding,coffee");
            profileRepository.save(p);
            preferenceRepository.save(new Preference(u.getId(), p.getInterestedIn(), 18, 30, RelationshipGoal.SERIOUS_DATING));
            profileExtendedService.ensureUserExtendedRecordsInitialized(p);
        }

        List<DailyPickCardDto> u1Picks = dailyService.getTodayRecommendations(u1.getId()).picks();
        assertFalse(u1Picks.isEmpty());
        Long pickId = u1Picks.get(0).pickId();

        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        System.gc();
        long heapStartMb = mem.getHeapMemoryUsage().getUsed() / (1024 * 1024);

        for (int i = 0; i < 2500; i++) {
            dailyService.recordAction(u1.getId(), pickId,
                    new RecommendationActionRequest("VIEW", 10L, null, "soak-key-" + i));
        }
        DailyRecommendationService targetDaily = AopTestUtils.getTargetObject(dailyService);
        Field f = DailyRecommendationService.class.getDeclaredField("processedIdempotencyKeys");
        f.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<String, ?> map = (Map<String, ?>) f.get(targetDaily);
        int dailyCacheSizeAfter2500 = map.size();

        System.gc();
        long heapEndMb = mem.getHeapMemoryUsage().getUsed() / (1024 * 1024);

        String soakSummary = String.format(Locale.US,
                "HEAP_START_MB=%d%nHEAP_AFTER_2500_OPS_MB=%d%nDAILY_IDEMPOTENCY_CACHE_SIZE=%d%nBOUNDED=%s%n",
                heapStartMb, heapEndMb, dailyCacheSizeAfter2500, dailyCacheSizeAfter2500 <= 1000);
        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_g_soak_memory.txt"),
                soakSummary, StandardCharsets.UTF_8);

        assertTrue(dailyCacheSizeAfter2500 <= 1000,
                "PHÁT HIỆN LỖI P2: DailyRecommendationService.processedIdempotencyKeys dùng ConcurrentHashMap không giới hạn (đã phình lên "
                        + dailyCacheSizeAfter2500 + " mục sau 2.500 khóa) -> nguy cơ rò rỉ bộ nhớ nếu chạy lâu (soak)!");
    }

    private Map<Long, UserMatchingSnapshot> buildSyntheticPop(int n, Random rng, LocalDateTime now, boolean segmentedAgeCohorts) {
        Map<Long, UserMatchingSnapshot> map = new LinkedHashMap<>();
        String[] ints = {"coding", "music", "coffee", "travel", "books", "yoga", "gaming", "hiking"};
        for (long id = 1; id <= n; id++) {
            boolean female = (id % 2 == 0);
            int cohort = segmentedAgeCohorts ? (int) (id % 20) : 0;
            int age = 20 + cohort;
            int minAge = segmentedAgeCohorts ? age : 18;
            int maxAge = segmentedAgeCohorts ? age : 40;
            Map<String, String> tagMap = new LinkedHashMap<>();
            tagMap.put(ints[rng.nextInt(ints.length)], "A");
            tagMap.put(ints[rng.nextInt(ints.length)], "B");
            tagMap.put(ints[rng.nextInt(ints.length)], "C");
            map.put(id, new UserMatchingSnapshot(
                    id, "p" + id, "P" + id, age, female ? Gender.FEMALE : Gender.MALE, "Bio", null,
                    female ? Gender.MALE : Gender.FEMALE, minAge, maxAge, RelationshipGoal.SERIOUS_DATING,
                    tagMap,
                    Map.of("q_weekend", new QuestionAnswerValue(1 + rng.nextInt(5), 2)),
                    now, 0.8, 0.9, now.minusDays(10), true
            ));
        }
        return map;
    }

    private void cleanDb() {
        connectSessionRepository.deleteAll();
        dailyPickRepository.deleteAll();
        impressionRepository.deleteAll();
        matchRecordRepository.deleteAll();
        swipeRepository.deleteAll();
        userBlockRepository.deleteAll();
        qaRepository.deleteAll();
        profileInterestRepository.deleteAll();
        userStatsRepository.deleteAll();
        preferenceRepository.deleteAll();
        profileRepository.deleteAll();
        userRepository.deleteAll();
    }
}
