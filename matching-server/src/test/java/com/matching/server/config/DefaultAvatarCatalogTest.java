package com.matching.server.config;

import com.matching.server.dto.AuthDtos;
import com.matching.server.entity.Gender;
import com.matching.server.entity.Profile;
import com.matching.server.repository.ProfileRepository;
import com.matching.server.service.MatchingAppService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "app.seed.demo-users=false",
        "app.network.udp-enabled=false",
        "app.demo.simulation.enabled=false"
})
class DefaultAvatarCatalogTest {

    @Autowired private MatchingAppService matchingAppService;
    @Autowired private ProfileRepository profileRepository;
    @Autowired private LegacyAvatarUpgradeRunner legacyAvatarUpgradeRunner;

    @Test
    void curatedCatalogHas32UniqueLocalAvatarsAndDeterministicSelection() {
        List<String> all = DefaultAvatarCatalog.allCuratedAvatars();
        assertEquals(32, all.size());
        assertEquals(32, new HashSet<>(all).size());

        for (String url : all) {
            assertTrue(url.startsWith("/avatars/"), "Unexpected path: " + url);
            assertTrue(url.endsWith(".jpg"), "Expected jpg: " + url);
            assertFalse(url.toLowerCase().contains("dicebear"), "No dicebear allowed: " + url);
            assertFalse(DefaultAvatarCatalog.isLegacyOrBlank(url));
        }

        assertTrue(DefaultAvatarCatalog.isLegacyOrBlank(null));
        assertTrue(DefaultAvatarCatalog.isLegacyOrBlank("   "));
        assertTrue(DefaultAvatarCatalog.isLegacyOrBlank("https://api.dicebear.com/7.x/adventurer/svg?seed=Test"));
        assertTrue(DefaultAvatarCatalog.isLegacyOrBlank("https://example.com/icon.svg"));
        assertFalse(DefaultAvatarCatalog.isLegacyOrBlank("https://res.cloudinary.com/demo/image/upload/custom.jpg"));

        String femalePick1 = DefaultAvatarCatalog.pickAvatarForUser(101L, "alice_test", Gender.FEMALE);
        String femalePick2 = DefaultAvatarCatalog.pickAvatarForUser(101L, "alice_test", Gender.FEMALE);
        assertEquals(femalePick1, femalePick2);
        assertTrue(DefaultAvatarCatalog.isCuratedAvatar(femalePick1));

        String malePick = DefaultAvatarCatalog.pickAvatarForUser(102L, "bob_test", Gender.MALE);
        assertTrue(DefaultAvatarCatalog.isCuratedAvatar(malePick));
    }

    @Test
    void legacyAvatarUpgradeRunnerUpgradesDicebearAndBlankWhilePreservingCustomUrl() {
        String customUrl = "https://res.cloudinary.com/demo/image/upload/custom_user_photo.jpg";
        AuthDtos.AuthResponse dicebearUser = matchingAppService.register(new AuthDtos.RegisterRequest(
                "legacy_db_user",
                "legacy_db_user@test.local",
                "Pass#1234",
                "Legacy DiceBear",
                23,
                Gender.FEMALE,
                Gender.MALE,
                "Bio hợp lệ tối thiểu hai mươi ký tự để kiểm thử nâng cấp avatar.",
                "coffee,books,music",
                "https://api.dicebear.com/7.x/adventurer/svg?seed=LegacyUser"
        ));
        AuthDtos.AuthResponse blankUser = matchingAppService.register(new AuthDtos.RegisterRequest(
                "legacy_blank_user",
                "legacy_blank_user@test.local",
                "Pass#1234",
                "Legacy Blank",
                24,
                Gender.MALE,
                Gender.FEMALE,
                "Bio hợp lệ tối thiểu hai mươi ký tự để kiểm thử avatar trống.",
                "coding,coffee,travel",
                null
        ));
        AuthDtos.AuthResponse customUser = matchingAppService.register(new AuthDtos.RegisterRequest(
                "custom_url_user",
                "custom_url_user@test.local",
                "Pass#1234",
                "Custom Photo",
                25,
                Gender.FEMALE,
                Gender.ALL,
                "Bio hợp lệ tối thiểu hai mươi ký tự để kiểm thử giữ nguyên ảnh tùy chỉnh.",
                "art,music,books",
                customUrl
        ));

        try {
            // Giả lập user có avatar rỗng trong DB trước khi nâng cấp
            Profile blankProfile = profileRepository.findByUserId(blankUser.userId()).orElseThrow();
            blankProfile.setAvatarUrl("   ");
            profileRepository.save(blankProfile);

            // Người dùng đăng ký mới không truyền avatar đã nhận ảnh từ catalog, không phải DiceBear
            assertFalse(DefaultAvatarCatalog.isLegacyOrBlank(blankUser.profile().avatarUrl()));
            assertTrue(blankUser.profile().avatarUrl().startsWith("/avatars/"));

            int upgraded = legacyAvatarUpgradeRunner.upgradeLegacyAvatars();
            assertTrue(upgraded >= 2, "Expected at least 2 legacy profiles upgraded, got " + upgraded);

            Profile upgradedDicebear = profileRepository.findByUserId(dicebearUser.userId()).orElseThrow();
            Profile upgradedBlank = profileRepository.findByUserId(blankUser.userId()).orElseThrow();
            Profile preservedCustom = profileRepository.findByUserId(customUser.userId()).orElseThrow();

            assertFalse(DefaultAvatarCatalog.isLegacyOrBlank(upgradedDicebear.getAvatarUrl()));
            assertTrue(upgradedDicebear.getAvatarUrl().startsWith("/avatars/"));
            assertTrue(upgradedBlank.getAvatarUrl().startsWith("/avatars/"));
            assertEquals(customUrl, preservedCustom.getAvatarUrl());
        } finally {
            Set<Long> cleanupIds = Set.of(dicebearUser.userId(), blankUser.userId(), customUser.userId());
            for (Long uid : cleanupIds) {
                try {
                    matchingAppService.deleteAccount(uid);
                } catch (Exception ignored) {}
            }
        }
    }
}
