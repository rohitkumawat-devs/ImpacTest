package com.impactest.backend.service;

import com.impactest.backend.config.AiExplanationProperties;
import com.impactest.backend.dto.AnalysisExplanationResponse;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.service.AnalysisExplanationPromptBuilder.PromptPayload;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates on-demand, read-only explanations of stored analysis results using
 * Google Gemini via Spring AI. Has no access to test execution, Docker sandbox,
 * engine invocation, or database write operations.
 */
@Service
public class AnalysisExplanationService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisExplanationService.class);

    static final String DISCLAIMER =
            "AI-generated explanation based solely on stored analysis metadata. "
                    + "It explains results and never selects, skips, or executes tests.";

    private static final int MAX_FIELD_CHARS = 8_000;
    private static final int MAX_LOG_DETAIL_CHARS = 240;
    private static final Pattern GOOGLE_API_KEY_PATTERN = Pattern.compile("AIza[A-Za-z0-9_\\-]{10,}");
    private static final Pattern QUERY_KEY_PATTERN = Pattern.compile("(?i)(key=)[^&\\s\"']+");
    private static final Pattern BEARER_PATTERN = Pattern.compile("(?i)(bearer\\s+)\\S+");
    private static final Pattern HTTP_STATUS_PATTERN =
            Pattern.compile("(?i)(?:http\\s+status|status\\s*code|status|^)\\s*[:=]?\\s*([45]\\d{2})\\b");

    private record ParsedExplanation(String why, String changed, String impact, String failure) {
    }

    private final AnalysisService analysisService;
    private final AiExplanationProperties properties;
    private final AnalysisExplanationPromptBuilder promptBuilder;
    private final ObjectProvider<ChatModel> chatModelProvider;
    private final ObjectMapper objectMapper;
    private final String apiKey;
    private final String configuredModel;
    private final ExecutorService callExecutor;

    @Autowired
    public AnalysisExplanationService(
            AnalysisService analysisService,
            AiExplanationProperties properties,
            AnalysisExplanationPromptBuilder promptBuilder,
            ObjectProvider<ChatModel> chatModelProvider,
            ObjectMapper objectMapper,
            @Value("${spring.ai.google.genai.api-key:}") String apiKey,
            @Value("${spring.ai.google.genai.chat.model:${spring.ai.google.genai.chat.options.model:}}") String configuredModel) {
        this.analysisService = analysisService;
        this.properties = properties;
        this.promptBuilder = promptBuilder;
        this.chatModelProvider = chatModelProvider;
        this.objectMapper = objectMapper;
        this.apiKey = apiKey;
        this.configuredModel = configuredModel;
        this.callExecutor = Executors.newVirtualThreadPerTaskExecutor();
    }

    public AnalysisExplanationResponse explainAnalysis(Long analysisId, Authentication authentication) {
        validateConfiguration();

        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI chat model is unavailable. Ensure spring.ai.model.chat=google-genai is configured.");
        }

        // Reuse existing ownership, authentication, and 404 checks.
        AnalysisResponse analysis = analysisService.getAnalysisById(analysisId, authentication);

        AnalysisStatus status = analysis.getStatus();
        if (status == AnalysisStatus.PENDING || status == AnalysisStatus.RUNNING) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Analysis is still " + status.name()
                            + ". Explanations are available only after completion or failure.");
        }
        if (status != AnalysisStatus.COMPLETED && status != AnalysisStatus.FAILED) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Explanations are not available for analysis status: " + status);
        }

        PromptPayload payload = promptBuilder.build(analysis, properties.getMaxPromptChars());
        String rawResponse = invokeModelWithTimeout(chatModel, payload, analysisId);
        ParsedExplanation parsed = parseAndValidateResponse(rawResponse, analysisId);

        return new AnalysisExplanationResponse(
                analysis.getId(),
                configuredModel.trim(),
                Instant.now(),
                parsed.why(),
                parsed.changed(),
                parsed.impact(),
                parsed.failure(),
                DISCLAIMER
        );
    }

    private void validateConfiguration() {
        if (!properties.isEnabled()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI explanation feature is disabled (impactest.ai.enabled=false).");
        }
        if (properties.getMaxPromptChars() <= 0 || properties.getTimeoutSeconds() <= 0) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI explanation configuration is invalid.");
        }
        if (isBlank(apiKey)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Gemini API key is not configured (GEMINI_API_KEY).");
        }
        if (isBlank(configuredModel)) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Gemini model is not configured (IMPACTEST_AI_MODEL). "
                            + "Set an eligible free-tier model verified in Google AI Studio.");
        }
    }

    private String invokeModelWithTimeout(ChatModel chatModel, PromptPayload payload, Long analysisId) {
        Prompt prompt = new Prompt(List.of(
                new SystemMessage(payload.systemInstruction()),
                new UserMessage(payload.userPrompt())
        ));

        long startNanos = System.nanoTime();
        Future<String> future = callExecutor.submit(() -> {
            ChatResponse response = chatModel.call(prompt);
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                return null;
            }
            return response.getResult().getOutput().getText();
        });

        try {
            String text = future.get(properties.getTimeoutSeconds(), TimeUnit.SECONDS);
            long elapsedMs = elapsedMillis(startNanos);
            log.info("AI explanation succeeded for analysis {} in {} ms (model={}).",
                    analysisId, elapsedMs, configuredModel.trim());
            return text;
        } catch (TimeoutException exception) {
            future.cancel(true);
            long elapsedMs = elapsedMillis(startNanos);
            log.warn("AI explanation timed out for analysis {} after {}s ({} ms, model={}).",
                    analysisId, properties.getTimeoutSeconds(), elapsedMs, configuredModel.trim());
            throw new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT,
                    "AI explanation request timed out.");
        } catch (InterruptedException exception) {
            future.cancel(true);
            long elapsedMs = elapsedMillis(startNanos);
            log.warn("AI explanation interrupted for analysis {} after {} ms.",
                    analysisId, elapsedMs);
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI explanation request was interrupted.");
        } catch (ExecutionException exception) {
            long elapsedMs = elapsedMillis(startNanos);
            Throwable cause = exception.getCause() != null ? exception.getCause() : exception;
            Integer httpStatus = extractHttpStatus(cause);
            String sanitizedDetail = sanitizeLogDetail(cause);
            log.warn("AI explanation provider call failed for analysis {} after {} ms (model={}, type={}, httpStatus={}, detail={}).",
                    analysisId,
                    elapsedMs,
                    configuredModel.trim(),
                    cause.getClass().getSimpleName(),
                    httpStatus != null ? httpStatus : "unknown",
                    sanitizedDetail);
            if (isQuotaOrRateLimitError(cause) || Integer.valueOf(429).equals(httpStatus)) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Gemini quota or rate limit exceeded. Please try again later.");
            }
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "AI explanation service is temporarily unavailable.");
        }
    }

    private long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private Integer extractHttpStatus(Throwable throwable) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth < 6) {
            // Works with com.google.genai.errors.ApiException (code()) without tight SDK coupling.
            try {
                Object code = cursor.getClass().getMethod("code").invoke(cursor);
                if (code instanceof Number number) {
                    int status = number.intValue();
                    if (status >= 100 && status <= 599) {
                        return status;
                    }
                }
            } catch (ReflectiveOperationException ignored) {
                // Not an exception exposing code().
            }
            String message = cursor.getMessage();
            if (message != null) {
                Matcher matcher = HTTP_STATUS_PATTERN.matcher(message);
                if (matcher.find()) {
                    return Integer.parseInt(matcher.group(1));
                }
            }
            cursor = cursor.getCause();
            depth++;
        }
        return null;
    }

    private String sanitizeLogDetail(Throwable throwable) {
        String raw = throwable.getMessage();
        if (isBlank(raw)) {
            return "no message";
        }
        String sanitized = raw;
        if (!isBlank(apiKey)) {
            sanitized = sanitized.replace(apiKey, "[REDACTED]");
        }
        sanitized = GOOGLE_API_KEY_PATTERN.matcher(sanitized).replaceAll("[REDACTED]");
        sanitized = QUERY_KEY_PATTERN.matcher(sanitized).replaceAll("$1[REDACTED]");
        sanitized = BEARER_PATTERN.matcher(sanitized).replaceAll("$1[REDACTED]");
        sanitized = sanitized.replace('\r', ' ').replace('\n', ' ').trim();
        if (sanitized.length() > MAX_LOG_DETAIL_CHARS) {
            return sanitized.substring(0, MAX_LOG_DETAIL_CHARS) + "... [truncated]";
        }
        return sanitized;
    }

    private ParsedExplanation parseAndValidateResponse(String rawResponse, Long analysisId) {
        if (isBlank(rawResponse)) {
            log.warn("AI explanation returned empty content for analysis {}.", analysisId);
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "AI explanation provider returned an empty response.");
        }

        String candidate = stripOptionalCodeFence(rawResponse.trim());
        JsonNode node;
        try {
            node = objectMapper.readTree(candidate);
        } catch (JacksonException exception) {
            log.warn("AI explanation returned malformed JSON for analysis {}.", analysisId);
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "AI explanation provider returned malformed JSON.");
        }

        if (node == null || !node.isObject()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "AI explanation provider did not return a JSON object.");
        }

        String why = requireBoundedText(node, "why");
        String changed = requireBoundedText(node, "changed");
        String impact = requireBoundedText(node, "impact");
        String failure = optionalBoundedText(node, "failure");

        return new ParsedExplanation(why, changed, impact, failure);
    }

    private String requireBoundedText(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isString() || isBlank(value.asString())) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "AI explanation response is missing required field: " + field + ".");
        }
        return boundField(value.asString().trim());
    }

    private String optionalBoundedText(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY,
                    "AI explanation field must be a string or null: " + field + ".");
        }
        String trimmed = value.asString().trim();
        return trimmed.isEmpty() ? null : boundField(trimmed);
    }

    private String boundField(String text) {
        return text.length() <= MAX_FIELD_CHARS ? text : text.substring(0, MAX_FIELD_CHARS);
    }

    private String stripOptionalCodeFence(String text) {
        if (!text.startsWith("```")) {
            return text;
        }
        int firstNewline = text.indexOf('\n');
        int lastFence = text.lastIndexOf("```");
        if (firstNewline > 0 && lastFence > firstNewline) {
            return text.substring(firstNewline + 1, lastFence).trim();
        }
        return text;
    }

    private boolean isQuotaOrRateLimitError(Throwable throwable) {
        Throwable cursor = throwable;
        int depth = 0;
        while (cursor != null && depth < 6) {
            String message = cursor.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("resource_exhausted")
                        || lower.contains("quota")
                        || lower.contains("rate limit")
                        || lower.contains("too many requests")
                        || lower.contains("429")) {
                    return true;
                }
            }
            cursor = cursor.getCause();
            depth++;
        }
        return false;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @PreDestroy
    public void shutdownExecutor() {
        callExecutor.shutdownNow();
    }
}
