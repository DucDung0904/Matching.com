package com.matching.server.matching;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit Test kiểm chứng Bước 4 (Đặc tả Mục C.3, C.4, C.5 & Đo lường Gợi ý ngày):
 * 1. Phân bổ công bằng có giới hạn xuất hiện (daily-exposure-cap = 8 hoặc cấu hình):
 *    Không một ứng viên nào vượt quá số lần xuất hiện tối đa cap/ngày, giảm hệ số Gini và tăng độ phủ.
 * 2. Đa dạng hóa MMR (λ = 0.70):
 *    Phạt ứng viên có hồ sơ quá giống với người đã chọn, ưu tiên ứng viên bổ sung sự đa dạng.
 * 3. Khe khám phá (Exploration Slot):
 *    Khi có >= 6 ứng viên hợp lệ, đúng 1 trong K=5 vị trí được lấy từ hạng 6..20 bằng lấy mẫu Softmax (T=0.15).
 * 4. Tính toán chính xác Hệ số Gini (Exposure Gini Coefficient) và Độ phủ (Catalog Coverage).
 */
class DailyPickAllocationAndMetricsTest {

    private MatchingProperties properties;
    private FeatureExtractor featureExtractor;
    private PriorWeightsScorer priorScorer;
    private HardFilterService hardFilterService;
    private GreedyCappedMmrDailyPickAllocator allocator;
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        featureExtractor = new FeatureExtractor(properties);
        priorScorer = new PriorWeightsScorer(featureExtractor, properties);
        hardFilterService = new HardFilterService(properties);
        allocator = new GreedyCappedMmrDailyPickAllocator(hardFilterService, priorScorer, featureExtractor, properties);
        now = LocalDateTime.of(2026, 11, 24, 9, 0);
    }

    private UserMatchingSnapshot makeUser(
            Long id,
            RelationshipGoal goal,
            Map<String, String> interests,
            int qAns,
            double completion,
            boolean isNewUser
    ) {
        return new UserMatchingSnapshot(
                id, "u" + id, "User " + id, 22, Gender.OTHER, "Bio", null,
                Gender.ALL, 18, 35, goal, interests,
                Map.of(
                        "q_weekend", new QuestionAnswerValue(qAns, 2),
                        "q_communication", new QuestionAnswerValue(qAns, 2)
                ),
                now, 0.85, completion,
                isNewUser ? now.minusDays(1) : now.minusDays(30),
                true
        );
    }

    @Test
    void testFairAllocationStrictlyRespectsDailyExposureCapAndLowersGini() {
        // Đặt K = 3 gợi ý/người và giới hạn xuất hiện tối đa cap = 3 lần/ngày
        properties.getDaily().setPicksCount(3);
        properties.getDaily().setDailyExposureCap(3);

        Map<Long, UserMatchingSnapshot> pop = new LinkedHashMap<>();
        // Tạo 10 người dùng đều tương thích với nhau, trong đó User 1 và User 2 có điểm hồ sơ rất cao
        for (long i = 1; i <= 10; i++) {
            Map<String, String> interests = (i <= 2)
                    ? Map.of("coding", "Lập trình", "coffee", "Cà phê", "music", "Âm nhạc", "travel", "Du lịch")
                    : Map.of("coding", "Lập trình", "coffee", "Cà phê", "hobby" + i, "Sở thích " + i);
            pop.put(i, makeUser(i, RelationshipGoal.SERIOUS_DATING, interests, 4, (i <= 2) ? 1.0 : 0.6, false));
        }

        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop.values()), Map.of(), now);
        HardFilterContext hCtx = new HardFilterContext(pop.size(), Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        Map<Long, List<CandidateAllocation>> batch = allocator.allocateDailyBatch(pop, hCtx, sCtx, Map.of(), 100L);

        Map<Long, Integer> exposureCounts = new HashMap<>();
        for (Long uid : pop.keySet()) exposureCounts.put(uid, 0);

        for (Map.Entry<Long, List<CandidateAllocation>> e : batch.entrySet()) {
            assertTrue(e.getValue().size() <= 3, "Mỗi người nhận tối đa K=3 gợi ý");
            for (CandidateAllocation alloc : e.getValue()) {
                exposureCounts.merge(alloc.candidate().getUserId(), 1, Integer::sum);
            }
        }

        // Kiểm chứng không ai vượt quá cap = 3 lần xuất hiện/ngày
        for (Map.Entry<Long, Integer> exp : exposureCounts.entrySet()) {
            assertTrue(exp.getValue() <= 3,
                    "Ứng viên userId=" + exp.getKey() + " xuất hiện " + exp.getValue() + " lần, vượt quá cap=3!");
        }

        double giniCapped = MatchingMetricsService.computeGiniCoefficient(exposureCounts.values());
        double coverageCapped = MatchingMetricsService.computeCatalogCoverage(exposureCounts.values());
        assertEquals(0.0, giniCapped, 0.05, "Khi phân bổ đều với cap=3 cho 10 người (30 slot), hệ số Gini phải xấp xỉ 0");
        assertEquals(1.0, coverageCapped, 1e-6, "Độ phủ phải đạt 100% toàn bộ quần thể");
    }

    @Test
    void testMmrDiversificationPenalizesNearDuplicateCloneCandidate() {
        properties.getDaily().setPicksCount(2);
        properties.getDaily().setMmrLambda(0.65);

        // Người xem A thích nhóm Tech (coding, gaming, ai) và nhóm Arts (music, photography)
        UserMatchingSnapshot viewerA = makeUser(
                1L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "gaming", "Game", "ai", "AI", "music", "Âm nhạc", "photography", "Nhiếp ảnh"),
                4, 1.0, false
        );
        // Ứng viên B1 (2L): Nhóm Tech thuần (trùng 3 sở thích coding, gaming, ai -> điểm S(A,B) cao nhất)
        UserMatchingSnapshot candTech1 = makeUser(
                2L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "gaming", "Game", "ai", "AI"),
                4, 1.0, false
        );
        // Ứng viên B2 (3L): Bản sao gần như y hệt B1 (cũng trùng 3 sở thích coding, gaming, ai -> điểm gốc cao thứ 2)
        UserMatchingSnapshot candTechClone = makeUser(
                3L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "gaming", "Game", "ai", "AI"),
                4, 0.85, false
        );
        // Ứng viên B3 (4L): Nhóm Arts (trùng 2 sở thích music, photography -> điểm gốc thấp hơn B2 nhưng hoàn toàn khác biệt với B1)
        UserMatchingSnapshot candArtsDiverse = makeUser(
                4L, RelationshipGoal.SERIOUS_DATING,
                Map.of("music", "Âm nhạc", "photography", "Nhiếp ảnh"),
                4, 0.90, false
        );

        List<UserMatchingSnapshot> pop = List.of(viewerA, candTech1, candTechClone, candArtsDiverse);
        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop), Map.of(), now);
        HardFilterContext hCtx = new HardFilterContext(pop.size(), Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        double rawScoreB1 = priorScorer.scorePair(viewerA, candTech1, sCtx).scoreS();
        double rawScoreClone = priorScorer.scorePair(viewerA, candTechClone, sCtx).scoreS();
        double rawScoreDiverse = priorScorer.scorePair(viewerA, candArtsDiverse, sCtx).scoreS();
        assertTrue(rawScoreB1 > rawScoreClone && rawScoreClone > rawScoreDiverse,
                "Điểm gốc chưa có MMR phải thỏa B1 > B2 (Clone) > B3 (Diverse)");

        List<CandidateAllocation> picks = allocator.allocateForSingleUser(viewerA, pop, hCtx, sCtx, Map.of(), 42L);
        assertEquals(2, picks.size());
        assertEquals(2L, picks.get(0).candidate().getUserId(), "Vị trí #1 chọn ứng viên điểm cao nhất B1");
        assertEquals(4L, picks.get(1).candidate().getUserId(),
                "Vị trí #2 nhờ MMR phải chọn ứng viên đa dạng B3 (Arts) thay vì bản sao trùng lặp B2 (Tech clone)");
    }

    @Test
    void testExplorationSlotSamplesFromRank6To20ViaSoftmax() {
        properties.getDaily().setPicksCount(5);
        properties.getDaily().setDailyExposureCap(50);
        properties.getDaily().setExplorationRankMin(6);
        properties.getDaily().setExplorationRankMax(12);
        properties.getDaily().setExplorationTemperature(0.15);

        List<UserMatchingSnapshot> pop = new ArrayList<>();
        UserMatchingSnapshot viewer = makeUser(
                100L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "coffee", "Cà phê", "music", "Âm nhạc", "travel", "Du lịch"),
                4, 1.0, false
        );
        pop.add(viewer);

        // Tạo 12 ứng viên có điểm giảm dần nhẹ
        for (long id = 1; id <= 12; id++) {
            double completion = Math.max(0.2, 1.0 - (id * 0.05));
            pop.add(makeUser(
                    id, RelationshipGoal.SERIOUS_DATING,
                    Map.of("coding", "Lập trình", "tag" + id, "Tag " + id),
                    4, completion, false
            ));
        }

        ScoringContext sCtx = new ScoringContext(ScoringContext.computeIdfMap(pop), Map.of(), now);
        HardFilterContext hCtx = new HardFilterContext(pop.size(), Set.of(), Set.of(), Set.of(), Map.of(), Set.of(), Map.of(), now);

        List<CandidateAllocation> picks = allocator.allocateForSingleUser(viewer, pop, hCtx, sCtx, Map.of(), 999L);
        assertEquals(5, picks.size());

        long explorationCount = picks.stream().filter(CandidateAllocation::explorationSlot).count();
        assertEquals(1, explorationCount, "Khi có >= 6 ứng viên hợp lệ, đúng 1 trong 5 vị trí phải là Khe khám phá");

        CandidateAllocation expPick = picks.stream().filter(CandidateAllocation::explorationSlot).findFirst().orElseThrow();
        assertTrue(expPick.candidate().getUserId() >= 6L && expPick.candidate().getUserId() <= 12L,
                "Ứng viên ở Khe khám phá phải được lấy từ cửa sổ hạng 6..12");
        assertTrue(expPick.scoreResult().reasonsForA().stream().anyMatch(r -> "EXPLORATION_SLOT".equals(r.code())));
    }

    @Test
    void testGiniAndCoverageFormulas() {
        // Phân phối đều tuyệt đối [4, 4, 4, 4] -> Gini = 0.0, Coverage = 1.0
        assertEquals(0.0, MatchingMetricsService.computeGiniCoefficient(List.of(4, 4, 4, 4)), 1e-6);
        assertEquals(1.0, MatchingMetricsService.computeCatalogCoverage(List.of(4, 4, 4, 4)), 1e-6);

        // Phân phối tập trung hoàn toàn vào 1 người trong 4 người [0, 0, 0, 10] -> Gini = (2*4 - 4 - 1)*10 / (4*10) = 3/4 = 0.75, Coverage = 0.25
        assertEquals(0.75, MatchingMetricsService.computeGiniCoefficient(List.of(0, 0, 0, 10)), 1e-6);
        assertEquals(0.25, MatchingMetricsService.computeCatalogCoverage(List.of(0, 0, 0, 10)), 1e-6);
    }
}
