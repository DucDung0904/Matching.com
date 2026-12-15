package com.matching.server.entity;

/**
 * Mục tiêu mối quan hệ (Relationship Goal):
 * Đặc tả hàm điểm B:
 * - Giống nhau = 1.0
 * - Tương thích gần = 0.5 (VD: SERIOUS_DATING <-> LONG_TERM, hoặc CASUAL <-> FRIENDSHIP)
 * - Khác biệt = 0.0
 */
public enum RelationshipGoal {
    SERIOUS_DATING("Hẹn hò nghiêm túc"),
    LONG_TERM("Gắn bó lâu dài"),
    CASUAL("Tìm hiểu nhẹ nhàng"),
    FRIENDSHIP("Kết bạn đồng điệu");

    private final String labelVi;

    RelationshipGoal(String labelVi) {
        this.labelVi = labelVi;
    }

    public String getLabelVi() {
        return labelVi;
    }

    public double compatibilityWith(RelationshipGoal other) {
        if (other == null) return 0.5;
        if (this == other) return 1.0;

        boolean bothCommitted = (this == SERIOUS_DATING || this == LONG_TERM)
                && (other == SERIOUS_DATING || other == LONG_TERM);
        if (bothCommitted) return 0.5;

        boolean bothRelaxed = (this == CASUAL || this == FRIENDSHIP)
                && (other == CASUAL || other == FRIENDSHIP);
        if (bothRelaxed) return 0.5;

        return 0.0;
    }
}
