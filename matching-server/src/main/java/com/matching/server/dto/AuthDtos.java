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
        @Size(max = 100, message = "Email tối đa 100 ký tự")
        String email,

        @NotBlank(message = "Mật khẩu không được để trống")
        @Size(min = 4, max = 72, message = "Mật khẩu từ 4 đến 72 ký tự")
        String password,

        @NotBlank(message = "Tên hiển thị không được để trống")
        @Size(max = 80, message = "Tên hiển thị tối đa 80 ký tự")
        String displayName,

        @NotNull(message = "Tuổi không được để trống")
        @Min(value = 18, message = "Tuổi phải từ 18 trở lên")
        @Max(value = 99, message = "Tuổi không vượt quá 99")
        Integer age,

        Gender gender,
        Gender interestedIn,
        @Size(max = 500, message = "Bio tối đa 500 ký tự")
        String bio,
        @Size(max = 300, message = "Sở thích tối đa 300 ký tự")
        String interests,
        @Size(max = 300, message = "Đường dẫn ảnh đại diện tối đa 300 ký tự")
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
