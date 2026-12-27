package com.impactest.backend.repository;

import com.impactest.backend.entity.Repository;
import com.impactest.backend.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface RepositoryRepository
        extends JpaRepository<Repository, Long> {

    List<Repository> findByUser(User user);

    boolean existsByUrlAndUser(String url, User user);
}