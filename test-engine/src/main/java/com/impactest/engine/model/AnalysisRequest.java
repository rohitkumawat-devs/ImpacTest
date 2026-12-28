package com.impactest.engine.model;

public record AnalysisRequest(
    String repoPath,
    String baseRef,
    String targetRef,
    boolean executeTests,
    Integer timeoutSeconds
) {
    public static final int DEFAULT_TIMEOUT_SECONDS = 300;

    public int effectiveTimeoutSeconds() {
        return (timeoutSeconds != null && timeoutSeconds > 0)
                ? timeoutSeconds
                : DEFAULT_TIMEOUT_SECONDS;
    }
}
