package com.impactest.backend.service;

import com.impactest.backend.config.SandboxExecutionProperties;
import com.impactest.backend.dto.AnalysisRequest;
import com.impactest.backend.dto.AnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse.ChangedFile;
import com.impactest.backend.engine.EngineAnalysisResponse.ChangedFile.ChangeType;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge.RelationshipType;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest.Priority;
import com.impactest.backend.engine.EngineAnalysisResponse.Summary;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
import com.impactest.backend.engine.EngineExecutionException;
import com.impactest.backend.entity.Analysis;
import com.impactest.backend.entity.AnalysisResult;
import com.impactest.backend.entity.AnalysisStatus;
import com.impactest.backend.entity.Repository;
import com.impactest.backend.entity.User;
import com.impactest.backend.repository.AnalysisRepository;
import com.impactest.backend.repository.AnalysisResultRepository;
import com.impactest.backend.repository.RepositoryRepository;
import com.impactest.backend.repository.UserRepository;
import com.impactest.backend.service.AnalysisExecutionCoordinator.AnalysisJob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@SpringBootTest
class AnalysisIntegrationFlowTest {

    @Autowired
    private AnalysisService analysisService;

    @Autowired
    private AnalysisStateService analysisStateService;

    @Autowired
    private AnalysisExecutionCoordinator analysisExecutionCoordinator;

    @Autowired
    private AnalysisRepository analysisRepository;

    @Autowired
    private AnalysisResultRepository analysisResultRepository;

    @Autowired
    private RepositoryRepository repositoryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RepositoryWorkspaceService repositoryWorkspaceService;

    @MockitoBean
    private EngineExecutionService engineExecutionService;

    @MockitoBean
    private DockerSandboxExecutor dockerSandboxExecutor;

    @TempDir
    Path tempDir;

    private User owner;
    private User otherUser;
    private Repository ownerRepo;
    private Authentication ownerAuth;
    private Authentication otherAuth;

    @BeforeEach
    void setUp() {
        analysisResultRepository.deleteAll();
        analysisRepository.deleteAll();
        repositoryRepository.deleteAll();
        userRepository.deleteAll();

        owner = userRepository.save(User.builder()
                .name("Owner")
                .email("owner@example.com")
                .password("hashed-password")
                .build());

        otherUser = userRepository.save(User.builder()
                .name("Other")
                .email("other@example.com")
                .password("hashed-password")
                .build());

        ownerRepo = repositoryRepository.save(Repository.builder()
                .name("demo-repo")
                .url("https://github.com/octocat/Hello-World.git")
                .defaultBranch("main")
                .user(owner)
                .build());

        ownerAuth = new UsernamePasswordAuthenticationToken(owner.getEmail(), null, List.of());
        otherAuth = new UsernamePasswordAuthenticationToken(otherUser.getEmail(), null, List.of());
    }

    @Test
    void shouldRejectMissingRepositoryAndWrongOwnerWithoutInvokingWorkspaceOrEngine() {
        AnalysisRequest missingRepoRequest = buildRequest(99999L, "main", "feature/test");
        ResponseStatusException notFound = assertThrows(
                ResponseStatusException.class,
                () -> analysisService.createAnalysis(missingRepoRequest, ownerAuth));
        assertEquals(HttpStatus.NOT_FOUND, notFound.getStatusCode());

        AnalysisRequest foreignRepoRequest = buildRequest(ownerRepo.getId(), "main", "feature/test");
        ResponseStatusException forbidden = assertThrows(
                ResponseStatusException.class,
                () -> analysisService.createAnalysis(foreignRepoRequest, otherAuth));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());

        assertEquals(0, analysisRepository.count());
        verifyNoInteractions(repositoryWorkspaceService, engineExecutionService);
    }

    @Test
    void shouldAcceptValidGitRefsAndRejectInvalidRefs() {
        List<String> validRefs = List.of(
                "main",
                "feature/user-auth",
                "release/v1.2.3",
                "v1.0.0-rc.1",
                "origin/feature/x",
                "refs/tags/v1.0",
                "hotfix/JIRA_123+patch",
                "user@team"
        );

        when(repositoryWorkspaceService.cloneRepository(any(), any()))
                .thenReturn(tempDir.resolve("workspace"));
        when(engineExecutionService.executeAnalysis(any()))
                .thenReturn(sampleSuccessResponse());

        for (String ref : validRefs) {
            AnalysisResponse created = analysisService.createAnalysis(
                    buildRequest(ownerRepo.getId(), "main", ref), ownerAuth);
            AnalysisResponse finished = waitForTerminalStatus(created.getId(), ownerAuth);
            assertEquals(AnalysisStatus.COMPLETED, finished.getStatus(), "Expected valid ref: " + ref);
        }

        List<String> invalidRefs = List.of(
                "--upload-pack=evil",
                "main..dev",
                "bad ref",
                "foo^",
                "branch.lock",
                "a/.hidden",
                "a/b.lock/c",
                "/leading",
                "trailing/",
                "a//b",
                "foo\\bar",
                "@",
                "foo@{0}",
                "foo."
        );

        long countBefore = analysisRepository.count();
        for (String badRef : invalidRefs) {
            ResponseStatusException bad = assertThrows(
                    ResponseStatusException.class,
                    () -> analysisService.createAnalysis(
                            buildRequest(ownerRepo.getId(), "main", badRef), ownerAuth),
                    "Expected invalid ref to be rejected: " + badRef);
            assertEquals(HttpStatus.BAD_REQUEST, bad.getStatusCode());
        }
        assertEquals(countBefore, analysisRepository.count());
    }

    @Test
    void shouldRunPostCommitOutsideTransactionPersistResultsAndCleanWorkspace() throws Exception {
        EngineAnalysisResponse engineResponse = sampleSuccessResponse();
        Path fakeWorkspace = tempDir.resolve("cloned-repo");

        AtomicBoolean txActiveDuringClone = new AtomicBoolean(true);
        AtomicBoolean txActiveDuringEngine = new AtomicBoolean(true);
        AtomicReference<AnalysisStatus> statusVisibleDuringClone = new AtomicReference<>();
        AtomicReference<String> capturedWorkspaceKey = new AtomicReference<>();
        AtomicReference<EngineAnalysisRequest> capturedEngineRequest = new AtomicReference<>();

        when(repositoryWorkspaceService.cloneRepository(eq(ownerRepo.getUrl()), any()))
                .thenAnswer(invocation -> {
                    txActiveDuringClone.set(TransactionSynchronizationManager.isActualTransactionActive());
                    String workspaceKey = invocation.getArgument(1);
                    capturedWorkspaceKey.set(workspaceKey);
                    long id = Long.parseLong(workspaceKey.substring("analysis-".length()));
                    statusVisibleDuringClone.set(
                            analysisRepository.findById(id).map(Analysis::getStatus).orElse(null));
                    return fakeWorkspace;
                });

        when(engineExecutionService.executeAnalysis(any(EngineAnalysisRequest.class)))
                .thenAnswer(invocation -> {
                    txActiveDuringEngine.set(TransactionSynchronizationManager.isActualTransactionActive());
                    capturedEngineRequest.set(invocation.getArgument(0));
                    return engineResponse;
                });

        AnalysisResponse created = analysisService.createAnalysis(
                buildRequest(ownerRepo.getId(), "main", "feature/payments"), ownerAuth);

        assertEquals(AnalysisStatus.PENDING, created.getStatus());
        assertNull(created.getSummary());
        assertNull(created.getErrorMessage());

        AnalysisResponse detail = waitForTerminalStatus(created.getId(), ownerAuth);

        assertFalse(txActiveDuringClone.get(), "cloneRepository must NOT run inside a DB transaction.");
        assertFalse(txActiveDuringEngine.get(), "executeAnalysis must NOT run inside a DB transaction.");
        assertEquals(AnalysisStatus.RUNNING, statusVisibleDuringClone.get());
        assertEquals("analysis-" + created.getId(), capturedWorkspaceKey.get());

        EngineAnalysisRequest sentRequest = capturedEngineRequest.get();
        assertNotNull(sentRequest);
        assertEquals(fakeWorkspace.toString(), sentRequest.repoPath());
        assertEquals("main", sentRequest.baseRef());
        assertEquals("feature/payments", sentRequest.targetRef());
        assertFalse(sentRequest.executeTests(), "executeTests must default to false.");
        assertEquals(300, sentRequest.timeoutSeconds());

        assertEquals(AnalysisStatus.COMPLETED, detail.getStatus());
        assertNotNull(detail.getStartedAt());
        assertNotNull(detail.getCompletedAt());
        assertNull(detail.getErrorMessage());
        assertEquals(engineResponse.summary(), detail.getSummary());
        assertEquals(engineResponse.warnings(), detail.getWarnings());
        assertEquals(engineResponse.changedFiles(), detail.getChangedFiles());
        assertEquals(engineResponse.impactedClasses(), detail.getImpactedClasses());
        assertEquals(engineResponse.selectedTests(), detail.getSelectedTests());
        assertEquals(engineResponse.executionResults(), detail.getExecutionResults());
        assertEquals(engineResponse.dependencyEdges(), detail.getDependencyEdges());

        List<AnalysisResponse> list = analysisService.getAllAnalyses(ownerAuth);
        assertEquals(1, list.size());
        AnalysisResponse listItem = list.get(0);
        assertEquals(AnalysisStatus.COMPLETED, listItem.getStatus());
        assertEquals(engineResponse.summary(), listItem.getSummary());
        assertNull(listItem.getWarnings());
        assertNull(listItem.getChangedFiles());
        assertNull(listItem.getImpactedClasses());
        assertNull(listItem.getSelectedTests());
        assertNull(listItem.getExecutionResults());
        assertNull(listItem.getDependencyEdges());

        AnalysisResult storedResult = analysisResultRepository.findById(created.getId()).orElseThrow();
        EngineAnalysisResponse roundTripped = objectMapper.readValue(
                storedResult.getResultJson(), EngineAnalysisResponse.class);
        assertEquals(engineResponse, roundTripped);

        verify(repositoryWorkspaceService, timeout(5000)).deleteWorkspace("analysis-" + created.getId());

        ResponseStatusException crossUser = assertThrows(
                ResponseStatusException.class,
                () -> analysisService.getAnalysisById(created.getId(), otherAuth));
        assertEquals(HttpStatus.NOT_FOUND, crossUser.getStatusCode());
    }

    @Test
    void shouldMarkFailedAndCleanWorkspaceOnCloneFailure() {
        when(repositoryWorkspaceService.cloneRepository(eq(ownerRepo.getUrl()), any()))
                .thenThrow(new IllegalStateException("Git clone failed: network unreachable"));

        AnalysisResponse created = analysisService.createAnalysis(
                buildRequest(ownerRepo.getId(), "main", "develop"), ownerAuth);

        AnalysisResponse finished = waitForTerminalStatus(created.getId(), ownerAuth);

        assertEquals(AnalysisStatus.FAILED, finished.getStatus());
        assertNotNull(finished.getStartedAt());
        assertNotNull(finished.getCompletedAt());
        assertTrue(finished.getErrorMessage().contains("network unreachable"));
        assertNull(finished.getSummary());
        assertTrue(analysisResultRepository.findById(created.getId()).isEmpty());

        verifyNoInteractions(engineExecutionService);
        verify(repositoryWorkspaceService, timeout(5000)).deleteWorkspace("analysis-" + created.getId());
    }

    @Test
    void shouldMarkFailedWithBoundedMessageAndCleanWorkspaceOnEngineFailure() {
        when(repositoryWorkspaceService.cloneRepository(eq(ownerRepo.getUrl()), any()))
                .thenReturn(tempDir.resolve("workspace"));
        String hugeMessage = "Engine failure: " + "E".repeat(3000);
        when(engineExecutionService.executeAnalysis(any()))
                .thenThrow(new EngineExecutionException(hugeMessage, 1, null, "output"));

        AnalysisResponse created = analysisService.createAnalysis(
                buildRequest(ownerRepo.getId(), "main", "develop"), ownerAuth);

        AnalysisResponse finished = waitForTerminalStatus(created.getId(), ownerAuth);

        assertEquals(AnalysisStatus.FAILED, finished.getStatus());
        assertNotNull(finished.getStartedAt());
        assertNotNull(finished.getCompletedAt());
        assertNotNull(finished.getErrorMessage());
        assertTrue(finished.getErrorMessage().length() <= 2000);
        assertTrue(finished.getErrorMessage().endsWith("... [truncated]"));

        verify(repositoryWorkspaceService, timeout(5000)).deleteWorkspace("analysis-" + created.getId());
    }

    @Test
    void shouldMarkFailedWhenExecutorRejectsAfterCommit() {
        TaskExecutor rejectingExecutor = task -> {
            throw new RejectedExecutionException("queue full");
        };
        AnalysisExecutionCoordinator rejectingCoordinator = new AnalysisExecutionCoordinator(
                rejectingExecutor,
                analysisStateService,
                repositoryWorkspaceService,
                engineExecutionService,
                dockerSandboxExecutor,
                new SandboxExecutionProperties(),
                false,
                300);

        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Long analysisId = txTemplate.execute(status -> {
            Analysis saved = analysisRepository.save(Analysis.builder()
                    .repository(ownerRepo)
                    .baseBranch("main")
                    .targetBranch("develop")
                    .status(AnalysisStatus.PENDING)
                    .build());
            rejectingCoordinator.scheduleAfterCommit(new AnalysisJob(
                    saved.getId(),
                    ownerRepo.getUrl(),
                    saved.getBaseBranch(),
                    saved.getTargetBranch()));
            return saved.getId();
        });

        Analysis afterRejection = analysisRepository.findById(analysisId).orElseThrow();
        assertEquals(AnalysisStatus.FAILED, afterRejection.getStatus());
        assertNull(afterRejection.getStartedAt());
        assertNotNull(afterRejection.getCompletedAt());
        assertTrue(afterRejection.getErrorMessage().contains("queue is full"));
        verifyNoInteractions(repositoryWorkspaceService, engineExecutionService);
    }

    @Test
    void shouldNotReExecuteAlreadyRunningOrCompletedAnalysis() {
        Analysis running = analysisRepository.save(Analysis.builder()
                .repository(ownerRepo)
                .baseBranch("main")
                .targetBranch("develop")
                .status(AnalysisStatus.RUNNING)
                .startedAt(LocalDateTime.now())
                .build());

        Analysis completed = analysisRepository.save(Analysis.builder()
                .repository(ownerRepo)
                .baseBranch("main")
                .targetBranch("release/1.0")
                .status(AnalysisStatus.COMPLETED)
                .startedAt(LocalDateTime.now())
                .completedAt(LocalDateTime.now())
                .build());

        analysisExecutionCoordinator.runAnalysis(new AnalysisJob(
                running.getId(), ownerRepo.getUrl(), "main", "develop"));
        analysisExecutionCoordinator.runAnalysis(new AnalysisJob(
                completed.getId(), ownerRepo.getUrl(), "main", "release/1.0"));

        analysisStateService.markFailed(completed.getId(), "should not overwrite");

        assertEquals(AnalysisStatus.COMPLETED,
                analysisRepository.findById(completed.getId()).orElseThrow().getStatus());
        assertNull(analysisRepository.findById(completed.getId()).orElseThrow().getErrorMessage());
        verifyNoInteractions(repositoryWorkspaceService, engineExecutionService);
    }

    @Test
    void shouldDeleteReadOnlyGitFilesInWorkspace() throws Exception {
        RepositoryWorkspaceService realWorkspaceService =
                new RepositoryWorkspaceService(tempDir.toString());

        Path workspaceDir = tempDir.resolve("analysis-99");
        Path packFile = workspaceDir.resolve(".git").resolve("objects").resolve("pack").resolve("pack-abc.idx");
        Files.createDirectories(packFile.getParent());
        Files.writeString(packFile, "readonly-git-object");
        assertTrue(packFile.toFile().setReadOnly());

        realWorkspaceService.deleteWorkspace("analysis-99");

        assertFalse(Files.exists(packFile), "Read-only .git file should be deleted.");
        assertFalse(Files.exists(workspaceDir), "Workspace directory should be deleted.");
    }

    @Test
    void shouldDeserializeLegacyStoredResultWithoutDependencyEdges() {
        Analysis analysis = analysisRepository.save(Analysis.builder()
                .repository(ownerRepo)
                .baseBranch("main")
                .targetBranch("release")
                .status(AnalysisStatus.COMPLETED)
                .totalTestClasses(1)
                .selectedTestCount(1)
                .skippedTestCount(0)
                .passedTests(1)
                .failedTests(0)
                .executionTimeMs(25L)
                .startedAt(LocalDateTime.now())
                .completedAt(LocalDateTime.now())
                .build());

        String legacyJson = """
                {
                  "status": "SUCCESS",
                  "errorMessage": null,
                  "warnings": [],
                  "changedFiles": [{"filePath": "src/main/java/App.java", "changeType": "MODIFIED", "oldFilePath": null}],
                  "impactedClasses": {"com.example.App": 0, "com.example.AppTest": 1},
                  "selectedTests": [{"testClass": "com.example.AppTest", "priority": "HIGH", "dependencyDistance": 1, "reason": "direct"}],
                  "executionResults": [{"testClass": "com.example.AppTest", "status": "PASSED", "testsRun": 1, "failures": 0, "errors": 0, "skipped": 0, "executionTimeMs": 25, "errorMessage": null}],
                  "summary": {"totalTestClassesInRepo": 1, "selectedTestCount": 1, "skippedTestCount": 0, "passedTests": 1, "failedTests": 0, "totalExecutionTimeMs": 25}
                }
                """;
        analysisResultRepository.save(AnalysisResult.builder()
                .analysis(analysis)
                .resultJson(legacyJson)
                .build());

        AnalysisResponse detail = analysisService.getAnalysisById(analysis.getId(), ownerAuth);
        assertEquals(AnalysisStatus.COMPLETED, detail.getStatus());
        assertNull(detail.getDependencyEdges());
        assertEquals(1, detail.getSelectedTests().size());
        assertEquals(1, detail.getImpactedClasses().get("com.example.AppTest"));
    }

    private AnalysisResponse waitForTerminalStatus(Long analysisId, Authentication auth) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            AnalysisResponse current = analysisService.getAnalysisById(analysisId, auth);
            if (current.getStatus() == AnalysisStatus.COMPLETED
                    || current.getStatus() == AnalysisStatus.FAILED) {
                return current;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for analysis completion.");
            }
        }
        fail("Timed out waiting for analysis " + analysisId + " to reach terminal status.");
        return null;
    }

    private AnalysisRequest buildRequest(Long repoId, String base, String target) {
        AnalysisRequest request = new AnalysisRequest();
        request.setRepoId(repoId);
        request.setBase(base);
        request.setTarget(target);
        return request;
    }

    private EngineAnalysisResponse sampleSuccessResponse() {
        return new EngineAnalysisResponse(
                "SUCCESS",
                null,
                List.of("sample-warning"),
                List.of(new ChangedFile("src/main/java/Demo.java", ChangeType.MODIFIED, null)),
                Map.of("com.example.Demo", 0, "com.example.DemoTest", 1),
                List.of(new SelectedTest("com.example.DemoTest", Priority.HIGH, 1, "direct")),
                List.of(new TestExecutionResult(
                        "com.example.DemoTest", Status.SKIPPED, 0, 0, 0, 1, 0L, null)),
                new Summary(4, 1, 3, 0, 0, 15L),
                List.of(
                        new DependencyEdge("com.example.DemoTest", "com.example.Demo", RelationshipType.REFERENCE),
                        new DependencyEdge("com.example.Demo", "com.example.DemoSub", RelationshipType.SUBTYPE_PROPAGATION)
                )
        );
    }
}
