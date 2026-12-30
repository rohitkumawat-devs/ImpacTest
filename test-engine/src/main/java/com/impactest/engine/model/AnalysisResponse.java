package com.impactest.engine.model;

import java.util.List;
import java.util.Map;

public record AnalysisResponse(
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
    public record Summary(
        int totalTestClassesInRepo,
        int selectedTestCount,
        int skippedTestCount,
        int passedTests,
        int failedTests,
        long totalExecutionTimeMs
    ) {
    }
}
