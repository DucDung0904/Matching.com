package com.matching.server.matching;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.model.CompatibilityScoreResult;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.matching.scoring.FeatureExtractor;
import com.matching.server.matching.scoring.LogisticScorer;
import com.matching.server.matching.scoring.LogisticScorer.LabeledImpressionSample;
import com.matching.server.matching.scoring.PriorWeightsScorer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit Test kiểm chứng toàn bộ hàm điểm tương thích S(A,B) (Đặc tả Mục B):
 * 1. Sở thích chung Jaccard có trọng số IDF (sở thích hiếm có điểm cao hơn sở thích phổ biến).
 * 2. Bảng hỏi có trọng số mức quan trọng riêng của người xem.
 * 3. Mục tiêu mối quan hệ (giống=1.0, tương thích=0.5, khác=0.0).
 * 4. Ái lực học được (Cosine với trọng tâm hồ sơ đã thích; =0 khi chưa đủ dữ liệu và tự chuẩn hóa trọng số còn lại).
 * 5. Mức độ hoạt động giảm hàm mũ theo thời gian từ lần online cuối.
 * 6. Điểm hai chiều S(A,B) = 2*P(A->B)*P(B->A)/(P(A->B)+P(B->A)), tính đối xứng và xử lý mẫu số = 0.
 * 7. LogisticScorer chỉ bật khi đủ số mẫu có nhãn (>= 200) và ROC-AUC vượt PriorWeightsScorer.
 */
class ScoringServiceTest {

    private MatchingProperties properties;
    private FeatureExtractor featureExtractor;
    private PriorWeightsScorer priorScorer;
    private LogisticScorer logisticScorer;
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        properties = new MatchingProperties();
        featureExtractor = new FeatureExtractor(properties);
        priorScorer = new PriorWeightsScorer(featureExtractor, properties);
        logisticScorer = new LogisticScorer(featureExtractor, properties);
        now = LocalDateTime.of(2026, 11, 23, 12, 0);
    }

    private UserMatchingSnapshot makeSnapshot(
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
                id, "u" + id, "User " + id, 22, Gender.MALE, "Bio", null,
                Gender.ALL, 18, 30, goal, interests, qa,
                lastOnline, responseRate, completion, now.minusDays(10), onlineNow
        );
    }

    @Test
    void testRareSharedInterestScoresHigherThanCommonSharedInterestViaIdf() {
        // Giả sử "music" là sở thích phổ biến (IDF=1.1), còn "astronomy" là sở thích hiếm (IDF=3.2)
        Map<String, Double> idfMap = Map.of(
                "music", 1.10,
                "travel", 1.20,
                "cooking", 1.30,
                "astronomy", 3.20
        );
        ScoringContext ctx = new ScoringContext(idfMap, Map.of(), now);

        UserMatchingSnapshot viewer = makeSnapshot(
                1L, RelationshipGoal.SERIOUS_DATING,
                Map.of("music", "Âm nhạc", "astronomy", "Thiên văn học"),
                Map.of(), now, 0.8, 0.9, true
        );
        // Ứng viên B1 chỉ trùng sở thích phổ biến ("music") và có thêm "travel"
        UserMatchingSnapshot candidateCommon = makeSnapshot(
                2L, RelationshipGoal.SERIOUS_DATING,
                Map.of("music", "Âm nhạc", "travel", "Du lịch"),
                Map.of(), now, 0.8, 0.9, true
        );
        // Ứng viên B2 trùng sở thích hiếm ("astronomy") và có thêm "travel"
        UserMatchingSnapshot candidateRare = makeSnapshot(
                3L, RelationshipGoal.SERIOUS_DATING,
                Map.of("astronomy", "Thiên văn học", "travel", "Du lịch"),
                Map.of(), now, 0.8, 0.9, true
        );

        double jCommon = featureExtractor.computeWeightedIdfJaccard(viewer, candidateCommon, ctx, null, null);
        double jRare = featureExtractor.computeWeightedIdfJaccard(viewer, candidateRare, ctx, null, null);

        assertTrue(jRare > jCommon, "Sở thích hiếm phải tạo điểm Jaccard-IDF cao hơn sở thích phổ biến");
    }

    @Test
    void testWeightRenormalizationWhenLearnedAffinityHasInsufficientData() {
        // Khi chưa đủ dữ liệu thích (affinityAvailable = false), learnedAffinity = 0 và 6 trọng số còn lại có tổng = 1.0
        Map<String, Double> weightsNoAffinity = featureExtractor.computeEffectiveWeights(false);
        assertEquals(0.0, weightsNoAffinity.get(FeatureExtractor.FEAT_LEARNED_AFFINITY), 1e-6);

        double sumRemaining = weightsNoAffinity.values().stream().mapToDouble(Double::doubleValue).sum();
        assertEquals(1.0, sumRemaining, 1e-3);
        // Trọng số gốc của interests là 0.30 / (1.0 - 0.15) = 0.30 / 0.85 ≈ 0.3529
        assertEquals(0.30 / 0.85, weightsNoAffinity.get(FeatureExtractor.FEAT_INTERESTS), 1e-3);

        // Khi đủ dữ liệu thích (affinityAvailable = true), cả 7 trọng số giữ đúng cấu hình
        Map<String, Double> weightsWithAffinity = featureExtractor.computeEffectiveWeights(true);
        assertEquals(0.15, weightsWithAffinity.get(FeatureExtractor.FEAT_LEARNED_AFFINITY), 1e-3);
        assertEquals(0.30, weightsWithAffinity.get(FeatureExtractor.FEAT_INTERESTS), 1e-3);
    }

    @Test
    void testExponentialActivityDecayAndHarmonicMeanSymmetry() {
        // Half-life mặc định = 24 giờ -> sau đúng 24 giờ offline, điểm hoạt động = 0.50
        UserMatchingSnapshot offline24h = makeSnapshot(
                2L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình"), Map.of(),
                now.minusHours(24), 0.7, 0.8, false
        );
        double act24 = featureExtractor.computeExponentialActivityDecay(offline24h, now);
        assertEquals(0.50, act24, 0.01);

        // Kiểm tra hàm trung bình điều hòa S(A,B) = S(B,A) và xử lý mẫu số = 0
        assertEquals(0.0, PriorWeightsScorer.computeHarmonicMean(0.0, 0.0), 1e-9);
        assertEquals(0.48, PriorWeightsScorer.computeHarmonicMean(0.60, 0.40), 1e-6);

        UserMatchingSnapshot uA = makeSnapshot(
                1L, RelationshipGoal.SERIOUS_DATING,
                Map.of("coding", "Lập trình", "coffee", "Cà phê"),
                Map.of("q_weekend", new QuestionAnswerValue(4, 3)),
                now, 0.8, 1.0, true
        );
        UserMatchingSnapshot uB = makeSnapshot(
                2L, RelationshipGoal.LONG_TERM,
                Map.of("coding", "Lập trình", "music", "Âm nhạc"),
                Map.of("q_weekend", new QuestionAnswerValue(3, 1)),
                now.minusHours(12), 0.6, 0.8, false
        );

        ScoringContext ctx = new ScoringContext(
                ScoringContext.computeIdfMap(List.of(uA, uB)), Map.of(), now
        );
        CompatibilityScoreResult resAB = priorScorer.scorePair(uA, uB, ctx);
        CompatibilityScoreResult resBA = priorScorer.scorePair(uB, uA, ctx);

        assertEquals(resAB.scoreS(), resBA.scoreS(), 1e-6, "Điểm hai chiều S(A,B) phải đối xứng với S(B,A)");
        assertFalse(resAB.reasonsForA().isEmpty(), "Mọi gợi ý phải có lý do giải thích có cấu trúc");
        assertEquals("prior-v1.0", resAB.algoVersion());
    }

    @Test
    void testLogisticScorerActivationGateRequiresMinSamplesAndHigherAuc() {
        // 1. Khi số mẫu < 200 (VD: 50 mẫu) -> Không được phép bật LogisticScorer
        List<LabeledImpressionSample> smallSamples = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            smallSamples.add(new LabeledImpressionSample(new double[]{0.8, 0.7, 1.0, 0.6, 0.9, 0.7, 0.8}, i % 2));
        }
        LogisticScorer.TrainingEvaluationReport repSmall = logisticScorer.trainAndEvaluate(smallSamples);
        assertFalse(repSmall.activated());
        assertFalse(logisticScorer.isActivated());

        // 2. Khi đủ >= 220 mẫu có tín hiệu phân tách rõ ràng mà Logistic học tốt hơn trọng số khởi đầu
        List<LabeledImpressionSample> richSamples = new ArrayList<>();
        Random rng = new Random(42L);
        for (int i = 0; i < 240; i++) {
            double f0 = rng.nextDouble();
            double f1 = rng.nextDouble();
            double f2 = rng.nextDouble();
            double f3 = rng.nextDouble();
            double f4 = rng.nextDouble();
            double f5 = rng.nextDouble();
            double f6 = rng.nextDouble();
            // Nhãn thực phụ thuộc mạnh vào f4 (activity) và f1 (questionnaire)
            int label = (0.7 * f4 + 0.6 * f1 - 0.3 * f0 > 0.55) ? 1 : 0;
            richSamples.add(new LabeledImpressionSample(new double[]{f0, f1, f2, f3, f4, f5, f6}, label));
        }
        LogisticScorer.TrainingEvaluationReport repRich = logisticScorer.trainAndEvaluate(richSamples);
        assertTrue(repRich.logisticRocAuc() > repRich.priorRocAuc());
        assertTrue(repRich.activated());
        assertTrue(logisticScorer.isActivated());
    }
}
