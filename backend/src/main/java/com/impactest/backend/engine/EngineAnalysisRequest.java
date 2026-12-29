package com.impactest.backend.engine;

/**
 * Request payload written to the JSON file passed to {@code test-engine.jar --input}.
 * Kept separate from the REST API DTOs in {@code com.impactest.backend.dto}.
 */
public record EngineAnalysisRequest(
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
