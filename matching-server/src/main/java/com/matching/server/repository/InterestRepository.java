package com.matching.server.repository;

import com.matching.server.entity.Interest;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface InterestRepository extends JpaRepository<Interest, Long> {
    Optional<Interest> findByCodeIgnoreCase(String code);
    Optional<Interest> findByNameViIgnoreCase(String nameVi);
    List<Interest> findByCategoryNotIgnoreCase(String category);
}
