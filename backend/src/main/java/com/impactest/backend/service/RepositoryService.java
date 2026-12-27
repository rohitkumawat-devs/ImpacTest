package com.impactest.backend.service;

import com.impactest.backend.dto.RepositoryRequest;
import com.impactest.backend.dto.RepositoryResponse;
import com.impactest.backend.entity.Repository;
import com.impactest.backend.entity.User;
import com.impactest.backend.repository.RepositoryRepository;
import com.impactest.backend.repository.UserRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class RepositoryService {

    private final RepositoryRepository repositoryRepository;
    private final UserRepository userRepository;

    public RepositoryService(
            RepositoryRepository repositoryRepository,
            UserRepository userRepository) {
        this.repositoryRepository = repositoryRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public RepositoryResponse addRepository(
            RepositoryRequest request, String email) {

        User user = userRepository.findByEmail(email)
                .orElseThrow(() ->
                        new RuntimeException("User not found"));

        if (repositoryRepository.existsByUrlAndUser(
                request.getUrl(), user)) {
            throw new RuntimeException(
                    "Repository already added");
        }

        Repository repository = Repository.builder()
                .name(request.getName())
                .url(request.getUrl())
                .defaultBranch(request.getDefaultBranch())
                .user(user)
                .build();

        Repository saved = repositoryRepository.save(repository);

        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<RepositoryResponse> getRepositories(String email) {

        User user = userRepository.findByEmail(email)
                .orElseThrow(() ->
                        new RuntimeException("User not found"));

        return repositoryRepository.findByUser(user)
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional
    public void deleteRepository(Long id, String email) {

        User user = userRepository.findByEmail(email)
                .orElseThrow(() ->
                        new RuntimeException("User not found"));

        Repository repository = repositoryRepository
                .findById(id)
                .orElseThrow(() ->
                        new RuntimeException("Repository not found"));

        if (!repository.getUser().getId().equals(user.getId())) {
            throw new RuntimeException(
                    "You cannot delete another user's repository");
        }

        repositoryRepository.delete(repository);
    }

    private RepositoryResponse toResponse(Repository repository) {
        return new RepositoryResponse(
                repository.getId(),
                repository.getName(),
                repository.getUrl(),
                repository.getDefaultBranch()
        );
    }
}