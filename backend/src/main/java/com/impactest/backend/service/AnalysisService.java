package com.impactest.backend.service;

import com.impactest.backend.dto.AnalysisRequest;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.entity.Repository;
import com.impactest.backend.entity.User;
import com.impactest.backend.repository.AnalysisRepository;
import com.impactest.backend.repository.RepositoryRepository;
import com.impactest.backend.repository.UserRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@RequiredArgsConstructor
public class AnalysisService {

    private final AnalysisRepository analysisRepository;
    private final RepositoryRepository repositoryRepository;
    private final UserRepository userRepository;

    @Transactional
    public AnalysisResponse createAnalysis(
            AnalysisRequest request,
            Authentication authentication) {

        User user = getAuthenticatedUser(authentication);

        Repository repository = repositoryRepository
                .findById(request.getRepoId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Repository not found"));

        if (!repository.getUser().getId().equals(user.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "You do not own this repository");
        }

        Analysis analysis = Analysis.builder()
                .repository(repository)
                .baseBranch(request.getBase())
                .targetBranch(request.getTarget())
                .status(AnalysisStatus.PENDING)
                .build();

        Analysis saved = analysisRepository.save(analysis);

        return mapToResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<AnalysisResponse> getAllAnalyses(
            Authentication authentication) {

        User user = getAuthenticatedUser(authentication);

        return analysisRepository.findByRepository_User(user)
                .stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public AnalysisResponse getAnalysisById(
            Long id,
            Authentication authentication) {

        User user = getAuthenticatedUser(authentication);

        Analysis analysis = analysisRepository
                .findByIdAndRepository_User(id, user)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Analysis not found"));

        return mapToResponse(analysis);
    }

    private User getAuthenticatedUser(Authentication authentication) {
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "User not found"));
    }

    private AnalysisResponse mapToResponse(Analysis analysis) {

        return AnalysisResponse.builder()
                .id(analysis.getId())
                .repoId(analysis.getRepository().getId())
                .repoName(analysis.getRepository().getName())
                .base(analysis.getBaseBranch())
                .target(analysis.getTargetBranch())
                .status(analysis.getStatus())
                .createdAt(analysis.getCreatedAt())
                .startedAt(analysis.getStartedAt())
                .completedAt(analysis.getCompletedAt())
                .build();
    }
}