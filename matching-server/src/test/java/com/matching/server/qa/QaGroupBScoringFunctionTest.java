package com.matching.server.qa;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.model.CompatibilityScoreResult;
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
 * NHÓM KIỂM THỬ B: HÀM ĐIỂM TƯƠNG THÍCH S(A,B) & 7 ĐẶC TRƯNG TÍNH TAY
 */
class QaGroupBScoringFunctionTest {

    private MatchingProperties props;
    private FeatureExtractor extractor;
    private PriorWeightsScorer scorer;
    private LocalDateTime refTime;

    @BeforeEach
    void setUp() {
        props = new MatchingProperties();
        extractor = new FeatureExtractor(props);
        scorer = new PriorWeightsScorer(extractor, props);
        refTime = LocalDateTime.of(2026, 11, 26, 12, 0, 0);
    }

    private UserMatchingSnapshot snap(
            Long id,
            RelationshipGoal goal,
            Map<String, String> interests,
            Map<String, QuestionAnswerValue> qa,
            LocalDateTime lastOnline,
            double responseRate,
            double completion,
            boolean onlineNow
    ) {
        return new UserMatchingSnapshot(
                id, "sb" + id, "SB " + id, 22, Gender.MALE, "Bio", null,
                Gender.ALL, 18, 35, goal, interests, qa,
                lastOnline, responseRate, completion, refTime.minusDays(10), onlineNow
        );
    }

    @Test
    void testHandCalculatedHarmonicMeanAndEverySingleFeature() {
        // 1. Công thức đặc tả ví dụ: P(A->B)=0.64, P(B->A)=0.50 -> S = 2*0.64*0.50 / (0.64+0.50) = 0.5614
        double sSpec = PriorWeightsScorer.computeHarmonicMean(0.64, 0.50);
        assertEquals(0.5614, sSpec, 0.0005, "S(0.64, 0.50) phải xấp xỉ 0.5614");
        assertEquals(0.0, PriorWeightsScorer.computeHarmonicMean(0.0, 0.0), 1e-9);
        // Phạt mạnh lệch một phía: P(A->B)=0.96, P(B->A)=0.04 -> S = 0.0768 (thay vì trung bình cộng 0.50)
        assertEquals(0.0768, PriorWeightsScorer.computeHarmonicMean(0.96, 0.04), 1e-4);

        // 2. Tính tay từng đặc trưng
        Map<String, Double> idfMap = Map.of("rare", 3.0, "common", 1.0, "other", 2.0);
        UserMatchingSnapshot a = snap(1L, RelationshipGoal.SERIOUS_DATING,
                Map.of("rare", "Hiếm", "common", "Phổ biến"),
                Map.of(
                        "q_weekend", new QuestionAnswerValue(1, 3),     // diff=0 -> sim=1.0, weight=3
                        "q_communication", new QuestionAnswerValue(5, 1) // diff=4 -> sim=0.0, weight=1
                ),
                refTime, 0.80, 0.90, true);
        UserMatchingSnapshot b = snap(2L, RelationshipGoal.LONG_TERM,
                Map.of("rare", "Hiếm", "other", "Khác"),
                Map.of(
                        "q_weekend", new QuestionAnswerValue(1, 2),
                        "q_communication", new QuestionAnswerValue(1, 2)
                ),
                refTime.minusHours(48), 0.72, 0.60, false);

        ScoringContext ctx = new ScoringContext(idfMap, Map.of(), refTime);
        CompatibilityScoreResult res = scorer.scorePair(a, b, ctx);
        Map<String, Double> fAB = res.featuresAToB();

        // f_interests: intersection={rare(3.0)}, union={rare(3.0), common(1.0), other(2.0)} -> 3.0 / 6.0 = 0.5000
        assertEquals(0.5000, fAB.get(FeatureExtractor.FEAT_INTERESTS), 1e-4);
        // f_questionnaire (A->B): (3*1.0 + 1*0.0) / (3+1) = 0.7500
        assertEquals(0.7500, fAB.get(FeatureExtractor.FEAT_QUESTIONNAIRE), 1e-4);
        // f_questionnaire (B->A): (2*1.0 + 2*0.0) / 4 = 0.5000 (chênh lệch đối xứng theo trọng số từng người)
        assertEquals(0.5000, res.featuresBToA().get(FeatureExtractor.FEAT_QUESTIONNAIRE), 1e-4);
        // f_goal: SERIOUS_DATING vs LONG_TERM -> 0.5000
        assertEquals(0.5000, fAB.get(FeatureExtractor.FEAT_RELATIONSHIP_GOAL), 1e-4);
        // f_affinity: 0 lượt thích < 2 -> 0.0
        assertEquals(0.0000, fAB.get(FeatureExtractor.FEAT_LEARNED_AFFINITY), 1e-4);
        // f_activity: offline 48h với half-life=24h -> 2^-2 = 0.2500
        assertEquals(0.2500, fAB.get(FeatureExtractor.FEAT_ACTIVITY), 1e-4);
        assertEquals(0.7200, fAB.get(FeatureExtractor.FEAT_RESPONSE_RATE), 1e-4);
        assertEquals(0.6000, fAB.get(FeatureExtractor.FEAT_PROFILE_COMPLETION), 1e-4);

        // Kiểm tra tính tay P(A->B) khi chuẩn hóa lại trọng số lúc thiếu learnedAffinity (tổng 6 trọng số = 0.85):
        double expectedPAB = ((0.30 * 0.50) + (0.20 * 0.75) + (0.15 * 0.50) + (0.10 * 0.25) + (0.05 * 0.72) + (0.05 * 0.60)) / 0.85;
        assertEquals(expectedPAB, res.pAToB(), 0.001);
        double expectedS = (2.0 * res.pAToB() * res.pBToA()) / (res.pAToB() + res.pBToA());
        assertEquals(expectedS, res.scoreS(), 0.001);
    }

    @Test
    void testMissingDataColdStartAndWeightRenormalization() {
        UserMatchingSnapshot emptyViewer = snap(1L, RelationshipGoal.CASUAL, Map.of(), Map.of(), refTime, 0.5, 0.2, true);
        UserMatchingSnapshot emptyCand = snap(2L, RelationshipGoal.CASUAL, Map.of(), Map.of(), refTime, 0.5, 0.2, true);
        UserMatchingSnapshot liked1 = snap(3L, RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Lập trình"), Map.of(), refTime, 0.5, 0.5, true);

        // Chỉ có 1 liked (< minLiked=2) -> phải chuẩn hóa lại các trọng số còn lại
        ScoringContext ctx1Like = new ScoringContext(Map.of("coding", 2.0), Map.of(1L, List.of(liked1)), refTime);
        CompatibilityScoreResult resCold = scorer.scorePair(emptyViewer, emptyCand, ctx1Like);
        assertEquals(0.0, resCold.featuresAToB().get(FeatureExtractor.FEAT_INTERESTS), 1e-6);
        assertEquals(0.5, resCold.featuresAToB().get(FeatureExtractor.FEAT_QUESTIONNAIRE), 1e-6);
        assertEquals(0.0, resCold.featuresAToB().get(FeatureExtractor.FEAT_LEARNED_AFFINITY), 1e-6);
        assertEquals(0.0, resCold.effectiveWeightsAToB().get(FeatureExtractor.FEAT_LEARNED_AFFINITY), 1e-6);
        double wSumCold = resCold.effectiveWeightsAToB().values().stream().mapToDouble(Double::doubleValue).sum();
        assertEquals(1.0, wSumCold, 1e-3, "Tổng trọng số chuẩn hóa khi thiếu ái lực học được phải bằng 1.0");

        // Khi có >= 2 liked -> kích hoạt learnedAffinity và tổng 7 trọng số = 1.0
        UserMatchingSnapshot liked2 = snap(4L, RelationshipGoal.CASUAL, Map.of(), Map.of(), refTime, 0.5, 0.5, true);
        ScoringContext ctx2Likes = new ScoringContext(Map.of("coding", 2.0), Map.of(1L, List.of(liked1, liked2)), refTime);
        CompatibilityScoreResult resWarm = scorer.scorePair(emptyViewer, emptyCand, ctx2Likes);
        assertTrue(resWarm.effectiveWeightsAToB().get(FeatureExtractor.FEAT_LEARNED_AFFINITY) > 0.14);
        double wSumWarm = resWarm.effectiveWeightsAToB().values().stream().mapToDouble(Double::doubleValue).sum();
        assertEquals(1.0, wSumWarm, 1e-3);
    }

    @Test
    void testPropertiesChangeChangesScoresWithoutHardcoding() {
        UserMatchingSnapshot a = snap(1L, RelationshipGoal.SERIOUS_DATING, Map.of("coding", "Code"), Map.of(), refTime, 0.2, 0.2, true);
        UserMatchingSnapshot b = snap(2L, RelationshipGoal.CASUAL, Map.of("coding", "Code"), Map.of(), refTime, 0.2, 0.2, true);
        ScoringContext ctx = new ScoringContext(Map.of("coding", 2.0), Map.of(), refTime);

        double sDefault = scorer.scorePair(a, b, ctx).scoreS();

        MatchingProperties customProps = new MatchingProperties();
        customProps.getWeights().setInterests(0.80);
        customProps.getWeights().setRelationshipGoal(0.01);
        FeatureExtractor customExt = new FeatureExtractor(customProps);
        PriorWeightsScorer customScorer = new PriorWeightsScorer(customExt, customProps);
        double sInterestsHeavy = customScorer.scorePair(a, b, ctx).scoreS();
        // (0.80*1 + 0.20*0.5 + 0.01*0 + 0.10*1 + 0.05*0.2 + 0.05*0.2) / 1.21 = 1.02 / 1.21 = 0.8430
        assertEquals(0.8430, sInterestsHeavy, 0.002,
                "Đổi cấu hình trọng số phải phản ánh đúng công thức chuẩn hóa mới (0.8430 vs 0.6118 mặc định)");
        assertTrue(sInterestsHeavy > sDefault + 0.20);
    }

    @Test
    void testSymmetryRangeAndMonotonicityOver1000RandomPairs() {
        Random rng = new Random(123456L);
        List<UserMatchingSnapshot> pool = new ArrayList<>();
        String[] tags = {"coding", "music", "travel", "cats", "yoga", "art", "coffee", "books"};
        RelationshipGoal[] goals = RelationshipGoal.values();

        for (long i = 1; i <= 50; i++) {
            Map<String, String> ints = new LinkedHashMap<>();
            for (String t : tags) {
                if (rng.nextDouble() < 0.4) ints.put(t, t);
            }
            Map<String, QuestionAnswerValue> qa = new LinkedHashMap<>();
            qa.put("q_weekend", new QuestionAnswerValue(1 + rng.nextInt(5), 1 + rng.nextInt(3)));
            pool.add(snap(i, goals[rng.nextInt(goals.length)], ints, qa,
                    refTime.minusHours(rng.nextInt(96)), rng.nextDouble(), rng.nextDouble(), rng.nextBoolean()));
        }

        ScoringContext ctx = new ScoringContext(ScoringContext.computeIdfMap(pool), Map.of(), refTime);
        int checked = 0;
        for (int i = 0; i < 40; i++) {
            for (int j = i + 1; j < 50 && checked < 1000; j++) {
                CompatibilityScoreResult ab = scorer.scorePair(pool.get(i), pool.get(j), ctx);
                CompatibilityScoreResult ba = scorer.scorePair(pool.get(j), pool.get(i), ctx);
                assertFalse(Double.isNaN(ab.scoreS()));
                assertTrue(ab.scoreS() >= 0.0 && ab.scoreS() <= 1.0);
                assertEquals(ab.scoreS(), ba.scoreS(), 1e-6, "S(A,B) phải bằng S(B,A)");
                checked++;
            }
        }
        assertEquals(1000, checked);

        // Tính đơn điệu: thêm 1 sở thích chung vào A và B thì f_interests tăng
        UserMatchingSnapshot x = snap(91L, RelationshipGoal.SERIOUS_DATING, Map.of("music", "Music", "travel", "Travel"), Map.of(), refTime, 0.8, 0.8, true);
        UserMatchingSnapshot yBefore = snap(92L, RelationshipGoal.SERIOUS_DATING, Map.of("music", "Music", "coffee", "Coffee"), Map.of(), refTime, 0.8, 0.8, true);
        UserMatchingSnapshot yAfter = snap(92L, RelationshipGoal.SERIOUS_DATING, Map.of("music", "Music", "travel", "Travel", "coffee", "Coffee"), Map.of(), refTime, 0.8, 0.8, true);
        ScoringContext monoCtx = new ScoringContext(Map.of("music", 1.2, "travel", 2.5, "coffee", 1.4), Map.of(), refTime);

        double sBefore = scorer.scorePair(x, yBefore, monoCtx).scoreS();
        double sAfter = scorer.scorePair(x, yAfter, monoCtx).scoreS();
        assertTrue(sAfter > sBefore, "Thêm sở thích chung phải làm điểm tăng đơn điệu");
    }
}
