package com.matching.server.dto;

import java.time.LocalDateTime;

public record MatchDto(
    Long matchId,
    LocalDateTime matchedAt,
    ProfileDto partnerProfile,
    PeerNodeDto partnerPeer
) {}
