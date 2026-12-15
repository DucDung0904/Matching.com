package com.matching.server.dto;

import jakarta.validation.constraints.NotNull;

public class SwipeDtos {

    public record SwipeRequest(
        @NotNull(message = "targetUserId không được để trống")
        Long targetUserId,

        @NotNull(message = "Trạng thái liked không được để trống")
        Boolean liked
    ) {}

    public record SwipeResponse(
        Long targetUserId,
        boolean liked,
        boolean matched,
        MatchDto match
    ) {}
}
