package com.matching.server.repository;

import com.matching.server.entity.Swipe;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;
import java.util.Optional;

public interface SwipeRepository extends JpaRepository<Swipe, Long> {
    Optional<Swipe> findBySwiperIdAndTargetId(Long swiperId, Long targetId);

    @Query("SELECT s.target.id FROM Swipe s WHERE s.swiper.id = :swiperId")
    List<Long> findSwipedTargetIdsBySwiperId(Long swiperId);
}
