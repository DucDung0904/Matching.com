package com.matching.server.config;

import com.matching.server.entity.Gender;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Danh mục ảnh đại diện mặc định dạng ảnh tĩnh tự host (/avatars/*.jpg),
 * kết hợp đa dạng ảnh đời thực (nữ/nam), khung cảnh thiên nhiên/đời sống và nhân vật anime.
 */
public final class DefaultAvatarCatalog {

    private static final List<String> FEMALE_POOL = List.of(
            "/avatars/girl_01.jpg",
            "/avatars/girl_02.jpg",
            "/avatars/girl_03.jpg",
            "/avatars/girl_04.jpg",
            "/avatars/girl_05.jpg",
            "/avatars/girl_06.jpg",
            "/avatars/girl_07.jpg",
            "/avatars/girl_08.jpg",
            "/avatars/girl_09.jpg",
            "/avatars/anime_f_01.jpg",
            "/avatars/anime_f_02.jpg",
            "/avatars/anime_f_03.jpg",
            "/avatars/anime_f_04.jpg",
            "/avatars/scene_01.jpg",
            "/avatars/scene_02.jpg",
            "/avatars/scene_06.jpg",
            "/avatars/life_01.jpg"
    );

    private static final List<String> MALE_POOL = List.of(
            "/avatars/boy_01.jpg",
            "/avatars/boy_02.jpg",
            "/avatars/boy_03.jpg",
            "/avatars/boy_04.jpg",
            "/avatars/boy_05.jpg",
            "/avatars/boy_06.jpg",
            "/avatars/boy_07.jpg",
            "/avatars/boy_08.jpg",
            "/avatars/anime_m_01.jpg",
            "/avatars/anime_m_02.jpg",
            "/avatars/anime_m_03.jpg",
            "/avatars/scene_03.jpg",
            "/avatars/scene_04.jpg",
            "/avatars/scene_05.jpg",
            "/avatars/life_02.jpg"
    );

    private static final List<String> GENERAL_POOL;
    private static final Set<String> ALL_CURATED_AVATARS;

    static {
        List<String> combined = new ArrayList<>(FEMALE_POOL.size() + MALE_POOL.size());
        combined.addAll(FEMALE_POOL);
        combined.addAll(MALE_POOL);
        GENERAL_POOL = List.copyOf(combined);
        ALL_CURATED_AVATARS = Set.copyOf(new LinkedHashSet<>(combined));
    }

    private static final Map<String, String> PINNED_DEMO_AVATARS = Map.of(
            "minh_khoa", "/avatars/boy_07.jpg",
            "lan_anh", "/avatars/girl_08.jpg",
            "thao_vy", "/avatars/anime_f_03.jpg",
            "hoang_nam", "/avatars/scene_05.jpg"
    );

    private DefaultAvatarCatalog() {}

    public static Optional<String> findPinnedDemoAvatar(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(PINNED_DEMO_AVATARS.get(username.trim().toLowerCase(Locale.ROOT)));
    }

    /**
     * Chọn ảnh đại diện ổn định theo userId, username và giới tính để mỗi tài khoản mới có ảnh riêng.
     */
    public static String pickAvatarForUser(Long userId, String username, Gender gender) {
        List<String> pool;
        if (gender == Gender.FEMALE) {
            pool = FEMALE_POOL;
        } else if (gender == Gender.MALE) {
            pool = MALE_POOL;
        } else {
            pool = GENERAL_POOL;
        }
        String seed = (username != null ? username.trim().toLowerCase(Locale.ROOT) : "user")
                + ":" + (userId != null ? userId : 0L);
        int idx = Math.floorMod(seed.hashCode(), pool.size());
        return pool.get(idx);
    }

    /**
     * Nhận diện các đường dẫn ảnh SVG/avatar tạo tự động cũ hoặc chuỗi rỗng cần nâng cấp.
     */
    public static boolean isLegacyOrBlank(String avatarUrl) {
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return true;
        }
        String lower = avatarUrl.trim().toLowerCase(Locale.ROOT);
        return lower.contains("dicebear.com")
                || lower.contains("ui-avatars.com")
                || lower.contains("gravatar.com")
                || lower.endsWith(".svg");
    }

    public static List<String> allCuratedAvatars() {
        return GENERAL_POOL;
    }

    public static boolean isCuratedAvatar(String avatarUrl) {
        return avatarUrl != null && ALL_CURATED_AVATARS.contains(avatarUrl.trim());
    }
}
