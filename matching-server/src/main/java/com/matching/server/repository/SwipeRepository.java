package com.matching.server.repository;

import com.matching.server.entity.Swipe;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface SwipeRepository extends JpaRepository<Swipe, Long> {
    Optional<Swipe> findBySwiperIdAndTargetId(Long swiperId, Long targetId);

    @Query("SELECT s.target.id FROM Swipe s WHERE s.swiper.id = :swiperId")
    List<Long> findSwipedTargetIdsBySwiperId(@Param("swiperId") Long swiperId);

    @Modifying
    @Query("DELETE FROM Swipe s WHERE s.swiper.id = :swiperId AND s.liked = false")
    int deleteSkippedSwipesBySwiperId(@Param("swiperId") Long swiperId);

    @Modifying
    @Query("DELETE FROM Swipe s WHERE (s.swiper.id = :u1 AND s.target.id = :u2) OR (s.swiper.id = :u2 AND s.target.id = :u1)")
    int deleteSwipesBetweenUsers(@Param("u1") Long u1, @Param("u2") Long u2);
}
