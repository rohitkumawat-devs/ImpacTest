package com.impactest.backend.engine;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * Response payload read from the JSON file written by {@code test-engine.jar --output}.
 * Kept separate from the REST API DTOs in {@code com.impactest.backend.dto}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EngineAnalysisResponse(
        String status,
        String errorMessage,
        List<String> warnings,
        List<ChangedFile> changedFiles,
        Map<String, Integer> impactedClasses,
        List<SelectedTest> selectedTests,
        List<TestExecutionResult> executionResults,
        Summary summary,
        List<DependencyEdge> dependencyEdges
) {
    /**
     * Backward-compatible convenience constructor for tests or callers that do
     * not specify dependency edges.
     */
    public EngineAnalysisResponse(
            String status,
            String errorMessage,
            List<String> warnings,
            List<ChangedFile> changedFiles,
            Map<String, Integer> impactedClasses,
            List<SelectedTest> selectedTests,
            List<TestExecutionResult> executionResults,
            Summary summary
    ) {
        this(status, errorMessage, warnings, changedFiles, impactedClasses,
                selectedTests, executionResults, summary, null);
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChangedFile(
            String filePath,
            ChangeType changeType,
            String oldFilePath
    ) {
        public enum ChangeType {
            ADDED,
            MODIFIED,
            DELETED,
            RENAMED
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SelectedTest(
            String testClass,
            Priority priority,
            int dependencyDistance,
            String reason
    ) {
        public enum Priority {
            HIGH,
            MEDIUM,
            LOW
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TestExecutionResult(
            String testClass,
            Status status,
            int testsRun,
            int failures,
            int errors,
            int skipped,
            long executionTimeMs,
            String errorMessage
    ) {
        public enum Status {
            PASSED,
            FAILED,
            ERROR,
            SKIPPED
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Summary(
            int totalTestClassesInRepo,
            int selectedTestCount,
            int skippedTestCount,
            int passedTests,
            int failedTests,
            long totalExecutionTimeMs
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DependencyEdge(
            String source,
            String target,
            RelationshipType relationshipType
    ) {
        public enum RelationshipType {
            IMPORT,
            REFERENCE,
            SUPERTYPE,
            SUBTYPE_PROPAGATION,
            IMPL_CONVENTION,
            REMOVED_OR_RENAMED
        }
    }
}
