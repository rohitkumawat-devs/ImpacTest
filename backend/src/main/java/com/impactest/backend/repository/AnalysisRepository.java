package com.impactest.backend.repository;

import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface AnalysisRepository extends JpaRepository<Analysis, Long> {

    List<Analysis> findByRepository_User(User user);

    Optional<Analysis> findByIdAndRepository_User(Long id, User user);
}