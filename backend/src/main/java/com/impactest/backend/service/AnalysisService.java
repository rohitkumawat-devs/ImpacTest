package com.impactest.backend.service;

import com.impactest.backend.dto.AnalysisRequest;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.AnalysisResult;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.entity.Repository;
import com.impactest.backend.entity.User;
import com.impactest.backend.repository.AnalysisRepository;
import com.impactest.backend.repository.AnalysisResultRepository;
import com.impactest.backend.repository.RepositoryRepository;
import com.impactest.backend.repository.UserRepository;
import com.impactest.backend.service.AnalysisExecutionCoordinator.AnalysisJob;

import lombok.RequiredArgsConstructor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisService.class);
    private static final int MAX_GIT_REF_LENGTH = 255;

    private final AnalysisRepository analysisRepository;
    private final AnalysisResultRepository analysisResultRepository;
    private final RepositoryRepository repositoryRepository;
    private final UserRepository userRepository;
    private final AnalysisExecutionCoordinator analysisExecutionCoordinator;
    private final ObjectMapper objectMapper;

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

        validateGitRef(request.getBase(), "base");
        validateGitRef(request.getTarget(), "target");

        Analysis analysis = Analysis.builder()
                .repository(repository)
                .baseBranch(request.getBase())
                .targetBranch(request.getTarget())
                .status(AnalysisStatus.PENDING)
                .build();

        Analysis saved = analysisRepository.save(analysis);

        analysisExecutionCoordinator.scheduleAfterCommit(new AnalysisJob(
                saved.getId(),
                repository.getUrl(),
                saved.getBaseBranch(),
                saved.getTargetBranch()
        ));

        return mapToSummaryResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<AnalysisResponse> getAllAnalyses(
            Authentication authentication) {

        User user = getAuthenticatedUser(authentication);

        return analysisRepository.findByRepository_User(user)
                .stream()
                .map(this::mapToSummaryResponse)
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

        Optional<AnalysisResult> result = analysisResultRepository.findById(analysis.getId());
        if (result.isEmpty()) {
            return mapToSummaryResponse(analysis);
        }

        EngineAnalysisResponse engineResponse = deserializeResult(analysis.getId(), result.get().getResultJson());
        return mapToDetailResponse(analysis, engineResponse);
    }

    private User getAuthenticatedUser(Authentication authentication) {
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "User not found"));
    }

    private void validateGitRef(String ref, String fieldName) {
        if (ref == null || ref.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid Git " + fieldName + " reference.");
        }
        if (ref.length() > MAX_GIT_REF_LENGTH
                || ref.startsWith("-")
                || ref.startsWith("/")
                || ref.endsWith("/")
                || ref.startsWith(".")
                || ref.endsWith(".")
                || ref.equals("@")
                || ref.contains("..")
                || ref.contains("@{")
                || ref.contains("//")
                || ref.contains("\\")
                || ref.endsWith(".lock")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid Git " + fieldName + " reference.");
        }
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c <= 0x20 || c == 0x7F
                    || c == '~' || c == '^' || c == ':'
                    || c == '?' || c == '*' || c == '[') {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Invalid Git " + fieldName + " reference.");
            }
        }
        for (String segment : ref.split("/")) {
            if (segment.isEmpty() || segment.startsWith(".") || segment.endsWith(".lock")) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Invalid Git " + fieldName + " reference.");
            }
        }
    }

    private EngineAnalysisResponse deserializeResult(Long analysisId, String resultJson) {
        try {
            return objectMapper.readValue(resultJson, EngineAnalysisResponse.class);
        } catch (JacksonException exception) {
            log.error("Failed to deserialize stored result JSON for analysis {}.", analysisId, exception);
            throw new ResponseStatusException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "Stored analysis result could not be read.");
        }
    }

    private AnalysisResponse mapToSummaryResponse(Analysis analysis) {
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
                .errorMessage(analysis.getErrorMessage())
                .summary(buildSummaryFromEntity(analysis))
                .build();
    }

    private AnalysisResponse mapToDetailResponse(
            Analysis analysis,
            EngineAnalysisResponse engineResponse) {

        EngineAnalysisResponse.Summary summary = buildSummaryFromEntity(analysis);
        if (summary == null && engineResponse != null) {
            summary = engineResponse.summary();
        }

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
                .errorMessage(analysis.getErrorMessage())
                .summary(summary)
                .warnings(engineResponse != null ? engineResponse.warnings() : null)
                .changedFiles(engineResponse != null ? engineResponse.changedFiles() : null)
                .impactedClasses(engineResponse != null ? engineResponse.impactedClasses() : null)
                .selectedTests(engineResponse != null ? engineResponse.selectedTests() : null)
                .executionResults(engineResponse != null ? engineResponse.executionResults() : null)
                .dependencyEdges(engineResponse != null ? engineResponse.dependencyEdges() : null)
                .build();
    }

    private EngineAnalysisResponse.Summary buildSummaryFromEntity(Analysis analysis) {
        if (analysis.getTotalTestClasses() == null
                && analysis.getSelectedTestCount() == null
                && analysis.getSkippedTestCount() == null
                && analysis.getPassedTests() == null
                && analysis.getFailedTests() == null
                && analysis.getExecutionTimeMs() == null) {
            return null;
        }
        return new EngineAnalysisResponse.Summary(
                analysis.getTotalTestClasses() != null ? analysis.getTotalTestClasses() : 0,
                analysis.getSelectedTestCount() != null ? analysis.getSelectedTestCount() : 0,
                analysis.getSkippedTestCount() != null ? analysis.getSkippedTestCount() : 0,
                analysis.getPassedTests() != null ? analysis.getPassedTests() : 0,
                analysis.getFailedTests() != null ? analysis.getFailedTests() : 0,
                analysis.getExecutionTimeMs() != null ? analysis.getExecutionTimeMs() : 0L
        );
    }
}