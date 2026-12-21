package com.matching.server.dto;

import com.matching.server.entity.Gender;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

public record ProfileDto(
    Long userId,
    String username,
    String displayName,
    Integer age,
    Gender gender,
    Gender interestedIn,
    String bio,
    List<String> interests,
    String avatarUrl,
    Integer compatibilityScore,
    PeerNodeDto peerNode,
    Map<String, Double> compatibilityBreakdown,
    List<String> photoUrls
) {
    public ProfileDto(
        Long userId,
        String username,
        String displayName,
        Integer age,
        Gender gender,
        Gender interestedIn,
        String bio,
        List<String> interests,
        String avatarUrl,
        Integer compatibilityScore,
        PeerNodeDto peerNode,
        Map<String, Double> compatibilityBreakdown
    ) {
        this(userId, username, displayName, age, gender, interestedIn, bio, interests,
                avatarUrl, compatibilityScore, peerNode, compatibilityBreakdown, List.of());
    }

    public record UpdateProfileRequest(
        @NotBlank(message = "Tên hiển thị không được để trống")
        @Size(max = 80)
        String displayName,

        @NotNull(message = "Tuổi không được để trống")
        @Min(value = 18, message = "Tuổi phải từ 18 trở lên")
        @Max(value = 99, message = "Tuổi không quá 99")
        Integer age,

        @NotNull(message = "Giới tính không được để trống")
        Gender gender,

        @NotNull(message = "Mục tìm kiếm không được để trống")
        Gender interestedIn,

        @Size(max = 500, message = "Bio tối đa 500 ký tự")
        String bio,

        @Size(max = 300, message = "Sở thích tối đa 300 ký tự")
        String interests,

        @Size(max = 300, message = "Đường dẫn ảnh đại diện tối đa 300 ký tự")
        String avatarUrl
    ) {}
}
