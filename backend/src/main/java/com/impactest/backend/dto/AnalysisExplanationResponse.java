package com.impactest.backend.dto;

import java.time.Instant;

/**
 * Structured AI-generated explanation for a completed or failed analysis.
 * Strictly informational: never alters deterministic test selection or execution.
 */
public record AnalysisExplanationResponse(
        Long analysisId,
        String model,
        Instant generatedAt,
        String why,
        String changed,
        String impact,
        String failure,
        String disclaimer
) {
}
