package com.impactest.engine.model;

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
