package com.matching.server.matching.model;

/**
 * Lý do gợi ý có cấu trúc (lưu vào reasons_json của impressions/daily_picks và hiển thị trên thẻ gợi ý).
 */
public record MatchReasonDto(
        String code,
        String labelVi,
        double contribution
) {}
