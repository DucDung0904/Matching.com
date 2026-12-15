package com.matching.server.matching.filter;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Dữ liệu trạng thái phục vụ bộ Lọc cứng (HardFilterService) trong một lượt chạy:
 * - Tập cặp chặn/báo cáo (2 chiều)
 * - Tập cặp đã Match
 * - Lịch sử Like 1 chiều / 2 chiều
 * - Thời điểm Skip gần nhất của A đối với B
 * - Tập user đang trong phiên Connect hoạt động
 * - Thời điểm phiên Connect gần nhất giữa cặp (A, B)
 */
public class HardFilterContext {

    private final int totalPopulationSize;
    private final Set<String> blockedPairsSymmetric;
    private final Set<String> matchedPairsSymmetric;
    private final Set<String> directedLikes; // "actorId->targetId"
    private final Map<String, LocalDateTime> directedLastSkipAt; // "actorId->targetId" -> timestamp
    private final Set<Long> activeConnectSessionUsers;
    private final Map<String, LocalDateTime> lastConnectSessionAtSymmetric; // "minId:maxId" -> timestamp
    private final LocalDateTime referenceTime;

    public HardFilterContext(
            int totalPopulationSize,
            Set<String> blockedPairsSymmetric,
            Set<String> matchedPairsSymmetric,
            Set<String> directedLikes,
            Map<String, LocalDateTime> directedLastSkipAt,
            Set<Long> activeConnectSessionUsers,
            Map<String, LocalDateTime> lastConnectSessionAtSymmetric,
            LocalDateTime referenceTime
    ) {
        this.totalPopulationSize = Math.max(0, totalPopulationSize);
        this.blockedPairsSymmetric = blockedPairsSymmetric != null ? blockedPairsSymmetric : Collections.emptySet();
        this.matchedPairsSymmetric = matchedPairsSymmetric != null ? matchedPairsSymmetric : Collections.emptySet();
        this.directedLikes = directedLikes != null ? directedLikes : Collections.emptySet();
        this.directedLastSkipAt = directedLastSkipAt != null ? directedLastSkipAt : Collections.emptyMap();
        this.activeConnectSessionUsers = activeConnectSessionUsers != null ? activeConnectSessionUsers : Collections.emptySet();
        this.lastConnectSessionAtSymmetric = lastConnectSessionAtSymmetric != null ? lastConnectSessionAtSymmetric : Collections.emptyMap();
        this.referenceTime = referenceTime != null ? referenceTime : LocalDateTime.now();
    }

    public static String symmetricPairKey(Long u1, Long u2) {
        long a = u1 != null ? u1 : 0L;
        long b = u2 != null ? u2 : 0L;
        return Math.min(a, b) + ":" + Math.max(a, b);
    }

    public static String directedPairKey(Long actorId, Long targetId) {
        return (actorId != null ? actorId : 0L) + "->" + (targetId != null ? targetId : 0L);
    }

    public int getTotalPopulationSize() {
        return totalPopulationSize;
    }

    public boolean isBlockedEitherWay(Long u1, Long u2) {
        return blockedPairsSymmetric.contains(symmetricPairKey(u1, u2));
    }

    public boolean isAlreadyMatched(Long u1, Long u2) {
        return matchedPairsSymmetric.contains(symmetricPairKey(u1, u2));
    }

    public boolean hasUserLiked(Long actorId, Long targetId) {
        return directedLikes.contains(directedPairKey(actorId, targetId));
    }

    public boolean isMutualLike(Long u1, Long u2) {
        return hasUserLiked(u1, u2) && hasUserLiked(u2, u1);
    }

    public boolean wasSkippedWithinDays(Long actorId, Long targetId, int cooldownDays) {
        LocalDateTime skippedAt = directedLastSkipAt.get(directedPairKey(actorId, targetId));
        if (skippedAt == null) return false;
        long hours = Duration.between(skippedAt, referenceTime).toHours();
        return hours >= 0 && hours < (cooldownDays * 24L);
    }

    public boolean isInActiveConnectSession(Long userId) {
        return activeConnectSessionUsers.contains(userId);
    }

    public boolean hadConnectSessionWithinHours(Long u1, Long u2, int cooldownHours) {
        LocalDateTime lastAt = lastConnectSessionAtSymmetric.get(symmetricPairKey(u1, u2));
        if (lastAt == null) return false;
        long minutes = Duration.between(lastAt, referenceTime).toMinutes();
        return minutes >= 0 && minutes < (cooldownHours * 60L);
    }

    public LocalDateTime getReferenceTime() {
        return referenceTime;
    }
}
