package com.matching.server.event;

import com.matching.server.chat.ChatDtos;

import java.util.List;

/**
 * Các sự kiện tương tác bất đồng bộ cho phép phân hệ mô phỏng người dùng
 * lắng nghe Swipe, Live Connect và Chat mà không tạo phụ thuộc vòng.
 */
public final class SimulationInteractionEvents {

    private SimulationInteractionEvents() {}

    public record UserSwipedEvent(
            Long swiperId,
            Long targetId,
            boolean liked,
            boolean matched
    ) {}

    public record LiveConnectQueueJoinedEvent(Long userId) {}

    public record LiveConnectQueueLeftEvent(Long userId) {}

    public record LiveConnectSessionStateEvent(
            Long sessionId,
            Long user1Id,
            Long user2Id,
            String eventKind,
            Long actorUserId,
            String choice,
            double compatibilityScore
    ) {}

    public record ChatMessagesPersistedEvent(
            Long senderId,
            Long recipientId,
            Long conversationId,
            List<ChatDtos.ChatMessageDto> messages
    ) {}
}
