package com.impactest.backend.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Configuration properties for optional Gemini-powered analysis explanations.
 * Disabled by default so no API key or external call is required to run ImpacTest.
 */
@Component
@ConfigurationProperties(prefix = "impactest.ai")
@Getter
@Setter
public class AiExplanationProperties {

    /** Enables POST /api/analyses/{id}/explanation when true with a valid key and model. */
    private boolean enabled = false;

    /** Maximum character length permitted for the serialized user prompt payload. */
    private int maxPromptChars = 12_000;

    /** Maximum time to wait for a Gemini response before failing with HTTP 504. */
    private int timeoutSeconds = 30;
}
