package com.matching.server.config;

import com.matching.server.entity.Profile;
import com.matching.server.entity.User;
import com.matching.server.repository.ProfileRepository;
import com.matching.server.service.ProfileExtendedService;
import com.matching.server.simulation.DemoPersonaCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Tự động nâng cấp toàn bộ ảnh đại diện cũ (DiceBear, SVG, đường dẫn cục bộ /avatars/...) hoặc rỗng
 * của người dùng hiện có trong CSDL (kể cả khi chạy Cloud với APP_SEED_DEMO_USERS=false) sang URL ảnh thật trực tuyến.
 * Bảo toàn các ảnh URL ngoài tùy chỉnh hợp lệ mà người dùng đã tự cập nhật, trừ khi bật cờ forceReplaceAllNonLocal.
 */
@Component
public class LegacyAvatarUpgradeRunner {

    private static final Logger log = LoggerFactory.getLogger(LegacyAvatarUpgradeRunner.class);

    private final ProfileRepository profileRepository;
    private final ProfileExtendedService profileExtendedService;
    private final TransactionTemplate transactionTemplate;
    private final boolean upgradeLegacyOnStartup;
    private final boolean forceReplaceAllNonLocal;

    public LegacyAvatarUpgradeRunner(
            ProfileRepository profileRepository,
            ProfileExtendedService profileExtendedService,
            PlatformTransactionManager transactionManager,
            @Value("${app.avatar.upgrade-legacy-on-startup:true}") boolean upgradeLegacyOnStartup,
            @Value("${app.avatar.force-replace-all-non-local:false}") boolean forceReplaceAllNonLocal
    ) {
        this.profileRepository = profileRepository;
        this.profileExtendedService = profileExtendedService;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.upgradeLegacyOnStartup = upgradeLegacyOnStartup;
        this.forceReplaceAllNonLocal = forceReplaceAllNonLocal;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.LOWEST_PRECEDENCE)
    public void onApplicationReady() {
        if (!upgradeLegacyOnStartup) {
            return;
        }
        upgradeLegacyAvatars();
    }

    public int upgradeLegacyAvatars() {
        Integer upgradedCount = transactionTemplate.execute(status -> {
            List<Profile> profiles = profileRepository.findAllWithUser();
            int updated = 0;

            for (Profile profile : profiles) {
                User user = profile.getUser();
                if (user == null) {
                    continue;
                }
                String username = user.getUsername();
                String current = profile.getAvatarUrl();
                String target = resolveTargetAvatar(user.getId(), username, profile, current);

                if (target != null && !Objects.equals(current, target)) {
                    boolean wasBlank = current == null || current.isBlank();
                    profile.setAvatarUrl(target);
                    profile.setUpdatedAt(LocalDateTime.now());
                    if (profile.getPhotoUrls() == null || profile.getPhotoUrls().isBlank()) {
                        profile.setPhotoUrlList(DefaultAvatarCatalog.pickGalleryForUser(
                                user.getId(), username, profile.getGender(), target));
                    }
                    profileRepository.save(profile);
                    if (wasBlank) {
                        profileExtendedService.recalculateAndSaveUserStats(profile);
                    }
                    updated++;
                } else if (profile.getPhotoUrls() == null || profile.getPhotoUrls().isBlank()) {
                    profile.setPhotoUrlList(DefaultAvatarCatalog.pickGalleryForUser(
                            user.getId(), username, profile.getGender(), profile.getAvatarUrl()));
                    profile.setUpdatedAt(LocalDateTime.now());
                    profileRepository.save(profile);
                    updated++;
                }
            }
            return updated;
        });

        int count = upgradedCount != null ? upgradedCount : 0;
        if (count > 0) {
            log.info("[AvatarUpgrade] Đã nâng cấp {} hồ sơ sang bộ ảnh đại diện đời thực / khung cảnh / anime.", count);
        }
        return count;
    }

    private String resolveTargetAvatar(Long userId, String username, Profile profile, String current) {
        Optional<DemoPersonaCatalog.DemoPersonaSpec> simPersona = DemoPersonaCatalog.findByUsername(username);
        if (simPersona.isPresent()) {
            return simPersona.get().avatarUrl();
        }

        boolean shouldReplace = DefaultAvatarCatalog.isLegacyOrBlank(current)
                || (forceReplaceAllNonLocal && !DefaultAvatarCatalog.isCuratedAvatar(current));
        if (!shouldReplace) {
            return null;
        }

        Optional<String> pinnedDemo = DefaultAvatarCatalog.findPinnedDemoAvatar(username);
        if (pinnedDemo.isPresent()) {
            return pinnedDemo.get();
        }
        return DefaultAvatarCatalog.pickAvatarForUser(userId, username, profile.getGender());
    }
}
