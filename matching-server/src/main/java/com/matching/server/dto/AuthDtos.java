package com.matching.server.dto;

import com.matching.server.entity.Gender;
import jakarta.validation.constraints.*;

public class AuthDtos {

    public record RegisterRequest(
        @NotBlank(message = "Username không được để trống")
        @Size(min = 3, max = 50, message = "Username từ 3 đến 50 ký tự")
        String username,

        @NotBlank(message = "Email không được để trống")
        @Email(message = "Email không đúng định dạng")
        String email,

        @NotBlank(message = "Mật khẩu không được để trống")
        @Size(min = 4, max = 100, message = "Mật khẩu tối thiểu 4 ký tự")
        String password,

        @NotBlank(message = "Tên hiển thị không được để trống")
        String displayName,

        @NotNull(message = "Tuổi không được để trống")
        @Min(value = 18, message = "Tuổi phải từ 18 trở lên")
        @Max(value = 99, message = "Tuổi không vượt quá 99")
        Integer age,

        Gender gender,
        Gender interestedIn,
        String bio,
        String interests,
        String avatarUrl
    ) {}

    public record LoginRequest(
        @NotBlank(message = "Username không được để trống")
        String username,

        @NotBlank(message = "Mật khẩu không được để trống")
        String password
    ) {}

    public record AuthResponse(
        String token,
        Long userId,
        String username,
        String email,
        ProfileDto profile
    ) {}
}
