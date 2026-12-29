package com.impactest.backend.repository;

import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface AnalysisRepository extends JpaRepository<Analysis, Long> {

    List<Analysis> findByRepository_User(User user);

    Optional<Analysis> findByIdAndRepository_User(Long id, User user);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Analysis a
               set a.status = :newStatus,
                   a.startedAt = :startedAt
             where a.id = :id
               and a.status = :expectedStatus
            """)
    int transitionToRunning(
            @Param("id") Long id,
            @Param("expectedStatus") AnalysisStatus expectedStatus,
            @Param("newStatus") AnalysisStatus newStatus,
            @Param("startedAt") LocalDateTime startedAt);
}