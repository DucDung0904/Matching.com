package com.matching.server.matching.scoring;

import com.matching.server.config.MatchingProperties;
import com.matching.server.entity.RelationshipGoal;
import com.matching.server.matching.model.MatchReasonDto;
import com.matching.server.matching.model.ScoringContext;
import com.matching.server.matching.model.UserMatchingSnapshot;
import com.matching.server.matching.model.UserMatchingSnapshot.QuestionAnswerValue;
import com.matching.server.service.ProfileExtendedService;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Bộ trích xuất 7 đặc trưng chuẩn hóa [0..1] và sinh lý do giải thích có cấu trúc cho cặp (Viewer A -> Candidate B).
 *
 * 7 Đặc trưng theo Đặc tả Mục B:
 * 1. interests        (w=0.30): Jaccard có trọng số IDF (sở thích hiếm nặng hơn)
 * 2. questionnaire    (w=0.20): Độ giống câu trả lời bảng hỏi có trọng số quan trọng riêng của A
 * 3. relationshipGoal (w=0.15): Mục tiêu mối quan hệ (giống=1.0, tương thích=0.5, khác=0.0)
 * 4. learnedAffinity  (w=0.15): Cosine giữa B và trọng tâm các hồ sơ A từng thích (=0 khi chưa đủ dữ liệu, tự chuẩn hóa trọng số còn lại)
 * 5. activity         (w=0.10): Giảm theo hàm mũ theo thời gian từ lần online cuối của B
 * 6. responseRate     (w=0.05): Tỉ lệ B phản hồi tương tác/tin nhắn
 * 7. profileCompletion(w=0.05): Độ hoàn thiện hồ sơ của B
 */
@Component
public class FeatureExtractor {

    public static final String FEAT_INTERESTS = "interests";
    public static final String FEAT_QUESTIONNAIRE = "questionnaire";
    public static final String FEAT_RELATIONSHIP_GOAL = "relationshipGoal";
    public static final String FEAT_LEARNED_AFFINITY = "learnedAffinity";
    public static final String FEAT_ACTIVITY = "activity";
    public static final String FEAT_RESPONSE_RATE = "responseRate";
    public static final String FEAT_PROFILE_COMPLETION = "profileCompletion";

    private static final List<String> CANONICAL_QUESTION_CODES = ProfileExtendedService.CANONICAL_QUESTIONS.stream()
            .map(ProfileExtendedService.CANONICAL_QUESTIONS.get(0).getClass()::cast)
            .map(com.matching.server.dto.ExtendedProfileDtos.QuestionDefinitionDto::code)
            .toList();

    private final MatchingProperties properties;

    public FeatureExtractor(MatchingProperties properties) {
        this.properties = properties;
    }

    public record DirectionalFeatures(
            Map<String, Double> features,
            Map<String, Double> effectiveWeights,
            boolean affinityAvailable,
            List<String> sharedInterestCodes,
            List<String> sharedInterestNamesVi,
            List<MatchReasonDto> reasons
    ) {}

    public DirectionalFeatures extractDirectional(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB,
            ScoringContext context
    ) {
        // 1. Sở thích chung: Jaccard có trọng số IDF
        List<String> sharedCodes = new ArrayList<>();
        List<String> sharedNamesVi = new ArrayList<>();
        double fInterests = computeWeightedIdfJaccard(viewerA, candidateB, context, sharedCodes, sharedNamesVi);

        // 2. Bảng hỏi: độ giống câu trả lời theo trọng số quan trọng của A
        double fQuestionnaire = computeWeightedQuestionnaireSimilarity(viewerA, candidateB);

        // 3. Mục tiêu mối quan hệ: giống=1.0, tương thích=0.5, khác=0.0
        double fGoal = viewerA.getRelationshipGoal().compatibilityWith(candidateB.getRelationshipGoal());

        // 4. Ái lực học được (Learned Affinity): Cosine với trọng tâm hồ sơ A từng thích
        List<UserMatchingSnapshot> likedByA = context.getLikedProfiles(viewerA.getUserId());
        int minLiked = Math.max(1, properties.getScoring().getMinLikedForAffinity());
        boolean hasAffinity = likedByA != null && likedByA.size() >= minLiked;
        double fAffinity = hasAffinity ? computeLearnedAffinityCosine(likedByA, candidateB, context) : 0.0;

        // 5. Mức độ hoạt động của B (Hàm mũ giảm theo thời gian từ lần online cuối)
        double fActivity = computeExponentialActivityDecay(candidateB, context.getEvaluationTime());

        // 6. Khả năng phản hồi của B
        double fResponse = clamp01(candidateB.getResponseRate());

        // 7. Độ hoàn thiện hồ sơ của B
        double fCompletion = clamp01(candidateB.getProfileCompletion());

        Map<String, Double> features = new LinkedHashMap<>();
        features.put(FEAT_INTERESTS, round4(fInterests));
        features.put(FEAT_QUESTIONNAIRE, round4(fQuestionnaire));
        features.put(FEAT_RELATIONSHIP_GOAL, round4(fGoal));
        features.put(FEAT_LEARNED_AFFINITY, round4(fAffinity));
        features.put(FEAT_ACTIVITY, round4(fActivity));
        features.put(FEAT_RESPONSE_RATE, round4(fResponse));
        features.put(FEAT_PROFILE_COMPLETION, round4(fCompletion));

        Map<String, Double> effectiveWeights = computeEffectiveWeights(hasAffinity);
        List<MatchReasonDto> reasons = buildExplainableReasons(
                viewerA, candidateB, features, effectiveWeights, sharedNamesVi, hasAffinity
        );

        return new DirectionalFeatures(
                Collections.unmodifiableMap(features),
                Collections.unmodifiableMap(effectiveWeights),
                hasAffinity,
                Collections.unmodifiableList(sharedCodes),
                Collections.unmodifiableList(sharedNamesVi),
                Collections.unmodifiableList(reasons)
        );
    }

    /**
     * Tính trọng số thực tế (tự động chuẩn hóa lại các trọng số còn lại khi chưa đủ dữ liệu Ái lực học được).
     */
    public Map<String, Double> computeEffectiveWeights(boolean affinityAvailable) {
        MatchingProperties.Weights w = properties.getWeights();
        Map<String, Double> raw = new LinkedHashMap<>();
        raw.put(FEAT_INTERESTS, Math.max(0.0, w.getInterests()));
        raw.put(FEAT_QUESTIONNAIRE, Math.max(0.0, w.getQuestionnaire()));
        raw.put(FEAT_RELATIONSHIP_GOAL, Math.max(0.0, w.getRelationshipGoal()));
        raw.put(FEAT_LEARNED_AFFINITY, affinityAvailable ? Math.max(0.0, w.getLearnedAffinity()) : 0.0);
        raw.put(FEAT_ACTIVITY, Math.max(0.0, w.getActivity()));
        raw.put(FEAT_RESPONSE_RATE, Math.max(0.0, w.getResponseRate()));
        raw.put(FEAT_PROFILE_COMPLETION, Math.max(0.0, w.getProfileCompletion()));

        double sum = raw.values().stream().mapToDouble(Double::doubleValue).sum();
        Map<String, Double> normalized = new LinkedHashMap<>();
        if (sum <= 1e-9) {
            double uniform = 1.0 / (affinityAvailable ? 7.0 : 6.0);
            for (String k : raw.keySet()) {
                normalized.put(k, (!affinityAvailable && FEAT_LEARNED_AFFINITY.equals(k)) ? 0.0 : round4(uniform));
            }
            return normalized;
        }

        for (Map.Entry<String, Double> e : raw.entrySet()) {
            normalized.put(e.getKey(), round4(e.getValue() / sum));
        }
        return normalized;
    }

    /**
     * Đặc trưng 1: Jaccard có trọng số IDF trên tập sở thích của A và B.
     * J_IDF(A,B) = (Σ_{t ∈ A ∩ B} IDF(t)) / (Σ_{t ∈ A ∪ B} IDF(t))
     */
    public double computeWeightedIdfJaccard(
            UserMatchingSnapshot userA,
            UserMatchingSnapshot userB,
            ScoringContext context,
            List<String> outSharedCodes,
            List<String> outSharedNamesVi
    ) {
        Set<String> setA = userA.getInterestCodes();
        Set<String> setB = userB.getInterestCodes();
        if (setA.isEmpty() && setB.isEmpty()) {
            return 0.0;
        }

        Set<String> union = new LinkedHashSet<>(setA);
        union.addAll(setB);

        // Sắp xếp sở thích chung theo IDF giảm dần để sở thích hiếm đứng đầu trong lý do hiển thị
        List<String> intersection = new ArrayList<>();
        for (String code : setA) {
            if (setB.contains(code)) {
                intersection.add(code);
            }
        }
        intersection.sort(Comparator.comparingDouble((String c) -> context.getIdf(c)).reversed());

        double interWeight = 0.0;
        double unionWeight = 0.0;
        for (String code : union) {
            double idf = context.getIdf(code);
            unionWeight += idf;
            if (setA.contains(code) && setB.contains(code)) {
                interWeight += idf;
            }
        }

        for (String code : intersection) {
            if (outSharedCodes != null) outSharedCodes.add(code);
            if (outSharedNamesVi != null) {
                String vi = userA.getInterestNamesViByCode().getOrDefault(
                        code,
                        userB.getInterestNamesViByCode().getOrDefault(code, code)
                );
                outSharedNamesVi.add(vi);
            }
        }

        if (unionWeight <= 1e-9) return 0.0;
        return clamp01(interWeight / unionWeight);
    }

    /**
     * Đặc trưng 2: Độ giống câu trả lời bảng hỏi (1..5), mỗi câu nhân với mức quan trọng của A (1..3).
     */
    public double computeWeightedQuestionnaireSimilarity(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB
    ) {
        Map<String, QuestionAnswerValue> ansA = viewerA.getQuestionnaireAnswers();
        Map<String, QuestionAnswerValue> ansB = candidateB.getQuestionnaireAnswers();
        if (ansA.isEmpty() || ansB.isEmpty()) {
            return 0.50; // Giá trị trung lập khi một trong hai bên chưa điền bảng hỏi
        }

        double weightedSum = 0.0;
        double totalWeight = 0.0;

        for (Map.Entry<String, QuestionAnswerValue> entry : ansA.entrySet()) {
            QuestionAnswerValue qaB = ansB.get(entry.getKey());
            if (qaB == null) continue;

            int vA = Math.max(1, Math.min(5, entry.getValue().answerValue()));
            int vB = Math.max(1, Math.min(5, qaB.answerValue()));
            int impA = Math.max(1, Math.min(3, entry.getValue().importanceWeight()));

            double similarity = 1.0 - (Math.abs(vA - vB) / 4.0);
            weightedSum += impA * similarity;
            totalWeight += impA;
        }

        if (totalWeight <= 1e-9) {
            return 0.50;
        }
        return clamp01(weightedSum / totalWeight);
    }

    /**
     * Đặc trưng 4: Ái lực học được (Cosine Similarity giữa vector đặc trưng của B và trọng tâm các hồ sơ A từng thích).
     */
    public double computeLearnedAffinityCosine(
            List<UserMatchingSnapshot> likedByA,
            UserMatchingSnapshot candidateB,
            ScoringContext context
    ) {
        if (likedByA == null || likedByA.isEmpty()) return 0.0;

        double[] vecB = buildProfileEmbeddingVector(candidateB, context);
        int dim = vecB.length;
        double[] centroid = new double[dim];

        for (UserMatchingSnapshot liked : likedByA) {
            double[] v = buildProfileEmbeddingVector(liked, context);
            for (int i = 0; i < dim; i++) {
                centroid[i] += v[i];
            }
        }
        for (int i = 0; i < dim; i++) {
            centroid[i] /= likedByA.size();
        }

        return clamp01(cosineSimilarity(centroid, vecB));
    }

    /**
     * Dựng vector nhúng không âm cho một hồ sơ:
     * [Sở thích có trọng số sqrt(IDF) | 5 câu trả lời bảng hỏi chuẩn hóa (v-1)/4 | One-hot RelationshipGoal]
     */
    public double[] buildProfileEmbeddingVector(UserMatchingSnapshot profile, ScoringContext context) {
        List<String> vocab = context.getOrderedInterestVocabulary();
        RelationshipGoal[] goals = RelationshipGoal.values();
        int dim = vocab.size() + CANONICAL_QUESTION_CODES.size() + goals.length;
        double[] vec = new double[dim];

        int idx = 0;
        for (String interestCode : vocab) {
            if (profile.getInterestCodes().contains(interestCode)) {
                vec[idx] = Math.sqrt(context.getIdf(interestCode));
            }
            idx++;
        }

        for (String qCode : CANONICAL_QUESTION_CODES) {
            QuestionAnswerValue ans = profile.getQuestionnaireAnswers().get(qCode);
            vec[idx++] = ans != null ? ((Math.max(1, Math.min(5, ans.answerValue())) - 1.0) / 4.0) : 0.5;
        }

        for (RelationshipGoal g : goals) {
            vec[idx++] = (profile.getRelationshipGoal() == g) ? 1.0 : 0.0;
        }
        return vec;
    }

    /**
     * Độ tương đồng giữa 2 ứng viên B1 và B2 (dùng cho cả MMR Diversification ở Bước 4).
     */
    public double computeCandidateSimilarity(
            UserMatchingSnapshot candidate1,
            UserMatchingSnapshot candidate2,
            ScoringContext context
    ) {
        double[] v1 = buildProfileEmbeddingVector(candidate1, context);
        double[] v2 = buildProfileEmbeddingVector(candidate2, context);
        return clamp01(cosineSimilarity(v1, v2));
    }

    public static double cosineSimilarity(double[] a, double[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return 0.0;
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA <= 1e-12 || normB <= 1e-12) return 0.0;
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    /**
     * Đặc trưng 5: Mức độ hoạt động giảm theo hàm mũ từ lần online cuối:
     * f_activity(B) = exp(-ln(2) * hoursSinceLastOnline / halfLifeHours)
     */
    public double computeExponentialActivityDecay(UserMatchingSnapshot candidateB, LocalDateTime referenceTime) {
        if (candidateB.isOnlineNow()) {
            return 1.0;
        }
        LocalDateTime lastOnline = candidateB.getLastOnlineAt();
        if (lastOnline == null || referenceTime == null || !lastOnline.isBefore(referenceTime)) {
            return 1.0;
        }
        double minutesElapsed = Math.max(0.0, Duration.between(lastOnline, referenceTime).toMinutes());
        double hoursElapsed = minutesElapsed / 60.0;
        double halfLife = Math.max(0.5, properties.getScoring().getActivityHalfLifeHours());
        double lambda = Math.log(2.0) / halfLife;
        return clamp01(Math.exp(-lambda * hoursElapsed));
    }

    private List<MatchReasonDto> buildExplainableReasons(
            UserMatchingSnapshot viewerA,
            UserMatchingSnapshot candidateB,
            Map<String, Double> features,
            Map<String, Double> weights,
            List<String> sharedNamesVi,
            boolean hasAffinity
    ) {
        List<MatchReasonDto> reasons = new ArrayList<>();

        if (!sharedNamesVi.isEmpty()) {
            List<String> topInterests = sharedNamesVi.subList(0, Math.min(3, sharedNamesVi.size()));
            double contrib = round4(features.get(FEAT_INTERESTS) * weights.get(FEAT_INTERESTS));
            reasons.add(new MatchReasonDto(
                    "SHARED_INTERESTS",
                    "Cùng yêu thích: " + String.join(", ", topInterests),
                    contrib
            ));
        }

        double goalScore = features.get(FEAT_RELATIONSHIP_GOAL);
        if (goalScore >= 0.99) {
            reasons.add(new MatchReasonDto(
                    "RELATIONSHIP_GOAL",
                    "Cùng mục tiêu: " + candidateB.getRelationshipGoal().getLabelVi(),
                    round4(goalScore * weights.get(FEAT_RELATIONSHIP_GOAL))
            ));
        } else if (goalScore >= 0.49) {
            reasons.add(new MatchReasonDto(
                    "RELATIONSHIP_GOAL",
                    "Mục tiêu tương thích: " + candidateB.getRelationshipGoal().getLabelVi(),
                    round4(goalScore * weights.get(FEAT_RELATIONSHIP_GOAL))
            ));
        }

        double qScore = features.get(FEAT_QUESTIONNAIRE);
        if (qScore >= 0.70 && !viewerA.getQuestionnaireAnswers().isEmpty() && !candidateB.getQuestionnaireAnswers().isEmpty()) {
            int pct = (int) Math.round(qScore * 100);
            reasons.add(new MatchReasonDto(
                    "QUESTIONNAIRE_SYNC",
                    "Đồng điệu " + pct + "% về lối sống & phong cách giao tiếp",
                    round4(qScore * weights.get(FEAT_QUESTIONNAIRE))
            ));
        }

        if (hasAffinity && features.get(FEAT_LEARNED_AFFINITY) >= 0.65) {
            reasons.add(new MatchReasonDto(
                    "LEARNED_AFFINITY",
                    "Phù hợp cao với gu hồ sơ bạn từng yêu thích",
                    round4(features.get(FEAT_LEARNED_AFFINITY) * weights.get(FEAT_LEARNED_AFFINITY))
            ));
        }

        if (candidateB.isOnlineNow()) {
            reasons.add(new MatchReasonDto(
                    "ACTIVE_ONLINE",
                    "Đang trực tuyến trên mạng LAN",
                    round4(features.get(FEAT_ACTIVITY) * weights.get(FEAT_ACTIVITY))
            ));
        } else if (features.get(FEAT_ACTIVITY) >= 0.80) {
            reasons.add(new MatchReasonDto(
                    "RECENTLY_ACTIVE",
                    "Hoạt động tích cực gần đây",
                    round4(features.get(FEAT_ACTIVITY) * weights.get(FEAT_ACTIVITY))
            ));
        }

        reasons.sort(Comparator.comparingDouble(MatchReasonDto::contribution).reversed());
        if (reasons.isEmpty()) {
            reasons.add(new MatchReasonDto(
                    "COMPATIBLE_DEMOGRAPHICS",
                    "Phù hợp độ tuổi & tiêu chí tìm kiếm hai chiều",
                    0.10
            ));
        }
        return reasons;
    }

    public static double clamp01(double val) {
        if (Double.isNaN(val) || Double.isInfinite(val)) return 0.0;
        return Math.max(0.0, Math.min(1.0, val));
    }

    public static double round4(double val) {
        return Math.round(val * 10000.0) / 10000.0;
    }
}
