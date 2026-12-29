package com.impactest.backend.service;

import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.AnalysisResult;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.repository.AnalysisRepository;
import com.impactest.backend.repository.AnalysisResultRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class AnalysisStateService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisStateService.class);
    private static final int MAX_ERROR_MESSAGE_LENGTH = 2000;
    private static final String TRUNCATION_SUFFIX = "... [truncated]";

    private final AnalysisRepository analysisRepository;
    private final AnalysisResultRepository analysisResultRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean markRunning(Long analysisId) {
        int updated = analysisRepository.transitionToRunning(
                analysisId,
                AnalysisStatus.PENDING,
                AnalysisStatus.RUNNING,
                LocalDateTime.now());
        return updated == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markCompleted(Long analysisId, EngineAnalysisResponse response) {
        if (response == null) {
            throw new IllegalArgumentException("Engine analysis response must not be null.");
        }

        Optional<Analysis> maybeAnalysis = analysisRepository.findById(analysisId);
        if (maybeAnalysis.isEmpty()) {
            log.warn("Cannot mark missing analysis {} as COMPLETED.", analysisId);
            return;
        }

        Analysis analysis = maybeAnalysis.get();
        if (analysis.getStatus() != AnalysisStatus.RUNNING) {
            log.warn("Skipping COMPLETED transition for analysis {} in status {}.",
                    analysisId, analysis.getStatus());
            return;
        }

        String serializedResult = objectMapper.writeValueAsString(response);

        analysis.setStatus(AnalysisStatus.COMPLETED);
        analysis.setCompletedAt(LocalDateTime.now());
        analysis.setErrorMessage(null);

        EngineAnalysisResponse.Summary summary = response.summary();
        if (summary != null) {
            analysis.setTotalTestClasses(summary.totalTestClassesInRepo());
            analysis.setSelectedTestCount(summary.selectedTestCount());
            analysis.setSkippedTestCount(summary.skippedTestCount());
            analysis.setPassedTests(summary.passedTests());
            analysis.setFailedTests(summary.failedTests());
            analysis.setExecutionTimeMs(summary.totalExecutionTimeMs());
        }

        analysisRepository.save(analysis);

        AnalysisResult result = analysisResultRepository.findById(analysisId)
                .orElseGet(() -> AnalysisResult.builder().analysis(analysis).build());
        result.setResultJson(serializedResult);
        analysisResultRepository.save(result);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(Long analysisId, String rawErrorMessage) {
        Optional<Analysis> maybeAnalysis = analysisRepository.findById(analysisId);
        if (maybeAnalysis.isEmpty()) {
            log.warn("Cannot mark missing analysis {} as FAILED.", analysisId);
            return;
        }

        Analysis analysis = maybeAnalysis.get();
        if (analysis.getStatus() != AnalysisStatus.PENDING
                && analysis.getStatus() != AnalysisStatus.RUNNING) {
            log.warn("Skipping FAILED transition for analysis {} in terminal status {}.",
                    analysisId, analysis.getStatus());
            return;
        }

        analysis.setStatus(AnalysisStatus.FAILED);
        analysis.setCompletedAt(LocalDateTime.now());
        analysis.setErrorMessage(sanitizeErrorMessage(rawErrorMessage));
        analysisRepository.save(analysis);
    }

    static String sanitizeErrorMessage(String rawErrorMessage) {
        if (rawErrorMessage == null || rawErrorMessage.isBlank()) {
            return "Analysis failed.";
        }
        String trimmed = rawErrorMessage.trim();
        if (trimmed.length() <= MAX_ERROR_MESSAGE_LENGTH) {
            return trimmed;
        }
        int keepLength = MAX_ERROR_MESSAGE_LENGTH - TRUNCATION_SUFFIX.length();
        return trimmed.substring(0, keepLength) + TRUNCATION_SUFFIX;
    }
}
