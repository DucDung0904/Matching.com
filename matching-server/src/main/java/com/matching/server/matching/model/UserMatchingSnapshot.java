package com.matching.server.matching.model;

import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;

import java.time.LocalDateTime;
import java.util.*;

/**
 * Bản chụp bất biến (Immutable Snapshot) toàn bộ thuộc tính của một người dùng
 * phục vụ bộ Lọc cứng 2 chiều (HardFilterService) và hàm chấm điểm S(A,B) (ScoringService).
 */
public class UserMatchingSnapshot {

    public record QuestionAnswerValue(int answerValue, int importanceWeight) {}

    private final Long userId;
    private final String username;
    private final String displayName;
    private final int age;
    private final Gender gender;
    private final String bio;
    private final String avatarUrl;
    private final List<String> photoUrls;

    // Tùy chọn tìm kiếm 2 chiều
    private final Gender preferredGender;
    private final int minAge;
    private final int maxAge;
    private final RelationshipGoal relationshipGoal;

    // Sở thích chuẩn hóa (code -> tên tiếng Việt)
    private final Set<String> interestCodes;
    private final Map<String, String> interestNamesViByCode;

    // Bảng hỏi (questionCode -> (answerValue 1..5, importanceWeight 1..3))
    private final Map<String, QuestionAnswerValue> questionnaireAnswers;

    // Thống kê hoạt động & hiện diện
    private final LocalDateTime lastOnlineAt;
    private final double responseRate;
    private final double profileCompletion;
    private final LocalDateTime userCreatedAt;
    private final boolean onlineNow;

    public UserMatchingSnapshot(
            Long userId,
            String username,
            String displayName,
            int age,
            Gender gender,
            String bio,
            String avatarUrl,
            Gender preferredGender,
            int minAge,
            int maxAge,
            RelationshipGoal relationshipGoal,
            Map<String, String> interestNamesViByCode,
            Map<String, QuestionAnswerValue> questionnaireAnswers,
            LocalDateTime lastOnlineAt,
            double responseRate,
            double profileCompletion,
            LocalDateTime userCreatedAt,
            boolean onlineNow
    ) {
        this(userId, username, displayName, age, gender, bio, avatarUrl, preferredGender, minAge, maxAge,
                relationshipGoal, interestNamesViByCode, questionnaireAnswers, lastOnlineAt, responseRate,
                profileCompletion, userCreatedAt, onlineNow, List.of());
    }

    public UserMatchingSnapshot(
            Long userId,
            String username,
            String displayName,
            int age,
            Gender gender,
            String bio,
            String avatarUrl,
            Gender preferredGender,
            int minAge,
            int maxAge,
            RelationshipGoal relationshipGoal,
            Map<String, String> interestNamesViByCode,
            Map<String, QuestionAnswerValue> questionnaireAnswers,
            LocalDateTime lastOnlineAt,
            double responseRate,
            double profileCompletion,
            LocalDateTime userCreatedAt,
            boolean onlineNow,
            List<String> photoUrls
    ) {
        this.userId = userId;
        this.username = username;
        this.displayName = displayName;
        this.age = age;
        this.gender = gender != null ? gender : Gender.OTHER;
        this.bio = bio;
        this.avatarUrl = avatarUrl;
        this.photoUrls = photoUrls != null && !photoUrls.isEmpty()
                ? List.copyOf(photoUrls)
                : (avatarUrl != null && !avatarUrl.isBlank() ? List.of(avatarUrl.trim()) : List.of());
        this.preferredGender = preferredGender != null ? preferredGender : Gender.ALL;
        this.minAge = minAge;
        this.maxAge = maxAge;
        this.relationshipGoal = relationshipGoal != null ? relationshipGoal : RelationshipGoal.SERIOUS_DATING;

        Map<String, String> cleanInterests = new LinkedHashMap<>();
        if (interestNamesViByCode != null) {
            interestNamesViByCode.forEach((k, v) -> {
                if (k != null && !k.isBlank()) {
                    String norm = k.trim().toLowerCase(Locale.ROOT);
                    cleanInterests.put(norm, v != null && !v.isBlank() ? v : norm);
                }
            });
        }
        this.interestNamesViByCode = Collections.unmodifiableMap(cleanInterests);
        this.interestCodes = Collections.unmodifiableSet(cleanInterests.keySet());

        this.questionnaireAnswers = questionnaireAnswers != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(questionnaireAnswers))
                : Collections.emptyMap();

        this.lastOnlineAt = lastOnlineAt != null ? lastOnlineAt : LocalDateTime.now();
        this.responseRate = Math.max(0.0, Math.min(1.0, responseRate));
        this.profileCompletion = Math.max(0.0, Math.min(1.0, profileCompletion));
        this.userCreatedAt = userCreatedAt != null ? userCreatedAt : LocalDateTime.now();
        this.onlineNow = onlineNow;
    }

    public Long getUserId() { return userId; }
    public String getUsername() { return username; }
    public String getDisplayName() { return displayName; }
    public int getAge() { return age; }
    public Gender getGender() { return gender; }
    public String getBio() { return bio; }
    public String getAvatarUrl() { return avatarUrl; }
    public List<String> getPhotoUrls() { return photoUrls; }
    public Gender getPreferredGender() { return preferredGender; }
    public int getMinAge() { return minAge; }
    public int getMaxAge() { return maxAge; }
    public RelationshipGoal getRelationshipGoal() { return relationshipGoal; }
    public Set<String> getInterestCodes() { return interestCodes; }
    public Map<String, String> getInterestNamesViByCode() { return interestNamesViByCode; }
    public Map<String, QuestionAnswerValue> getQuestionnaireAnswers() { return questionnaireAnswers; }
    public LocalDateTime getLastOnlineAt() { return lastOnlineAt; }
    public double getResponseRate() { return responseRate; }
    public double getProfileCompletion() { return profileCompletion; }
    public LocalDateTime getUserCreatedAt() { return userCreatedAt; }
    public boolean isOnlineNow() { return onlineNow; }
}
