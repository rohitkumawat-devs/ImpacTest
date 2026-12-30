package com.impactest.backend.service;

import com.impactest.backend.config.SandboxExecutionProperties;
import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse.Summary;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

@Service
public class AnalysisExecutionCoordinator {

    private static final Logger log = LoggerFactory.getLogger(AnalysisExecutionCoordinator.class);

    private final TaskExecutor analysisTaskExecutor;
    private final AnalysisStateService analysisStateService;
    private final RepositoryWorkspaceService repositoryWorkspaceService;
    private final EngineExecutionService engineExecutionService;
    private final DockerSandboxExecutor dockerSandboxExecutor;
    private final SandboxExecutionProperties sandboxProperties;
    private final boolean executeTests;
    private final int timeoutSeconds;

    public AnalysisExecutionCoordinator(
            @Qualifier("analysisTaskExecutor") TaskExecutor analysisTaskExecutor,
            AnalysisStateService analysisStateService,
            RepositoryWorkspaceService repositoryWorkspaceService,
            EngineExecutionService engineExecutionService,
            DockerSandboxExecutor dockerSandboxExecutor,
            SandboxExecutionProperties sandboxProperties,
            @Value("${impactest.analysis.execute-tests:false}") boolean executeTests,
            @Value("${impactest.analysis.timeout-seconds:300}") int timeoutSeconds) {

        if (timeoutSeconds <= 0) {
            throw new IllegalArgumentException("Analysis timeout seconds must be greater than zero.");
        }

        this.analysisTaskExecutor = analysisTaskExecutor;
        this.analysisStateService = analysisStateService;
        this.repositoryWorkspaceService = repositoryWorkspaceService;
        this.engineExecutionService = engineExecutionService;
        this.dockerSandboxExecutor = dockerSandboxExecutor;
        this.sandboxProperties = sandboxProperties;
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

    // Intentionally NOT @Transactional: clone, engine, and Docker execution must never hold a DB connection.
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
        String execWorkspaceKey = workspaceKey + "-exec";
        boolean completed = false;

        try {
            Path clonedPath = repositoryWorkspaceService.cloneRepository(
                    job.repositoryUrl(),
                    workspaceKey);

            // Always pass executeTests=false to test-engine.jar: untrusted tests must never run on host.
            EngineAnalysisRequest engineRequest = new EngineAnalysisRequest(
                    clonedPath.toString(),
                    job.baseRef(),
                    job.targetRef(),
                    false,
                    timeoutSeconds);

            EngineAnalysisResponse engineResponse =
                    engineExecutionService.executeAnalysis(engineRequest);

            if (executeTests
                    && engineResponse.selectedTests() != null
                    && !engineResponse.selectedTests().isEmpty()) {
                engineResponse = runSelectedTestsInSandbox(
                        job, clonedPath, execWorkspaceKey, engineResponse);
            }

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
            safeDeleteWorkspace(execWorkspaceKey, job.analysisId());
            safeDeleteWorkspace(workspaceKey, job.analysisId());
        }
    }

    private EngineAnalysisResponse runSelectedTestsInSandbox(
            AnalysisJob job,
            Path clonedPath,
            String execWorkspaceKey,
            EngineAnalysisResponse selectionResponse) {

        if (!sandboxProperties.isEnabled()) {
            log.warn("Skipping test execution for analysis {}: impactest.sandbox.enabled=false.",
                    job.analysisId());
            List<String> warnings = new ArrayList<>(
                    selectionResponse.warnings() != null ? selectionResponse.warnings() : List.of());
            warnings.add("Test execution was requested, but Docker sandbox execution is disabled "
                    + "(impactest.sandbox.enabled=false). Tests were not executed.");
            return new EngineAnalysisResponse(
                    selectionResponse.status(),
                    selectionResponse.errorMessage(),
                    warnings,
                    selectionResponse.changedFiles(),
                    selectionResponse.impactedClasses(),
                    selectionResponse.selectedTests(),
                    List.of(),
                    selectionResponse.summary(),
                    selectionResponse.dependencyEdges()
            );
        }

        Path exportedWorkspace = repositoryWorkspaceService.exportCommitWorkspace(
                clonedPath,
                job.targetRef(),
                execWorkspaceKey);

        DockerSandboxExecutor.SandboxExecutionResult sandboxResult =
                dockerSandboxExecutor.executeSelectedTestsWithWarnings(
                        job.analysisId(),
                        exportedWorkspace,
                        selectionResponse.selectedTests(),
                        timeoutSeconds);

        return mergeExecutionResults(
                selectionResponse,
                sandboxResult.results(),
                sandboxResult.warnings());
    }

    static EngineAnalysisResponse mergeExecutionResults(
            EngineAnalysisResponse selectionResponse,
            List<TestExecutionResult> executionResults) {
        return mergeExecutionResults(selectionResponse, executionResults, List.of());
    }

    static EngineAnalysisResponse mergeExecutionResults(
            EngineAnalysisResponse selectionResponse,
            List<TestExecutionResult> executionResults,
            List<String> additionalWarnings) {

        List<TestExecutionResult> safeResults = (executionResults != null) ? executionResults : List.of();
        Summary baseSummary = selectionResponse.summary();

        int totalClasses = baseSummary != null ? baseSummary.totalTestClassesInRepo() : 0;
        int selectedCount = baseSummary != null
                ? baseSummary.selectedTestCount()
                : (selectionResponse.selectedTests() != null ? selectionResponse.selectedTests().size() : 0);
        int skippedCount = baseSummary != null
                ? baseSummary.skippedTestCount()
                : Math.max(0, totalClasses - selectedCount);

        int passed = (int) safeResults.stream().filter(r -> r.status() == Status.PASSED).count();
        int failed = (int) safeResults.stream()
                .filter(r -> r.status() == Status.FAILED || r.status() == Status.ERROR)
                .count();
        long totalTimeMs = safeResults.stream().mapToLong(TestExecutionResult::executionTimeMs).sum();

        Summary updatedSummary = new Summary(
                totalClasses,
                selectedCount,
                skippedCount,
                passed,
                failed,
                totalTimeMs
        );

        List<String> mergedWarnings = new ArrayList<>(
                selectionResponse.warnings() != null ? selectionResponse.warnings() : List.of());
        if (additionalWarnings != null) {
            mergedWarnings.addAll(additionalWarnings);
        }

        return new EngineAnalysisResponse(
                selectionResponse.status(),
                selectionResponse.errorMessage(),
                mergedWarnings,
                selectionResponse.changedFiles(),
                selectionResponse.impactedClasses(),
                selectionResponse.selectedTests(),
                safeResults,
                updatedSummary,
                selectionResponse.dependencyEdges()
        );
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
