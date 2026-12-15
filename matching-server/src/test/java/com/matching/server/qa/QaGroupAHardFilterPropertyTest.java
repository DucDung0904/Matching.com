package com.matching.server.qa;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.daily.DailyPickAllocator.CandidateAllocation;
import com.matching.server.matching.daily.GreedyCappedMmrDailyPickAllocator;
import com.matching.server.matching.filter.HardFilterContext;
import com.matching.server.matching.filter.HardFilterService;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NHÓM KIỂM THỬ A: LỌC CỨNG HAI CHIỀU (UNIT + BOUNDARY + PROPERTY-BASED FUZZING)
 */
class QaGroupAHardFilterPropertyTest {

    private MatchingProperties properties;
    private HardFilterService hardFilterService;
    private FeatureExtractor featureExtractor;
    private PriorWeightsScorer priorScorer;
    private GreedyCappedMmrDailyPickAllocator allocator;
    private LocalDateTime refTime;

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        hardFilterService = new HardFilterService(properties);
        featureExtractor = new FeatureExtractor(properties);
        priorScorer = new PriorWeightsScorer(featureExtractor, properties);
        allocator = new GreedyCappedMmrDailyPickAllocator(hardFilterService, priorScorer, featureExtractor, properties);
        refTime = LocalDateTime.of(2026, 11, 26, 10, 0, 0);
    }

    private UserMatchingSnapshot user(
            Long id, int age, Gender gender, Gender prefGender, int minAge, int maxAge, boolean online
    ) {
        return new UserMatchingSnapshot(
                id, "qa_u" + id, "QA User " + id, age, gender, "Bio", null,
                prefGender, minAge, maxAge, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "music", "Âm nhạc"),
                Map.of(), refTime, 0.8, 0.9, refTime.minusDays(10), online
        );
    }

    @Test
    void testReciprocalAgeAndGenderBoundaries() {
        UserMatchingSnapshot a = user(1L, 25, Gender.MALE, Gender.FEMALE, 20, 28, true);

        // Đúng cận dưới (20) và cận trên (28) hai chiều
        UserMatchingSnapshot bLowerEdge = user(2L, 20, Gender.FEMALE, Gender.MALE, 25, 30, true);
        UserMatchingSnapshot bUpperEdge = user(3L, 28, Gender.FEMALE, Gender.MALE, 18, 25, true);
        assertTrue(hardFilterService.passesReciprocalDemographicFilter(a, bLowerEdge), "Cận dưới age == minAge phải khớp");
        assertTrue(hardFilterService.passesReciprocalDemographicFilter(a, bUpperEdge), "Cận trên age == maxAge phải khớp");

        // Sai lệch đúng 1 tuổi ở mỗi chiều
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(a, user(4L, 19, Gender.FEMALE, Gender.MALE, 20, 30, true)));
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(a, user(5L, 29, Gender.FEMALE, Gender.MALE, 20, 30, true)));
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(a, user(6L, 23, Gender.FEMALE, Gender.MALE, 26, 30, true)));
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(a, user(7L, 23, Gender.FEMALE, Gender.MALE, 18, 24, true)));

        // Giới tính 1 chiều (A thích ALL, nhưng B chỉ thích FEMALE trong khi A là MALE) -> PHẢI LOẠI
        assertFalse(hardFilterService.passesReciprocalDemographicFilter(
                user(8L, 24, Gender.MALE, Gender.ALL, 18, 35, true),
                user(9L, 24, Gender.FEMALE, Gender.FEMALE, 18, 35, true)
        ));
        assertTrue(hardFilterService.passesReciprocalDemographicFilter(
                user(10L, 24, Gender.OTHER, Gender.ALL, 18, 35, true),
                user(11L, 24, Gender.FEMALE, Gender.OTHER, 18, 35, true)
        ));
    }

    @Test
    void testBlocksBothDirectionsMatchesLikesAndCooldownWindows() {
        UserMatchingSnapshot u1 = user(1L, 24, Gender.MALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u2Blocked = user(2L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u3ReportedRev = user(3L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u4Matched = user(4L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u5Liked = user(5L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u6Skipped10d = user(6L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);
        UserMatchingSnapshot u7Skipped14dPlus = user(7L, 24, Gender.FEMALE, Gender.ALL, 18, 35, true);

        Set<String> blocks = Set.of(
                HardFilterContext.symmetricPairKey(1L, 2L), // 1 block 2
                HardFilterContext.symmetricPairKey(3L, 1L)  // 3 report 1
        );
        Set<String> matches = Set.of(HardFilterContext.symmetricPairKey(1L, 4L));
        Set<String> likes = Set.of(HardFilterContext.directedPairKey(1L, 5L));
        Map<String, LocalDateTime> skips = Map.of(
                HardFilterContext.directedPairKey(1L, 6L), refTime.minusDays(10),
                HardFilterContext.directedPairKey(1L, 7L), refTime.minusDays(14).minusHours(1)
        );

        HardFilterContext largePool = new HardFilterContext(25, blocks, matches, likes, skips, Set.of(), Map.of(), refTime);
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u1, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u2Blocked, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u2Blocked, u1, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u3ReportedRev, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u3ReportedRev, u1, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u4Matched, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u5Liked, largePool));
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u6Skipped10d, largePool));
        assertTrue(hardFilterService.passesDailyRecommendationFilter(u1, u7Skipped14dPlus, largePool));

        // Kiểm tra trong LiveConnect: Skip của u6 đối với u1 cũng chặn cả chiều u1 -> u6 trong cửa sổ
        HardFilterContext smallPool = new HardFilterContext(12, blocks, matches, likes, skips, Set.of(), Map.of(), refTime);
        assertTrue(hardFilterService.passesDailyRecommendationFilter(u1, u6Skipped10d, smallPool),
                "Quần thể nhỏ (<= 15) sau 10 ngày phải cho hiện lại (ngưỡng 7 ngày)");
        Map<String, LocalDateTime> skip6DaysAgo = Map.of(HardFilterContext.directedPairKey(1L, 6L), refTime.minusDays(6));
        HardFilterContext smallPool6d = new HardFilterContext(12, blocks, matches, likes, skip6DaysAgo, Set.of(), Map.of(), refTime);
        assertFalse(hardFilterService.passesDailyRecommendationFilter(u1, u6Skipped10d, smallPool6d));
    }

    @Test
    void testSmallPopulationUnder5NeverFillsWithIneligibleCandidates() {
        UserMatchingSnapshot viewer = user(1L, 23, Gender.MALE, Gender.FEMALE, 20, 26, true);
        List<UserMatchingSnapshot> pop = List.of(
                viewer,
                user(2L, 22, Gender.FEMALE, Gender.MALE, 20, 26, true),   // hợp lệ 1
                user(3L, 24, Gender.FEMALE, Gender.MALE, 20, 26, true),   // hợp lệ 2
                user(4L, 25, Gender.FEMALE, Gender.MALE, 20, 26, false),  // hợp lệ 3 (Daily không cần online)
                user(5L, 22, Gender.MALE, Gender.FEMALE, 20, 26, true),   // sai giới tính
                user(6L, 22, Gender.FEMALE, Gender.FEMALE, 20, 26, true), // sai giới tính chiều B->A
                user(7L, 31, Gender.FEMALE, Gender.MALE, 20, 26, true),   // quá tuổi
                user(8L, 22, Gender.FEMALE, Gender.MALE, 20, 26, true)    // bị chặn ở dưới
        );
        HardFilterContext ctx = new HardFilterContext(
                pop.size(),
                Set.of(HardFilterContext.symmetricPairKey(1L, 8L)),
                Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), refTime
        );
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop), Map.of(), refTime);
        List<CandidateAllocation> picks = allocator.allocateForSingleUser(viewer, pop, ctx, sCtx, Map.of(), 42L);
        assertEquals(3, picks.size(), "Khi chỉ có 3 người hợp lệ, chỉ hiển thị đúng 3 người, không bịa/chèn người vi phạm");
        Set<Long> returnedIds = new HashSet<>();
        picks.forEach(p -> returnedIds.add(p.candidate().getUserId()));
        assertEquals(Set.of(2L, 3L, 4L), returnedIds);
    }

    @Test
    void testPropertyBasedHardFilterSubsetAcross500RandomPopulations() throws Exception {
        Random rng = new Random(20261126L);
        Gender[] genders = {Gender.MALE, Gender.FEMALE, Gender.OTHER};
        Gender[] prefs = {Gender.MALE, Gender.FEMALE, Gender.ALL};
        RelationshipGoal[] goals = RelationshipGoal.values();

        int totalTrials = 500;
        long totalViewerChecks = 0;
        long totalLivePairChecks = 0;

        for (int trial = 0; trial < totalTrials; trial++) {
            int n = 2 + rng.nextInt(35);
            Map<Long, UserMatchingSnapshot> pop = new LinkedHashMap<>();
            for (long uid = 1; uid <= n; uid++) {
                int age = 18 + rng.nextInt(25);
                int minAge = 18 + rng.nextInt(15);
                int maxAge = minAge + rng.nextInt(20);
                pop.put(uid, new UserMatchingSnapshot(
                        uid, "fuzz_" + uid, "Fuzz " + uid, age,
                        genders[rng.nextInt(genders.length)], "Bio", null,
                        prefs[rng.nextInt(prefs.length)], minAge, maxAge,
                        goals[rng.nextInt(goals.length)],
                        Map.of("coding", "Lập trình", "h" + rng.nextInt(6), "Tag"),
                        Map.of(), refTime.minusHours(rng.nextInt(72)),
                        rng.nextDouble(), 0.3 + 0.7 * rng.nextDouble(),
                        refTime.minusDays(rng.nextInt(20)), rng.nextBoolean()
                ));
            }

            Set<String> blocks = new HashSet<>();
            Set<String> matches = new HashSet<>();
            Set<String> likes = new HashSet<>();
            Map<String, LocalDateTime> skips = new HashMap<>();
            Set<Long> busyUsers = new HashSet<>();
            Map<String, LocalDateTime> recentConnect = new HashMap<>();

            for (long a = 1; a <= n; a++) {
                if (rng.nextDouble() < 0.1) busyUsers.add(a);
                for (long b = a + 1; b <= n; b++) {
                    double r = rng.nextDouble();
                    if (r < 0.08) blocks.add(HardFilterContext.symmetricPairKey(a, b));
                    else if (r < 0.16) matches.add(HardFilterContext.symmetricPairKey(a, b));
                    if (rng.nextDouble() < 0.12) likes.add(HardFilterContext.directedPairKey(a, b));
                    if (rng.nextDouble() < 0.12) likes.add(HardFilterContext.directedPairKey(b, a));
                    if (rng.nextDouble() < 0.15) skips.put(HardFilterContext.directedPairKey(a, b), refTime.minusDays(rng.nextInt(25)));
                    if (rng.nextDouble() < 0.10) recentConnect.put(HardFilterContext.symmetricPairKey(a, b), refTime.minusHours(rng.nextInt(36)));
                }
            }

            HardFilterContext hCtx = new HardFilterContext(n, blocks, matches, likes, skips, busyUsers, recentConnect, refTime);
            ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), refTime);

            Map<Long, List<CandidateAllocation>> batch = allocator.allocateDailyBatch(pop, hCtx, sCtx, Map.of(), 20261126L + trial);
            for (Map.Entry<Long, List<CandidateAllocation>> e : batch.entrySet()) {
                Long viewerId = e.getKey();
                UserMatchingSnapshot viewer = pop.get(viewerId);
                Set<Long> eligibleDailyIds = new HashSet<>();
                for (UserMatchingSnapshot cand : hardFilterService.filterCandidatesForDaily(viewer, pop.values(), hCtx)) {
                    eligibleDailyIds.add(cand.getUserId());
                }

                List<CandidateAllocation> picks = e.getValue();
                assertTrue(picks.size() <= 5, "Trial " + trial + ": số gợi ý > 5");
                Set<Long> seen = new HashSet<>();
                for (CandidateAllocation alloc : picks) {
                    Long cid = alloc.candidate().getUserId();
                    assertTrue(eligibleDailyIds.contains(cid),
                            "Property violation ở trial " + trial + ": candidate " + cid + " không thỏa lọc cứng cho viewer " + viewerId);
                    assertTrue(seen.add(cid), "Trùng lặp candidate " + cid + " cho viewer " + viewerId);
                }
                totalViewerChecks++;
            }

            // Kiểm tra đối xứng lọc cứng Live Connect trên mọi cặp
            for (long a = 1; a <= n; a++) {
                for (long b = a + 1; b <= n; b++) {
                    boolean ab = hardFilterService.passesLiveConnectFilter(pop.get(a), pop.get(b), hCtx);
                    boolean ba = hardFilterService.passesLiveConnectFilter(pop.get(b), pop.get(a), hCtx);
                    assertEquals(ab, ba, "Lọc cứng Live Connect phải hoàn toàn đối xứng ở cặp (" + a + "," + b + ")");
                    totalLivePairChecks++;
                }
            }
        }

        Path summaryPath = Path.of("..", "qa-evaluation", "results", "group_a_property_summary.txt");
        Files.createDirectories(summaryPath.getParent());
        Files.writeString(summaryPath, String.format(Locale.US,
                "GROUP_A_STATUS=PASS%nTRIALS=%d%nVIEWER_BATCH_CHECKS=%d%nLIVE_PAIR_SYMMETRY_CHECKS=%d%n",
                totalTrials, totalViewerChecks, totalLivePairChecks), StandardCharsets.UTF_8);
    }
}
