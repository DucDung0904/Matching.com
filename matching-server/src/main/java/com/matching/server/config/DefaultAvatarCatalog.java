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
 * Danh mục ảnh đại diện mặc định sử dụng URL ảnh thật trực tuyến (Unsplash, Pexels, Wallhaven, AniList),
 * kết hợp đa dạng chân dung đời thực (nữ/nam), khung cảnh/đời sống và nhân vật anime.
 */
public final class DefaultAvatarCatalog {

    private static final List<String> FEMALE_POOL = List.of(
            "https://images.unsplash.com/photo-1534528741775-53994a69daeb?auto=format&fit=crop&w=800&q=80",
            "https://w.wallhaven.cc/full/rd/wallhaven-rdl7k7.jpg",
            "https://w.wallhaven.cc/full/m9/wallhaven-m9xyg8.jpg",
            "https://images.unsplash.com/photo-1494790108377-be9c29b29330?auto=format&fit=crop&w=800&q=80",
            "https://images.unsplash.com/photo-1517841905240-472988babdf9?auto=format&fit=crop&w=800&q=80",
            "https://w.wallhaven.cc/full/v9/wallhaven-v9w635.jpg",
            "https://images.unsplash.com/photo-1520813792240-56fc4a3765a7?auto=format&fit=crop&w=800&q=80",
            "https://w.wallhaven.cc/full/kx/wallhaven-kx9qqd.jpg",
            "https://images.unsplash.com/photo-1544005313-94ddf0286df2?auto=format&fit=crop&w=800&q=80",
            "https://w.wallhaven.cc/full/gp/wallhaven-gp7v2e.jpg",
            "https://s4.anilist.co/file/anilistcdn/character/large/b176754-PCnpqIOkjhFk.png",
            "https://s4.anilist.co/file/anilistcdn/character/large/b126824-MqsCncTO1qpv.png",
            "https://w.wallhaven.cc/full/q6/wallhaven-q6vemq.jpg",
            "https://w.wallhaven.cc/full/0p/wallhaven-0pogmn.jpg",
            "https://w.wallhaven.cc/full/nm/wallhaven-nmxme9.jpg",
            "https://w.wallhaven.cc/full/5y/wallhaven-5ym379.jpg",
            "https://w.wallhaven.cc/full/o3/wallhaven-o3xvyp.jpg"
    );

    private static final List<String> MALE_POOL = List.of(
            "https://images.pexels.com/photos/17894651/pexels-photo-17894651.jpeg?auto=compress&cs=tinysrgb&w=800",
            "https://images.pexels.com/photos/6636777/pexels-photo-6636777.jpeg?auto=compress&cs=tinysrgb&w=800",
            "https://images.unsplash.com/photo-1492562080023-ab3db95bfbce?auto=format&fit=crop&w=800&q=80",
            "https://images.unsplash.com/photo-1507003211169-0a1dd7228f2d?auto=format&fit=crop&w=800&q=80",
            "https://images.pexels.com/photos/36061625/pexels-photo-36061625.jpeg?auto=compress&cs=tinysrgb&w=800",
            "https://images.pexels.com/photos/3864115/pexels-photo-3864115.jpeg?auto=compress&cs=tinysrgb&w=800",
            "https://images.pexels.com/photos/7490461/pexels-photo-7490461.jpeg?auto=compress&cs=tinysrgb&w=800",
            "https://images.unsplash.com/photo-1539571696357-5a69c17a67c6?auto=format&fit=crop&w=800&q=80",
            "https://w.wallhaven.cc/full/m9/wallhaven-m9opdm.jpg",
            "https://s4.anilist.co/file/anilistcdn/character/large/b27-Z5O02kQUydpT.jpg",
            "https://s4.anilist.co/file/anilistcdn/character/large/b45627-CR68RyZmddGG.png",
            "https://w.wallhaven.cc/full/nr/wallhaven-nr2jgw.jpg",
            "https://w.wallhaven.cc/full/l8/wallhaven-l82kpr.jpg",
            "https://w.wallhaven.cc/full/nr/wallhaven-nr7zq0.jpg",
            "https://w.wallhaven.cc/full/ey/wallhaven-eyv7xl.jpg"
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
            "minh_khoa", "https://images.pexels.com/photos/7490461/pexels-photo-7490461.jpeg?auto=compress&cs=tinysrgb&w=800",
            "lan_anh", "https://w.wallhaven.cc/full/kx/wallhaven-kx9qqd.jpg",
            "thao_vy", "https://s4.anilist.co/file/anilistcdn/character/large/b126824-MqsCncTO1qpv.png",
            "hoang_nam", "https://w.wallhaven.cc/full/nr/wallhaven-nr7zq0.jpg"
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
     * Nhận diện các đường dẫn avatar cũ (DiceBear, SVG, ảnh cục bộ /avatars/...) hoặc chuỗi rỗng cần nâng cấp.
     */
    public static boolean isLegacyOrBlank(String avatarUrl) {
        if (avatarUrl == null || avatarUrl.isBlank()) {
            return true;
        }
        String lower = avatarUrl.trim().toLowerCase(Locale.ROOT);
        return lower.contains("dicebear.com")
                || lower.contains("ui-avatars.com")
                || lower.contains("gravatar.com")
                || lower.startsWith("/avatars/")
                || lower.endsWith(".svg");
    }

    public static List<String> allCuratedAvatars() {
        return GENERAL_POOL;
    }

    public static boolean isCuratedAvatar(String avatarUrl) {
        return avatarUrl != null && ALL_CURATED_AVATARS.contains(avatarUrl.trim());
    }

    private static final List<String> SCENERY_AND_LIFE_POOL = List.of(
            "https://w.wallhaven.cc/full/0p/wallhaven-0pogmn.jpg",
            "https://w.wallhaven.cc/full/nm/wallhaven-nmxme9.jpg",
            "https://w.wallhaven.cc/full/nr/wallhaven-nr2jgw.jpg",
            "https://w.wallhaven.cc/full/l8/wallhaven-l82kpr.jpg",
            "https://w.wallhaven.cc/full/nr/wallhaven-nr7zq0.jpg",
            "https://w.wallhaven.cc/full/5y/wallhaven-5ym379.jpg",
            "https://w.wallhaven.cc/full/o3/wallhaven-o3xvyp.jpg",
            "https://w.wallhaven.cc/full/ey/wallhaven-eyv7xl.jpg"
    );

    /**
     * Chọn bộ 3 ảnh phụ thật trực tuyến (1 ảnh cùng nhóm phong cách + 2 ảnh khung cảnh/đời sống)
     * không trùng nhau và không trùng ảnh đại diện chính để hiển thị trong album hồ sơ.
     */
    public static List<String> pickGalleryForUser(Long userId, String username, Gender gender, String primaryAvatarUrl) {
        List<String> genderPool = gender == Gender.FEMALE
                ? FEMALE_POOL
                : (gender == Gender.MALE ? MALE_POOL : GENERAL_POOL);
        String primary = primaryAvatarUrl != null ? primaryAvatarUrl.trim() : "";
        String seedBase = (username != null ? username.trim().toLowerCase(Locale.ROOT) : "user")
                + ":" + (userId != null ? userId : 0L);

        Set<String> gallery = new LinkedHashSet<>();

        int startGender = Math.floorMod((seedBase + ":g").hashCode(), genderPool.size());
        for (int offset = 0; offset < genderPool.size() && gallery.size() < 1; offset++) {
            String candidate = genderPool.get((startGender + offset) % genderPool.size());
            if (!candidate.equals(primary)) {
                gallery.add(candidate);
            }
        }

        int startScene = Math.floorMod((seedBase + ":s").hashCode(), SCENERY_AND_LIFE_POOL.size());
        for (int offset = 0; offset < SCENERY_AND_LIFE_POOL.size() && gallery.size() < 3; offset++) {
            String candidate = SCENERY_AND_LIFE_POOL.get((startScene + offset) % SCENERY_AND_LIFE_POOL.size());
            if (!candidate.equals(primary)) {
                gallery.add(candidate);
            }
        }

        return new ArrayList<>(gallery);
    }

    /**
     * Gộp ảnh đại diện chính cùng các ảnh phụ (không trùng lặp, tối đa 6 ảnh).
     */
    public static List<String> combinePrimaryAndGallery(String primaryAvatarUrl, List<String> extraPhotos) {
        Set<String> ordered = new LinkedHashSet<>();
        if (primaryAvatarUrl != null && !primaryAvatarUrl.isBlank()) {
            ordered.add(primaryAvatarUrl.trim());
        }
        if (extraPhotos != null) {
            for (String raw : extraPhotos) {
                if (raw == null) continue;
                String clean = raw.trim();
                if (!clean.isEmpty() && clean.length() <= 300) {
                    ordered.add(clean);
                    if (ordered.size() >= 6) {
                        break;
                    }
                }
            }
        }
        return new ArrayList<>(ordered);
    }
}
