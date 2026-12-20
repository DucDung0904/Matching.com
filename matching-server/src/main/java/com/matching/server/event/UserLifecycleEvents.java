package com.matching.server.event;

/**
 * Các sự kiện vòng đời người dùng dùng ApplicationEventPublisher để tách phụ thuộc vòng
 * giữa MatchingAppService / ProfileExtendedService và LiveConnectEngine.
 */
public final class UserLifecycleEvents {

    private UserLifecycleEvents() {}

    public record UserAccountDeletedEvent(Long userId) {}

    public record UserBlockedEvent(Long actorId, Long targetId, String actionType) {}
}
