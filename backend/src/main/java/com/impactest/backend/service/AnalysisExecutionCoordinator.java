package com.impactest.backend.service;

import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Path;
import java.util.concurrent.RejectedExecutionException;

@Service
public class AnalysisExecutionCoordinator {

    private static final Logger log = LoggerFactory.getLogger(AnalysisExecutionCoordinator.class);

    private final TaskExecutor analysisTaskExecutor;
    private final AnalysisStateService analysisStateService;
    private final RepositoryWorkspaceService repositoryWorkspaceService;
    private final EngineExecutionService engineExecutionService;
    private final boolean executeTests;
    private final int timeoutSeconds;

    public AnalysisExecutionCoordinator(
            @Qualifier("analysisTaskExecutor") TaskExecutor analysisTaskExecutor,
            AnalysisStateService analysisStateService,
            RepositoryWorkspaceService repositoryWorkspaceService,
            EngineExecutionService engineExecutionService,
            @Value("${impactest.analysis.execute-tests:false}") boolean executeTests,
            @Value("${impactest.analysis.timeout-seconds:300}") int timeoutSeconds) {

        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("Analysis timeout seconds must be greater than zero.");
        }

        this.analysisTaskExecutor = analysisTaskExecutor;
        this.analysisStateService = analysisStateService;
        this.repositoryWorkspaceService = repositoryWorkspaceService;
        this.engineExecutionService = engineExecutionService;
        this.executeTests = executeTests;
        this.timeoutSeconds = timeoutSeconds;
    }

    public record AnalysisJob(
            Long analysisId,
            String repositoryUrl,
            String baseRef,
            String targetRef
    ) {
    }

    public void scheduleAfterCommit(AnalysisJob job) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            dispatch(job);
                        }
                    });
        } else {
            dispatch(job);
        }
    }

    private void dispatch(AnalysisJob job) {
        try {
            analysisTaskExecutor.execute(() -> runAnalysis(job));
        } catch (RejectedExecutionException exception) {
            log.warn("Rejected analysis {} because the executor queue is full.",
                    job.analysisId());
            safeMarkFailed(
                    job.analysisId(),
                    "Analysis execution queue is full. Please retry.");
        } catch (RuntimeException exception) {
            log.error("Failed to dispatch analysis {} to executor.",
                    job.analysisId(), exception);
            safeMarkFailed(
                    job.analysisId(),
                    "Unable to schedule analysis execution.");
        }
    }

    // Intentionally NOT @Transactional: clone and engine execution must never hold a DB connection.
    void runAnalysis(AnalysisJob job) {
        boolean started = false;
        try {
            started = analysisStateService.markRunning(job.analysisId());
        } catch (RuntimeException exception) {
            log.error("Failed to transition analysis {} to RUNNING.",
                    job.analysisId(), exception);
            safeMarkFailed(job.analysisId(), "Unable to start analysis execution.");
            return;
        }

        if (!started) {
            log.warn("Analysis {} was not in PENDING state; skipping execution.",
                    job.analysisId());
            return;
        }

        String workspaceKey = "analysis-" + job.analysisId();
        boolean completed = false;

        try {
            Path clonedPath = repositoryWorkspaceService.cloneRepository(
                    job.repositoryUrl(),
                    workspaceKey);

            EngineAnalysisRequest engineRequest = new EngineAnalysisRequest(
                    clonedPath.toString(),
                    job.baseRef(),
                    job.targetRef(),
                    executeTests,
                    timeoutSeconds);

            EngineAnalysisResponse engineResponse =
                    engineExecutionService.executeAnalysis(engineRequest);

            analysisStateService.markCompleted(job.analysisId(), engineResponse);
            completed = true;

        } catch (EngineExecutionException exception) {
            log.warn("Engine execution failed for analysis {}: {}",
                    job.analysisId(), exception.getMessage());
            if (!completed) {
                safeMarkFailed(job.analysisId(), exception.getMessage());
            }
        } catch (Exception exception) {
            log.error("Analysis {} failed unexpectedly: {}",
                    job.analysisId(), exception.getMessage(), exception);
            if (!completed) {
                safeMarkFailed(job.analysisId(), exception.getMessage());
            }
        } finally {
            safeDeleteWorkspace(workspaceKey, job.analysisId());
        }
    }

    private void safeMarkFailed(Long analysisId, String message) {
        try {
            analysisStateService.markFailed(analysisId, message);
        } catch (RuntimeException exception) {
            log.error("Failed to transition analysis {} to FAILED.", analysisId, exception);
        }
    }

    private void safeDeleteWorkspace(String workspaceKey, Long analysisId) {
        try {
            repositoryWorkspaceService.deleteWorkspace(workspaceKey);
        } catch (RuntimeException exception) {
            log.warn("Failed to clean up workspace {} for analysis {}: {}",
                    workspaceKey, analysisId, exception.getMessage());
        }
    }
}
