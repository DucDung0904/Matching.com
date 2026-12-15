package com.matching.server.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "swipes",
    uniqueConstraints = @UniqueConstraint(columnNames = {"swiper_id", "target_id"})
)
public class Swipe {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "swiper_id", nullable = false)
    private User swiper;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "target_id", nullable = false)
    private User target;

    @Column(nullable = false)
    private boolean liked; // true = LIKE, false = SKIP/PASS

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public Swipe() {}

    public Swipe(User swiper, User target, boolean liked) {
        this.swiper = swiper;
        this.target = target;
        this.liked = liked;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getSwiper() { return swiper; }
    public void setSwiper(User swiper) { this.swiper = swiper; }

    public User getTarget() { return target; }
    public void setTarget(User target) { this.target = target; }

    public boolean isLiked() { return liked; }
    public void setLiked(boolean liked) { this.liked = liked; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
