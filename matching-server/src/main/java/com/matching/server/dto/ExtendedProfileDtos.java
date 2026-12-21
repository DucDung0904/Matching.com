package com.matching.server.dto;

import com.matching.server.entity.Gender;
import com.matching.server.entity.RelationshipGoal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.LocalDateTime;
import java.util.List;

public class ExtendedProfileDtos {

    public record InterestItemDto(
            Long id,
            String code,
            String nameVi,
            String category
    ) {}

    public record RelationshipGoalOptionDto(
            RelationshipGoal code,
            String labelVi
    ) {}

    public record QuestionOptionDto(
            int value,
            String labelVi
    ) {}

    public record QuestionDefinitionDto(
            String code,
            String titleVi,
            String promptVi,
            List<QuestionOptionDto> options
    ) {}

    public record ProfileCatalogResponse(
            List<InterestItemDto> interests,
            List<RelationshipGoalOptionDto> relationshipGoals,
            List<QuestionDefinitionDto> questions
    ) {}

    public record PreferenceDto(
            @NotNull(message = "Giới tính ưu tiên không được để trống")
            Gender preferredGender,
            @NotNull @Min(18) @Max(99)
            Integer minAge,
            @NotNull @Min(18) @Max(99)
            Integer maxAge,
            @NotNull(message = "Mục tiêu mối quan hệ không được để trống")
            RelationshipGoal relationshipGoal
    ) {}

    public record QuestionAnswerDto(
            @NotBlank
            String questionCode,
            @NotNull @Min(1) @Max(5)
            Integer answerValue,
            @NotNull @Min(1) @Max(3)
            Integer importanceWeight
    ) {}

    public record ExtendedProfileDto(
            Long userId,
            String username,
            String displayName,
            Integer age,
            Gender gender,
            String bio,
            String avatarUrl,
            List<String> interestCodes,
            List<InterestItemDto> selectedInterests,
            PreferenceDto preferences,
            List<QuestionAnswerDto> questionnaireAnswers,
            int profileCompletionPercent,
            List<String> missingCompletionHints,
            Double responseRate,
            LocalDateTime lastOnlineAt,
            List<String> photoUrls
    ) {
        public ExtendedProfileDto(
                Long userId,
                String username,
                String displayName,
                Integer age,
                Gender gender,
                String bio,
                String avatarUrl,
                List<String> interestCodes,
                List<InterestItemDto> selectedInterests,
                PreferenceDto preferences,
                List<QuestionAnswerDto> questionnaireAnswers,
                int profileCompletionPercent,
                List<String> missingCompletionHints,
                Double responseRate,
                LocalDateTime lastOnlineAt
        ) {
            this(userId, username, displayName, age, gender, bio, avatarUrl, interestCodes,
                    selectedInterests, preferences, questionnaireAnswers, profileCompletionPercent,
                    missingCompletionHints, responseRate, lastOnlineAt, List.of());
        }
    }

    public record UpdateExtendedProfileRequest(
            @NotBlank(message = "Tên hiển thị không được để trống")
            @Size(max = 80)
            String displayName,

            @NotNull(message = "Tuổi không được để trống")
            @Min(value = 18, message = "Người dùng phải từ 18 tuổi trở lên")
            @Max(value = 99, message = "Tuổi không hợp lệ")
            Integer age,

            @NotNull(message = "Giới tính không được để trống")
            Gender gender,

            @Size(max = 500)
            String bio,

            @Size(max = 300, message = "Đường dẫn ảnh đại diện tối đa 300 ký tự")
            String avatarUrl,

            @NotNull
            List<String> interestCodes,

            @NotNull @Valid
            PreferenceDto preferences,

            @NotNull @Valid
            List<QuestionAnswerDto> questionnaireAnswers,

            @Size(max = 6, message = "Tối đa 6 hình ảnh trong album hồ sơ")
            List<@Size(max = 300, message = "Mỗi đường dẫn ảnh tối đa 300 ký tự") String> photoUrls
    ) {
        public UpdateExtendedProfileRequest(
                String displayName,
                Integer age,
                Gender gender,
                String bio,
                String avatarUrl,
                List<String> interestCodes,
                PreferenceDto preferences,
                List<QuestionAnswerDto> questionnaireAnswers
        ) {
            this(displayName, age, gender, bio, avatarUrl, interestCodes, preferences, questionnaireAnswers, null);
        }
    }

    public record SafetyActionRequest(
            @NotNull(message = "Thiếu targetUserId")
            Long targetUserId,
            @Size(max = 255)
            String reason
    ) {}

    public record BlockedUserDto(
            Long targetUserId,
            String targetUsername,
            String targetDisplayName,
            String actionType,
            String reason,
            LocalDateTime createdAt
    ) {}
}
