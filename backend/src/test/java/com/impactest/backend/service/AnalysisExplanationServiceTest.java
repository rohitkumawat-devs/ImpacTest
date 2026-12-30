package com.impactest.backend.service;

import com.impactest.backend.config.AiExplanationProperties;
import com.impactest.backend.dto.AnalysisExplanationResponse;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse.ChangedFile;
import com.impactest.backend.engine.EngineAnalysisResponse.ChangedFile.ChangeType;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge.RelationshipType;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest.Priority;
import com.impactest.backend.engine.EngineAnalysisResponse.Summary;
import com.impactest.backend.entity.AnalysisStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AnalysisExplanationServiceTest {

    private AnalysisService analysisService;
    private ChatModel chatModel;
    private ObjectProvider<ChatModel> chatModelProvider;
    private AiExplanationProperties properties;
    private AnalysisExplanationPromptBuilder promptBuilder;
    private ObjectMapper objectMapper;
    private Authentication auth;
    private AnalysisExplanationService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        analysisService = mock(AnalysisService.class);
        chatModel = mock(ChatModel.class);
        chatModelProvider = mock(ObjectProvider.class);
        when(chatModelProvider.getIfAvailable()).thenReturn(chatModel);

        properties = new AiExplanationProperties();
        properties.setEnabled(true);
        properties.setMaxPromptChars(12_000);
        properties.setTimeoutSeconds(5);

        objectMapper = new ObjectMapper();
        promptBuilder = new AnalysisExplanationPromptBuilder(objectMapper);
        auth = new UsernamePasswordAuthenticationToken("user@example.com", null, List.of());

        service = new AnalysisExplanationService(
                analysisService,
                properties,
                promptBuilder,
                chatModelProvider,
                objectMapper,
                "synthetic-test-key-never-real",
                "verified-free-tier-model"
        );
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdownExecutor();
        }
    }

    @Test
    void shouldRejectWhenFeatureDisabledWithoutCallingAnalysisOrModel() {
        properties.setEnabled(false);

        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class,
                () -> service.explainAnalysis(1L, auth));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
        assertTrue(ex.getReason().contains("disabled"));
        verifyNoInteractions(analysisService, chatModel);
    }

    @Test
    void shouldRejectWhenApiKeyModelOrChatModelBeanIsMissing() {
        AnalysisExplanationService noKey = new AnalysisExplanationService(
                analysisService, properties, promptBuilder, chatModelProvider, objectMapper, "   ", "verified-model");
        try {
            ResponseStatusException ex = assertThrows(
                    ResponseStatusException.class, () -> noKey.explainAnalysis(1L, auth));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
            assertTrue(ex.getReason().contains("GEMINI_API_KEY"));
        } finally {
            noKey.shutdownExecutor();
        }

        AnalysisExplanationService noModel = new AnalysisExplanationService(
                analysisService, properties, promptBuilder, chatModelProvider, objectMapper, "key", "");
        try {
            ResponseStatusException ex = assertThrows(
                    ResponseStatusException.class, () -> noModel.explainAnalysis(1L, auth));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
            assertTrue(ex.getReason().contains("IMPACTEST_AI_MODEL"));
        } finally {
            noModel.shutdownExecutor();
        }

        when(chatModelProvider.getIfAvailable()).thenReturn(null);
        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(1L, auth));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, ex.getStatusCode());
        verifyNoInteractions(analysisService, chatModel);
    }

    @Test
    void shouldPropagateOwnershipErrorsFromAnalysisService() {
        when(analysisService.getAnalysisById(42L, auth))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "Analysis not found"));

        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class,
                () -> service.explainAnalysis(42L, auth));

        assertEquals(HttpStatus.NOT_FOUND, ex.getStatusCode());
        verifyNoInteractions(chatModel);
    }

    @Test
    void shouldRejectPendingAndRunningAnalyses() {
        for (AnalysisStatus status : List.of(AnalysisStatus.PENDING, AnalysisStatus.RUNNING)) {
            when(analysisService.getAnalysisById(5L, auth))
                    .thenReturn(AnalysisResponse.builder().id(5L).status(status).build());

            ResponseStatusException ex = assertThrows(
                    ResponseStatusException.class,
                    () -> service.explainAnalysis(5L, auth));

            assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
            assertTrue(ex.getReason().contains(status.name()));
        }
        verifyNoInteractions(chatModel);
    }

    @Test
    void shouldGenerateValidatedExplanationWithoutMutatingResultsOrExecutingTests() {
        AnalysisResponse analysis = completedAnalysisWithoutExecution(18L);
        when(analysisService.getAnalysisById(18L, auth)).thenReturn(analysis);

        String aiJson = """
                {
                  "why": "AppTest was selected because it directly references App.",
                  "changed": "App.java was modified between 3aa304a and d77fbf2.",
                  "impact": "App is at distance 0 and AppTest is at distance 1 via REFERENCE.",
                  "failure": "Tests were not executed for this analysis run."
                }
                """;
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(aiJson)))));

        AnalysisExplanationResponse response = service.explainAnalysis(18L, auth);

        assertEquals(18L, response.analysisId());
        assertEquals("verified-free-tier-model", response.model());
        assertNotNull(response.generatedAt());
        assertEquals("AppTest was selected because it directly references App.", response.why());
        assertTrue(response.changed().contains("App.java"));
        assertTrue(response.impact().contains("REFERENCE"));
        assertTrue(response.failure().contains("not executed"));
        assertTrue(response.disclaimer().contains("never selects"));

        ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(1)).call(promptCaptor.capture());
        String userContent = promptCaptor.getValue().getInstructions().get(1).getText();
        assertTrue(userContent.contains("\"testsExecuted\":false"));
        assertFalse(userContent.contains("synthetic-test-key-never-real"));

        // Verify strictly read-only interaction with AnalysisService (no write calls exist).
        verify(analysisService, times(1)).getAnalysisById(18L, auth);
        verifyNoMoreInteractions(analysisService);
    }

    @Test
    void shouldAcceptOptionalCodeFenceAndNullFailure() {
        when(analysisService.getAnalysisById(19L, auth))
                .thenReturn(completedAnalysisWithoutExecution(19L));
        String fenced = """
                ```json
                {"why":"Reason","changed":"Change","impact":"Impact","failure":null}
                ```
                """;
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(fenced)))));

        AnalysisExplanationResponse response = service.explainAnalysis(19L, auth);
        assertEquals("Reason", response.why());
        assertNull(response.failure());
    }

    @Test
    void shouldFailWithBadGatewayOnMalformedOrEmptyResponse() {
        when(analysisService.getAnalysisById(20L, auth))
                .thenReturn(completedAnalysisWithoutExecution(20L));

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("not-json")))));
        ResponseStatusException malformed = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(20L, auth));
        assertEquals(HttpStatus.BAD_GATEWAY, malformed.getStatusCode());

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("{\"why\":\"only why\"}")))));
        ResponseStatusException missingField = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(20L, auth));
        assertEquals(HttpStatus.BAD_GATEWAY, missingField.getStatusCode());

        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("   ")))));
        ResponseStatusException empty = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(20L, auth));
        assertEquals(HttpStatus.BAD_GATEWAY, empty.getStatusCode());
    }

    @Test
    void shouldMapQuotaErrorTo429WithoutLeakingApiKey() {
        when(analysisService.getAnalysisById(21L, auth))
                .thenReturn(completedAnalysisWithoutExecution(21L));
        when(chatModel.call(any(Prompt.class)))
                .thenThrow(new RuntimeException("429 RESOURCE_EXHAUSTED quota exceeded for key synthetic-test-key-never-real"));

        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(21L, auth));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getStatusCode());
        assertFalse(ex.getReason().contains("synthetic-test-key-never-real"));
    }

    @Test
    void shouldMapProviderTimeoutTo504() {
        properties.setTimeoutSeconds(1);
        when(analysisService.getAnalysisById(22L, auth))
                .thenReturn(completedAnalysisWithoutExecution(22L));
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            Thread.sleep(5_000);
            return null;
        });

        ResponseStatusException ex = assertThrows(
                ResponseStatusException.class, () -> service.explainAnalysis(22L, auth));

        assertEquals(HttpStatus.GATEWAY_TIMEOUT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("timed out"));
    }

    private AnalysisResponse completedAnalysisWithoutExecution(Long id) {
        return AnalysisResponse.builder()
                .id(id)
                .repoName("simple-java-maven-app")
                .base("3aa304a")
                .target("d77fbf2")
                .status(AnalysisStatus.COMPLETED)
                .changedFiles(List.of(new ChangedFile("src/main/java/com/mycompany/app/App.java", ChangeType.MODIFIED, null)))
                .impactedClasses(Map.of("com.mycompany.app.App", 0, "com.mycompany.app.AppTest", 1))
                .selectedTests(List.of(new SelectedTest("com.mycompany.app.AppTest", Priority.HIGH, 1, "Directly depends on a changed class")))
                .dependencyEdges(List.of(new DependencyEdge("com.mycompany.app.AppTest", "com.mycompany.app.App", RelationshipType.REFERENCE)))
                .executionResults(List.of())
                .warnings(List.of())
                .summary(new Summary(1, 1, 0, 0, 0, 0L))
                .build();
    }
}
