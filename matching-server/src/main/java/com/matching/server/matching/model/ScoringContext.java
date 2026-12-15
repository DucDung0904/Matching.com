package com.matching.server.matching.model;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Ngữ cảnh quần thể phục vụ một lượt chấm điểm:
 * - Bảng trọng số IDF của từng sở thích: IDF(t) = ln(1 + N / (df(t) + 1)) + 1.0
 * - Danh sách thứ tự mã sở thích chuẩn để dựng vector nhúng (Embedding Vector) tính Cosine Ái lực học được.
 * - Tập hồ sơ mà người dùng A đã từng Thích (L_A) để tính trọng tâm ái lực.
 */
public class ScoringContext {

    private final Map<String, Double> idfByInterestCode;
    private final List<String> orderedInterestVocabulary;
    private final Map<Long, List<UserMatchingSnapshot>> likedHistoryByUserId;
    private final LocalDateTime evaluationTime;

    public ScoringContext(
            Map<String, Double> idfByInterestCode,
            Map<Long, List<UserMatchingSnapshot>> likedHistoryByUserId,
            LocalDateTime evaluationTime
    ) {
        Map<String, Double> cleanIdf = new LinkedHashMap<>();
        if (idfByInterestCode != null) {
            idfByInterestCode.forEach((k, v) -> {
                if (k != null) {
                    cleanIdf.put(k.trim().toLowerCase(Locale.ROOT), v != null && v > 0 ? v : 1.0);
                }
            });
        }
        this.idfByInterestCode = Collections.unmodifiableMap(cleanIdf);
        List<String> vocab = new ArrayList<>(cleanIdf.keySet());
        Collections.sort(vocab);
        this.orderedInterestVocabulary = Collections.unmodifiableList(vocab);

        this.likedHistoryByUserId = likedHistoryByUserId != null
                ? Collections.unmodifiableMap(new HashMap<>(likedHistoryByUserId))
                : Collections.emptyMap();
        this.evaluationTime = evaluationTime != null ? evaluationTime : LocalDateTime.now();
    }

    /**
     * Tính bảng trọng số IDF từ danh sách snapshot của toàn bộ quần thể người dùng.
     * Công thức: IDF(t) = ln(1 + N / (df(t) + 1)) + 1.0
     * -> Sở thích hiếm (df nhỏ) có trọng số IDF lớn hơn sở thích phổ biến.
     */
    public static Map<String, Double> computeIdfMap(Collection<UserMatchingSnapshot> population) {
        int n = Math.max(1, population != null ? population.size() : 1);
        Map<String, Integer> dfMap = new HashMap<>();
        if (population != null) {
            for (UserMatchingSnapshot user : population) {
                for (String code : user.getInterestCodes()) {
                    dfMap.merge(code.toLowerCase(Locale.ROOT), 1, Integer::sum);
                }
            }
        }
        Map<String, Double> idfMap = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : dfMap.entrySet()) {
            double idf = Math.log(1.0 + ((double) n / (e.getValue() + 1.0))) + 1.0;
            idfMap.put(e.getKey(), idf);
        }
        return idfMap;
    }

    public double getIdf(String interestCode) {
        if (interestCode == null) return 1.0;
        return idfByInterestCode.getOrDefault(interestCode.trim().toLowerCase(Locale.ROOT), 1.5);
    }

    public Map<String, Double> getIdfByInterestCode() { return idfByInterestCode; }
    public List<String> getOrderedInterestVocabulary() { return orderedInterestVocabulary; }

    public List<UserMatchingSnapshot> getLikedProfiles(Long userId) {
        return likedHistoryByUserId.getOrDefault(userId, Collections.emptyList());
    }

    public LocalDateTime getEvaluationTime() { return evaluationTime; }
}
