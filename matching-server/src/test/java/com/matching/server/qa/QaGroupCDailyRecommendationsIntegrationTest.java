package com.matching.server.qa;

import com.matching.server.config.MatchingProperties;
import com.matching.server.dto.DailyRecommendationDtos.DailyPickCardDto;
import com.matching.server.dto.DailyRecommendationDtos.TodayRecommendationsResponse;
import com.matching.server.entity.*;
import com.matching.server.matching.daily.DailyPickAllocator.CandidateAllocation;
import com.matching.server.matching.daily.GreedyCappedMmrDailyPickAllocator;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.metrics.MatchingMetricsService;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import com.matching.server.matching.service.DailyRecommendationService;
import com.matching.server.repository.*;
import com.matching.server.service.ProfileExtendedService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NHÓM KIỂM THỬ C: GỢI Ý 5 NGƯỜI MỖI NGÀY (INTEGRATION TRÊN SCHEMA QA TEST)
 */
@SpringBootTest
@ActiveProfiles("test")
class QaGroupCDailyRecommendationsIntegrationTest {

    @Autowired private DailyRecommendationService dailyService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private PreferenceRepository preferenceRepository;
    @Autowired private InterestRepository interestRepository;
    @Autowired private ProfileInterestRepository profileInterestRepository;
    @Autowired private QuestionnaireAnswerRepository qaRepository;
    @Autowired private UserStatsRepository userStatsRepository;
    @Autowired private UserBlockRepository userBlockRepository;
    @Autowired private DailyPickRepository dailyPickRepository;
    @Autowired private ImpressionRepository impressionRepository;
    @Autowired private SwipeRepository swipeRepository;
    @Autowired private MatchRecordRepository matchRecordRepository;
    @Autowired private ConnectSessionRepository connectSessionRepository;
    @Autowired private ProfileExtendedService profileExtendedService;
    @Autowired private MatchingProperties properties;

    private List<Long> femaleIds;
    private List<Long> maleIds;

    @BeforeEach
    void resetIsolatedTestDatabase() {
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

        femaleIds = new ArrayList<>();
        maleIds = new ArrayList<>();
        String[][] nichePairs = {
                {"coding", "gaming"}, {"music", "guitar"}, {"hiking", "running"},
                {"books", "coffee"}, {"art", "photography"}, {"cooking", "yoga"}
        };

        for (int i = 1; i <= 26; i++) {
            boolean isMale = (i <= 10);
            Gender gender = isMale ? Gender.MALE : Gender.FEMALE;
            Gender pref = isMale ? Gender.FEMALE : Gender.MALE;
            String uname = "qa_c_u" + i;

            User u = new User(uname, uname + "@qa.local", "hash");
            // User 25 & 26 là người dùng cũ > 10 ngày; giữ 1..24 cũ trừ user 15 (new user)
            u.setCreatedAt(i == 15 ? LocalDateTime.now().minusHours(6) : LocalDateTime.now().minusDays(20));
            u = userRepository.save(u);

            Profile p = new Profile();
            p.setUser(u);
            p.setDisplayName("QA User " + i);
            p.setAge(23);
            p.setGender(gender);
            p.setInterestedIn(pref);
            p.setBio("Hồ sơ kiểm thử tích hợp cho nhóm C về gợi ý mỗi ngày.");
            String[] pair = nichePairs[i % nichePairs.length];
            p.setInterests(pair[0] + "," + pair[1] + ",coffee");
            p = profileRepository.save(p);

            profileExtendedService.syncUserInterests(u.getId(), List.of(pair[0], pair[1], "coffee"));
            preferenceRepository.save(new Preference(u.getId(), pref, 19, 30, RelationshipGoal.SERIOUS_DATING));
            qaRepository.save(new QuestionnaireAnswer(u.getId(), "q_weekend", 3, 2));
            profileExtendedService.recalculateAndSaveUserStats(p);

            if (isMale) maleIds.add(u.getId());
            else femaleIds.add(u.getId());
        }
    }

    @Test
    void testBatchIdempotencyFreezeImpressionsAndExposureCap() throws Exception {
        // Chặn user 11 bởi user 1 để kiểm tra lọc cứng trong batch
        Long viewer1 = maleIds.get(0);
        Long blockedFemale = femaleIds.get(0);
        profileExtendedService.blockOrReportUser(viewer1, blockedFemale, "BLOCK", "QA block check");

        // Chạy lô lần 1 & lần 2 liên tiếp -> phải idempotent, không sinh bản ghi trùng
        dailyService.runScheduledDailyBatch();
        long countAfter1 = dailyPickRepository.count();
        long impAfter1 = impressionRepository.count();

        dailyService.runScheduledDailyBatch();
        long countAfter2 = dailyPickRepository.count();
        long impAfter2 = impressionRepository.count();

        assertEquals(countAfter1, countAfter2, "Chạy job batch hai lần liên tiếp KHÔNG được tạo thêm daily_picks");
        assertEquals(impAfter1, impAfter2, "Chạy job batch hai lần liên tiếp KHÔNG được tạo thêm impressions");

        // Tải lại nhiều lần trong ngày trả cùng danh sách & thứ hạng
        TodayRecommendationsResponse r1 = dailyService.getTodayRecommendations(viewer1);
        TodayRecommendationsResponse r2 = dailyService.getTodayRecommendations(viewer1);
        assertEquals(5, r1.picks().size());
        assertEquals(r1.picks().stream().map(DailyPickCardDto::candidateUserId).toList(),
                r2.picks().stream().map(DailyPickCardDto::candidateUserId).toList(),
                "Tải lại trong ngày phải đóng băng danh sách và giữ nguyên thứ tự");

        // Không có người bị chặn trong kết quả
        assertTrue(r1.picks().stream().noneMatch(c -> c.candidateUserId().equals(blockedFemale)),
                "Người bị chặn không bao giờ được lọt vào daily_picks");

        // Kiểm tra Exposure Cap (mọi ứng viên <= 8 lần/ngày)
        LocalDate today = LocalDate.now();
        List<DailyPick> allToday = dailyPickRepository.findByPickDate(today);
        Map<Long, Integer> expCounts = new HashMap<>();
        for (DailyPick dp : allToday) {
            expCounts.merge(dp.getCandidateId(), 1, Integer::sum);
            assertNotNull(dp.getFeaturesJson());
            assertFalse(dp.getFeaturesJson().isBlank());
            assertNotNull(dp.getReasonsJson());
            assertFalse(dp.getReasonsJson().isBlank());
            assertEquals(properties.getAlgoVersion(), dp.getAlgoVersion());
            assertNotNull(dp.getImpressionId());
            Impression imp = impressionRepository.findById(dp.getImpressionId()).orElseThrow();
            assertEquals("DAILY", imp.getSource());
            assertEquals(dp.getScore(), imp.getScoreAtShow(), 1e-6);
        }
        int maxExp = expCounts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        assertTrue(maxExp <= properties.getDaily().getDailyExposureCap(),
                "Không ứng viên nào được vượt cap=" + properties.getDaily().getDailyExposureCap() + ", thực tế=" + maxExp);

        // Kiểm tra user mới đăng ký giữa ngày có danh sách ngay
        User midDay = new User("mid_day_newbie", "midday@qa.local", "hash");
        midDay = userRepository.save(midDay);
        Profile mp = new Profile();
        mp.setUser(midDay);
        mp.setDisplayName("Midday Newbie");
        mp.setAge(23);
        mp.setGender(Gender.MALE);
        mp.setInterestedIn(Gender.FEMALE);
        mp.setInterests("coding,coffee");
        profileRepository.save(mp);
        preferenceRepository.save(new Preference(midDay.getId(), Gender.FEMALE, 19, 30, RelationshipGoal.SERIOUS_DATING));
        profileExtendedService.ensureUserExtendedRecordsInitialized(mp);

        TodayRecommendationsResponse middayResp = dailyService.getTodayRecommendations(midDay.getId());
        assertFalse(middayResp.picks().isEmpty(), "Người dùng mới hoàn tất hồ sơ giữa ngày phải có danh sách ngay");

        // Kiểm tra chuyển sang ngày mới (mô phỏng ngày hôm qua đã đóng băng sẵn ở DB) -> hôm nay không xáo trộn
        double gini = MatchingMetricsService.computeGiniCoefficient(expCounts.values());
        double coverage = MatchingMetricsService.computeCatalogCoverage(expCounts.values());
        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_c_integration_summary.txt"),
                String.format(Locale.US,
                        "COUNT_AFTER_1=%d%nCOUNT_AFTER_2=%d%nMAX_EXPOSURE=%d%nGINI=%.4f%nCOVERAGE=%.4f%n",
                        countAfter1, countAfter2, maxExp, gini, coverage),
                StandardCharsets.UTF_8);
    }

    @Test
    void testExplorationSoftmaxStatisticalDistributionAndMmrDiversity() throws Exception {
        MatchingProperties customProps = new MatchingProperties();
        FeatureExtractor ext = new FeatureExtractor(customProps);
        PriorWeightsScorer scorer = new PriorWeightsScorer(ext, customProps);
        HardFilterService hf = new HardFilterService(customProps);
        GreedyCappedMmrDailyPickAllocator alloc = new GreedyCappedMmrDailyPickAllocator(hf, scorer, ext, customProps);

        LocalDateTime now = LocalDateTime.of(2026, 11, 26, 9, 0);
        UserMatchingSnapshot viewer = new UserMatchingSnapshot(
                900L, "v900", "Viewer", 24, Gender.MALE, "Bio", null, Gender.FEMALE, 18, 35,
                RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code", "music", "Music", "coffee", "Coffee"),
                Map.of("q_weekend", new QuestionAnswerValue(4, 2)), now, 0.9, 1.0, now.minusDays(20), true
        );
        List<UserMatchingSnapshot> pop = new ArrayList<>();
        pop.add(viewer);
        for (long i = 1; i <= 15; i++) {
            Map<String, String> ints = (i <= 5)
                    ? Map.of("coding", "Code", "music", "Music", "tag" + i, "T" + i)
                    : Map.of("coding", "Code", "other" + i, "O" + i);
            pop.add(new UserMatchingSnapshot(
                    i, "c" + i, "Cand " + i, 23, Gender.FEMALE, "Bio", null, Gender.MALE, 18, 35,
                    RelationshipGoal.SERIOUS_DATING, ints, Map.of("q_weekend", new QuestionAnswerValue(4, 2)),
                    now, Math.max(0.1, 1.0 - i * 0.05), Math.max(0.2, 1.0 - i * 0.04), now.minusDays(20), i <= 8
            ));
        }
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop), Map.of(), now);
        HardFilterContext hCtx = new HardFilterContext(pop.size(), Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        // Chạy 2000 lần với T=0.05 (tập trung mạnh vào hạng 6..7) vs T=0.50 (dàn đều hơn tới hạng 15)
        customProps.getDaily().setDailyExposureCap(100);
        int trials = 2000;

        customProps.getDaily().setExplorationTemperature(0.05);
        Map<Long, Integer> countsCold = new HashMap<>();
        for (int t = 0; t < trials; t++) {
            List<CandidateAllocation> res = alloc.allocateForSingleUser(viewer, pop, hCtx, sCtx, Map.of(), 50000L + t);
            CandidateAllocation exp = res.stream().filter(CandidateAllocation::explorationSlot).findFirst().orElseThrow();
            countsCold.merge(exp.candidate().getUserId(), 1, Integer::sum);
        }

        customProps.getDaily().setExplorationTemperature(0.50);
        Map<Long, Integer> countsWarm = new HashMap<>();
        for (int t = 0; t < trials; t++) {
            List<CandidateAllocation> res = alloc.allocateForSingleUser(viewer, pop, hCtx, sCtx, Map.of(), 60000L + t);
            CandidateAllocation exp = res.stream().filter(CandidateAllocation::explorationSlot).findFirst().orElseThrow();
            countsWarm.merge(exp.candidate().getUserId(), 1, Integer::sum);
        }

        double entropyCold = shannonEntropy(countsCold, trials);
        double entropyWarm = shannonEntropy(countsWarm, trials);
        assertTrue(entropyWarm > entropyCold,
                "Nhiệt độ Softmax cao hơn (0.50 vs 0.05) phải tạo phân phối khám phá có entropy cao hơn: warm="
                        + entropyWarm + " vs cold=" + entropyCold);

        // Kiểm tra toàn bộ lượt khám phá chỉ rơi vào nhóm hạng 6..15
        for (Long cid : countsWarm.keySet()) {
            assertTrue(cid >= 6L && cid <= 15L, "Exploration picked out of window rank 6..15: id=" + cid);
        }

        Files.writeString(Path.of("..", "qa-evaluation", "results", "group_c_softmax_entropy.txt"),
                String.format(Locale.US, "TRIALS=%d%nENTROPY_TEMP_0_05=%.4f%nENTROPY_TEMP_0_50=%.4f%n",
                        trials, entropyCold, entropyWarm),
                StandardCharsets.UTF_8);
    }

    @Test
    void testMidnightCronBoundaryRespectedEvenWhenCustomCronConfigured() {
        // Kiểm tra hàm tĩnh với cron mặc định 00:05
        LocalDateTime before5 = LocalDateTime.of(2026, 11, 26, 0, 4, 59);
        LocalDateTime after5 = LocalDateTime.of(2026, 11, 26, 0, 5, 1);
        assertEquals(LocalDateTime.of(2026, 11, 26, 0, 5, 0), DailyRecommendationService.computeNextBatchTimestamp(before5));
        assertEquals(LocalDateTime.of(2026, 11, 27, 0, 5, 0), DailyRecommendationService.computeNextBatchTimestamp(after5));

        // Kiểm chứng phát hiện P2: Nếu đổi cron thành 03:30:00, DailyRecommendationService.getTodayRecommendations vẫn trả về 00:05:00 bị hard-code!
        String oldCron = properties.getDaily().getCron();
        try {
            properties.getDaily().setCron("0 30 3 * * *");
            TodayRecommendationsResponse resp = dailyService.getTodayRecommendations(maleIds.get(0));
            assertEquals(LocalDateTime.of(resp.nextBatchAt().toLocalDate(), java.time.LocalTime.of(3, 30, 0)),
                    resp.nextBatchAt(),
                    "PHÁT HIỆN LỖI P2: DailyRecommendationService.computeNextBatchTimestamp hard-code 00:05:00 thay vì phân tích app.matching.daily.cron");
        } finally {
            properties.getDaily().setCron(oldCron);
        }
    }

    private static double shannonEntropy(Map<Long, Integer> counts, int total) {
        double h = 0.0;
        for (int c : counts.values()) {
            if (c <= 0) continue;
            double p = (double) c / total;
            h -= p * Math.log(p);
        }
        return h;
    }
}
