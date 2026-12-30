package com.impactest.backend.service;

import com.impactest.backend.config.SandboxExecutionProperties;
import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge.RelationshipType;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest.Priority;
import com.impactest.backend.engine.EngineAnalysisResponse.Summary;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
import com.impactest.backend.service.AnalysisExecutionCoordinator.AnalysisJob;
import com.impactest.backend.service.DockerSandboxExecutor.CommandOutcome;
import com.impactest.backend.service.DockerSandboxExecutor.SandboxExecutionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class DockerSandboxExecutorTest {

    private final SurefireReportParser reportParser = new SurefireReportParser();

    @TempDir
    Path tempDir;

    @Test
    void shouldFailClosedWhenSandboxDisabled() throws Exception {
        Path workspace = createProject("root", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);
        props.setEnabled(false);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            return new CommandOutcome(0, false, false, "");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                1L, workspace, List.of(selected("com.demo.AppTest")), 60);

        assertEquals(1, results.size());
        assertEquals(Status.ERROR, results.get(0).status());
        assertTrue(results.get(0).errorMessage().contains("disabled"));
        assertTrue(commands.isEmpty(), "Docker must not be invoked when sandbox is disabled.");
    }

    @Test
    void shouldFailClosedWhenMavenCacheMissingOrUnconfigured() throws Exception {
        Path workspace = createProject("root", true);
        SandboxExecutionProperties props = defaultEnabledProps(tempDir.resolve("missing-cache"));
        props.setMavenCachePath("");

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            return new CommandOutcome(0, false, false, "");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                2L, workspace, List.of(selected("com.demo.AppTest")), 60);

        assertEquals(Status.ERROR, results.get(0).status());
        assertTrue(results.get(0).errorMessage().contains("maven-cache-path"));
        assertTrue(commands.isEmpty());
    }

    @Test
    void shouldRejectMountPathContainingCommaToPreventOptionInjection() throws Exception {
        Path workspace = createProject("root", true);
        Path badCache = Files.createDirectories(tempDir.resolve("cache,readonly=false"));
        SandboxExecutionProperties props = defaultEnabledProps(badCache);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            return new CommandOutcome(0, false, false, "");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                3L, workspace, List.of(selected("com.demo.AppTest")), 60);

        assertEquals(Status.ERROR, results.get(0).status());
        assertTrue(results.get(0).errorMessage().contains("unsupported characters"));
        assertTrue(commands.isEmpty());
    }

    @Test
    void shouldFailClosedWhenDockerUnavailable() throws Exception {
        Path workspace = createProject("root", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        DockerSandboxExecutor ioFailureExecutor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            throw new IOException("Cannot run program docker");
        });
        List<TestExecutionResult> ioRes = ioFailureExecutor.executeSelectedTests(
                4L, workspace, List.of(selected("com.demo.AppTest")), 60);
        assertEquals(Status.ERROR, ioRes.get(0).status());
        assertTrue(ioRes.get(0).errorMessage().contains("unavailable"));

        DockerSandboxExecutor daemonDownExecutor = new DockerSandboxExecutor(props, reportParser, (cmd, t) ->
                new CommandOutcome(1, false, false, "Cannot connect to Docker daemon"));
        List<TestExecutionResult> daemonRes = daemonDownExecutor.executeSelectedTests(
                5L, workspace, List.of(selected("com.demo.AppTest")), 60);
        assertEquals(Status.ERROR, daemonRes.get(0).status());
        assertTrue(daemonRes.get(0).errorMessage().contains("unavailable"));
    }

    @Test
    void shouldFailClosedWhenSandboxImageMissing() throws Exception {
        Path workspace = createProject("root", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            if (cmd.contains("info")) {
                return new CommandOutcome(0, false, false, "29.9.2");
            }
            if (cmd.contains("inspect")) {
                return new CommandOutcome(1, false, false, "No such image");
            }
            fail("docker run must not execute when image is missing: " + cmd);
            return new CommandOutcome(1, false, false, "");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                6L, workspace, List.of(selected("com.demo.AppTest")), 60);
        assertEquals(Status.ERROR, results.get(0).status());
        assertTrue(results.get(0).errorMessage().contains("image not found"));
    }

    @Test
    void shouldRejectInvalidTestClassNamesAndTraversalModulePaths() throws Exception {
        Path workspace = createProject("root", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            return new CommandOutcome(0, false, false, "");
        });

        for (String bad : List.of(
                "com.demo.AppTest;id",
                "com.demo.*",
                "com.demo.AppTest#method",
                "../evil:com.demo.AppTest",
                "/abs:com.demo.AppTest",
                "missing-mod:com.demo.AppTest",
                "a:b:com.demo.AppTest",
                "-DskipTests")) {
            List<TestExecutionResult> results = executor.executeSelectedTests(
                    7L, workspace, List.of(selected(bad)), 60);
            assertEquals(Status.ERROR, results.get(0).status(), "Should reject: " + bad);
        }
        assertTrue(commands.isEmpty(), "Docker must not run for invalid test identifiers.");
    }

    @Test
    void shouldRunHardenedMultiModuleContainersParsePassAndCleanUp() throws Exception {
        Path workspace = Files.createDirectories(tempDir.resolve("multi-ws"));
        initModule(workspace, "mod-a");
        initModule(workspace, "mod-b");
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            if (cmd.contains("info")) {
                return new CommandOutcome(0, false, false, "29.9.2");
            }
            if (cmd.contains("inspect")) {
                return new CommandOutcome(0, false, false, "sha256:abc");
            }
            if (cmd.contains("run")) {
                String projectDir = cmd.get(cmd.size() - 2);
                String filter = cmd.get(cmd.size() - 1);
                if ("/workspace/mod-a".equals(projectDir)) {
                    assertEquals("com.a.AlphaTest", filter);
                    writeSurefireXml(workspace.resolve("mod-a"), "com.a.AlphaTest",
                            surefireXml("com.a.AlphaTest", 2, 0, 0, 0, "0.12", null));
                } else if ("/workspace/mod-b".equals(projectDir)) {
                    assertEquals("com.b.BetaTest", filter);
                    writeSurefireXml(workspace.resolve("mod-b"), "com.b.BetaTest",
                            surefireXml("com.b.BetaTest", 1, 0, 0, 0, "0.05", null));
                } else {
                    fail("Unexpected project dir: " + projectDir);
                }
                return new CommandOutcome(0, false, false, "");
            }
            if (cmd.contains("rm")) {
                return new CommandOutcome(0, false, false, "removed");
            }
            return new CommandOutcome(1, false, false, "unexpected");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                13L,
                workspace,
                List.of(selected("mod-a:com.a.AlphaTest"), selected("mod-b:com.b.BetaTest")),
                60);

        assertEquals(2, results.size());
        assertEquals("mod-a:com.a.AlphaTest", results.get(0).testClass());
        assertEquals(Status.PASSED, results.get(0).status());
        assertEquals(2, results.get(0).testsRun());
        assertEquals(120L, results.get(0).executionTimeMs());
        assertEquals("mod-b:com.b.BetaTest", results.get(1).testClass());
        assertEquals(Status.PASSED, results.get(1).status());

        List<List<String>> runCmds = commands.stream().filter(c -> c.contains("run")).toList();
        List<List<String>> rmCmds = commands.stream().filter(c -> c.contains("rm")).toList();
        assertEquals(2, runCmds.size());
        assertEquals(2, rmCmds.size(), "Container cleanup must run for every container.");

        for (List<String> cmd : runCmds) {
            assertTrue(cmd.contains("--rm"));
            assertTrue(cmd.contains("--network=none"));
            assertTrue(cmd.contains("--cpus=1.0"));
            assertTrue(cmd.contains("--memory=1024m"));
            assertTrue(cmd.contains("--memory-swap=1024m"));
            assertTrue(cmd.contains("--pids-limit=256"));
            assertTrue(cmd.contains("--user=1000:1000"));
            assertTrue(cmd.contains("--cap-drop=ALL"));
            assertTrue(cmd.contains("--security-opt=no-new-privileges:true"));
            assertTrue(cmd.contains("--read-only"));
            assertTrue(cmd.contains("impactest.managed=true"));
            assertTrue(cmd.contains("impactest.analysis-id=13"));
            assertTrue(cmd.stream().anyMatch(a -> a.contains("/tmp:rw,noexec,nosuid,size=256m")));
            assertTrue(cmd.stream().anyMatch(a -> a.contains("target=/m2-cache,readonly")));
            assertFalse(cmd.stream().anyMatch(a -> a.contains("docker.sock")));
            assertFalse(cmd.stream().anyMatch(a -> a.contains("DB_PASSWORD") || a.contains("JWT_SECRET")));
        }
    }

    @Test
    void shouldParseFailedTestResultAndMessage() throws Exception {
        Path workspace = createProject("fail-ws", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            if (cmd.contains("run")) {
                writeSurefireXml(workspace, "com.demo.CalcTest",
                        surefireXml("com.demo.CalcTest", 1, 1, 0, 0, "0.08",
                                "<failure message=\"expected 5 but was 4\">trace</failure>"));
                return new CommandOutcome(1, false, false, "");
            }
            return new CommandOutcome(0, false, false, "ok");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                14L, workspace, List.of(selected("com.demo.CalcTest")), 60);

        assertEquals(Status.FAILED, results.get(0).status());
        assertEquals(1, results.get(0).failures());
        assertEquals("expected 5 but was 4", results.get(0).errorMessage());
    }

    @Test
    void shouldHandleTimeoutAndCleanUpContainer() throws Exception {
        Path workspace = createProject("timeout-ws", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<String> removedNames = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            if (cmd.contains("run")) {
                return new CommandOutcome(-1, true, false, "hanging output");
            }
            if (cmd.contains("rm")) {
                removedNames.add(cmd.get(cmd.size() - 1));
                return new CommandOutcome(0, false, false, "");
            }
            return new CommandOutcome(0, false, false, "ok");
        });

        List<TestExecutionResult> results = executor.executeSelectedTests(
                15L, workspace, List.of(selected("com.demo.SlowTest")), 5);

        assertEquals(Status.ERROR, results.get(0).status());
        assertTrue(results.get(0).errorMessage().contains("timed out"));
        assertEquals(1, removedNames.size(), "docker rm -f must be called on timeout.");
        assertTrue(removedNames.get(0).startsWith("impactest-run-15-"));
    }

    @Test
    void shouldHandleInterruptionCleanUpContainerAndRestoreFlag() throws Exception {
        Path workspace = createProject("int-ws", true);
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<String> removedNames = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            if (cmd.contains("run")) {
                return new CommandOutcome(-1, false, true, "");
            }
            if (cmd.contains("rm")) {
                removedNames.add(cmd.get(cmd.size() - 1));
                return new CommandOutcome(0, false, false, "");
            }
            return new CommandOutcome(0, false, false, "ok");
        });

        try {
            List<TestExecutionResult> results = executor.executeSelectedTests(
                    16L, workspace, List.of(selected("com.demo.IntTest")), 60);
            assertEquals(Status.ERROR, results.get(0).status());
            assertTrue(results.get(0).errorMessage().contains("interrupted"));
            assertTrue(Thread.currentThread().isInterrupted(), "Interrupt flag must be preserved.");
            assertEquals(1, removedNames.size(), "docker rm -f must be called on interruption.");
        } finally {
            Thread.interrupted(); // clear flag so JUnit cleanup isn't affected
        }
    }

    @Test
    void shouldHandleMissingMalformedOversizedAndXxeReportsAndNonZeroExitOverride() throws Exception {
        Path workspace = createProject("xml-ws", true);

        // 1. Missing report
        List<TestExecutionResult> missing = reportParser.parseResults(
                workspace, "", List.of("com.demo.MissingTest"), 0, "", 1024 * 1024, 4 * 1024 * 1024);
        assertEquals(Status.ERROR, missing.get(0).status());
        assertTrue(missing.get(0).errorMessage().contains("not found"));

        // 2. Malformed XML
        writeSurefireXml(workspace, "com.demo.BadTest", "<testsuite><broken");
        List<TestExecutionResult> malformed = reportParser.parseResults(
                workspace, "", List.of("com.demo.BadTest"), 0, "", 1024 * 1024, 4 * 1024 * 1024);
        assertEquals(Status.ERROR, malformed.get(0).status());
        assertTrue(malformed.get(0).errorMessage().contains("Failed to parse"));

        // 3. Oversized XML
        writeSurefireXml(workspace, "com.demo.HugeTest",
                surefireXml("com.demo.HugeTest", 1, 0, 0, 0, "0.01", "<!-- " + "A".repeat(4096) + " -->"));
        List<TestExecutionResult> oversized = reportParser.parseResults(
                workspace, "", List.of("com.demo.HugeTest"), 0, "", 512, 4 * 1024 * 1024);
        assertEquals(Status.ERROR, oversized.get(0).status());
        assertTrue(oversized.get(0).errorMessage().contains("size limit"));

        // 4. XXE attack blocked
        String xxePayload = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE testsuite [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <testsuite name="com.demo.XxeTest" tests="1" failures="0" errors="0" skipped="0" time="0.01">
                  <testcase name="t" classname="com.demo.XxeTest"><failure message="&xxe;"/></testcase>
                </testsuite>
                """;
        writeSurefireXml(workspace, "com.demo.XxeTest", xxePayload);
        List<TestExecutionResult> xxe = reportParser.parseResults(
                workspace, "", List.of("com.demo.XxeTest"), 0, "", 1024 * 1024, 4 * 1024 * 1024);
        assertEquals(Status.ERROR, xxe.get(0).status());
        assertTrue(xxe.get(0).errorMessage().contains("Failed to parse"));

        // 5. Passing XML overridden on non-zero exit (including 137 OOM)
        writeSurefireXml(workspace, "com.demo.SpoofTest",
                surefireXml("com.demo.SpoofTest", 1, 0, 0, 0, "0.01", null));
        List<TestExecutionResult> oomOverride = reportParser.parseResults(
                workspace, "", List.of("com.demo.SpoofTest"), 137, "Killed", 1024 * 1024, 4 * 1024 * 1024);
        assertEquals(Status.ERROR, oomOverride.get(0).status());
        assertTrue(oomOverride.get(0).errorMessage().contains("137"));
    }

    @Test
    void shouldRequireBothFlagsInCoordinatorAndNeverRunTestsInEngineOrHost() throws Exception {
        AnalysisStateService stateService = mock(AnalysisStateService.class);
        RepositoryWorkspaceService wsService = mock(RepositoryWorkspaceService.class);
        EngineExecutionService engineService = mock(EngineExecutionService.class);
        DockerSandboxExecutor sandboxExecutor = mock(DockerSandboxExecutor.class);

        when(stateService.markRunning(20L)).thenReturn(true);
        when(wsService.cloneRepository(any(), eq("analysis-20"))).thenReturn(tempDir.resolve("repo"));
        List<DependencyEdge> edges = List.of(
                new DependencyEdge("com.demo.AppTest", "com.demo.App", RelationshipType.REFERENCE));
        EngineAnalysisResponse selection = new EngineAnalysisResponse(
                "SUCCESS", null, List.of(), List.of(), Map.of("com.demo.AppTest", 0),
                List.of(selected("com.demo.AppTest")), List.of(), new Summary(3, 1, 2, 0, 0, 0), edges);
        when(engineService.executeAnalysis(any())).thenReturn(selection);

        // Case A: both flags false
        SandboxExecutionProperties disabledProps = new SandboxExecutionProperties();
        AnalysisExecutionCoordinator bothOff = new AnalysisExecutionCoordinator(
                Runnable::run, stateService, wsService, engineService, sandboxExecutor, disabledProps, false, 120);
        bothOff.runAnalysis(new AnalysisJob(20L, "https://github.com/a/b", "main", "dev"));

        ArgumentCaptor<EngineAnalysisRequest> reqCaptor = ArgumentCaptor.forClass(EngineAnalysisRequest.class);
        verify(engineService).executeAnalysis(reqCaptor.capture());
        assertFalse(reqCaptor.getValue().executeTests(), "Engine must always run with executeTests=false.");
        verifyNoInteractions(sandboxExecutor);

        // Case B: executeTests=true, sandbox.enabled=false -> MUST fail closed (warning, no Docker, no host run)
        clearInvocations(stateService, wsService, engineService, sandboxExecutor);
        when(stateService.markRunning(21L)).thenReturn(true);
        when(wsService.cloneRepository(any(), eq("analysis-21"))).thenReturn(tempDir.resolve("repo"));
        when(engineService.executeAnalysis(any())).thenReturn(selection);

        AnalysisExecutionCoordinator onlyOneOn = new AnalysisExecutionCoordinator(
                Runnable::run, stateService, wsService, engineService, sandboxExecutor, disabledProps, true, 120);
        onlyOneOn.runAnalysis(new AnalysisJob(21L, "https://github.com/a/b", "main", "dev"));

        ArgumentCaptor<EngineAnalysisRequest> reqCaptor2 = ArgumentCaptor.forClass(EngineAnalysisRequest.class);
        verify(engineService).executeAnalysis(reqCaptor2.capture());
        assertFalse(reqCaptor2.getValue().executeTests(), "Engine must STILL receive executeTests=false.");
        verifyNoInteractions(sandboxExecutor);

        ArgumentCaptor<EngineAnalysisResponse> savedCaptor = ArgumentCaptor.forClass(EngineAnalysisResponse.class);
        verify(stateService).markCompleted(eq(21L), savedCaptor.capture());
        assertTrue(savedCaptor.getValue().executionResults().isEmpty());
        assertEquals(edges, savedCaptor.getValue().dependencyEdges(),
                "Sandbox-disabled reconstruction path must preserve dependencyEdges.");
        assertTrue(savedCaptor.getValue().warnings().stream()
                .anyMatch(w -> w.contains("impactest.sandbox.enabled=false")));

        verify(wsService).deleteWorkspace("analysis-21-exec");
        verify(wsService).deleteWorkspace("analysis-21");
    }

    @Test
    void shouldExportExactTargetCommitWithoutGitDirectory() throws Exception {
        Path wsRoot = Files.createDirectories(tempDir.resolve("ws-root"));
        Path sourceRepo = wsRoot.resolve("source-repo");
        Files.createDirectories(sourceRepo);

        runGit(sourceRepo, "init", "-b", "main");
        runGit(sourceRepo, "config", "user.name", "Test");
        runGit(sourceRepo, "config", "user.email", "test@example.com");
        Files.writeString(sourceRepo.resolve("Version.txt"), "main-v1", StandardCharsets.UTF_8);
        runGit(sourceRepo, "add", ".");
        runGit(sourceRepo, "commit", "-m", "main commit");

        runGit(sourceRepo, "checkout", "-b", "feature/target");
        Files.writeString(sourceRepo.resolve("Version.txt"), "feature-v2", StandardCharsets.UTF_8);
        runGit(sourceRepo, "add", ".");
        runGit(sourceRepo, "commit", "-m", "feature commit");

        // Switch source repo back to main to prove export checks out targetRef, not source HEAD.
        runGit(sourceRepo, "checkout", "main");

        RepositoryWorkspaceService wsService = new RepositoryWorkspaceService(wsRoot.toString());
        Path exported = wsService.exportCommitWorkspace(sourceRepo, "feature/target", "analysis-99-exec");

        assertEquals("feature-v2", Files.readString(exported.resolve("Version.txt"), StandardCharsets.UTF_8));
        assertFalse(Files.exists(exported.resolve(".git")), ".git directory must be stripped before mounting.");

        wsService.deleteWorkspace("analysis-99-exec");
        assertFalse(Files.exists(exported));
    }

    @Test
    void shouldMergeExecutionResultsIntoSummary() {
        List<DependencyEdge> edges = List.of(
                new DependencyEdge("com.demo.A", "com.demo.Core", RelationshipType.IMPORT),
                new DependencyEdge("com.demo.Core", "com.demo.CoreSub", RelationshipType.SUBTYPE_PROPAGATION));
        EngineAnalysisResponse selection = new EngineAnalysisResponse(
                "SUCCESS", null, List.of("warn"), List.of(), Map.of(),
                List.of(selected("com.demo.A"), selected("com.demo.B")),
                List.of(),
                new Summary(5, 2, 3, 0, 0, 0),
                edges);

        List<TestExecutionResult> exec = List.of(
                new TestExecutionResult("com.demo.A", Status.PASSED, 2, 0, 0, 0, 120L, null),
                new TestExecutionResult("com.demo.B", Status.FAILED, 1, 1, 0, 0, 80L, "boom")
        );

        EngineAnalysisResponse merged = AnalysisExecutionCoordinator.mergeExecutionResults(selection, exec);
        assertEquals(5, merged.summary().totalTestClassesInRepo());
        assertEquals(2, merged.summary().selectedTestCount());
        assertEquals(3, merged.summary().skippedTestCount());
        assertEquals(1, merged.summary().passedTests());
        assertEquals(1, merged.summary().failedTests());
        assertEquals(200L, merged.summary().totalExecutionTimeMs());
        assertEquals(2, merged.executionResults().size());
        assertEquals(List.of("warn"), merged.warnings());
        assertEquals(edges, merged.dependencyEdges());
    }

    @Test
    void shouldRunMavenModulesAndReportNonMavenModulesAsErrorWithWarningsInMixedBuildRepo() throws Exception {
        Path workspace = Files.createDirectories(tempDir.resolve("junit-examples-like"));
        // Intentionally NO root pom.xml (matches junit-team/junit-examples at 074f107).
        initModule(workspace, "junit-jupiter-starter-maven");
        initFile(workspace.resolve("junit-jupiter-extensions"), "build.gradle", "plugins {}");
        initFile(workspace.resolve("junit-jupiter-starter-ant"), "build.xml", "<project/>");
        initFile(workspace.resolve("junit-jupiter-starter-bazel"), "MODULE.bazel", "module()");
        initFile(workspace.resolve("junit-jupiter-starter-bazel"), "BUILD", "");
        initFile(workspace.resolve("junit-jupiter-starter-sbt"), "build.sbt", "name := \"demo\"");
        Files.createDirectories(workspace.resolve("junit-modular-world"));

        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            if (cmd.contains("info")) {
                return new CommandOutcome(0, false, false, "29.9.2");
            }
            if (cmd.contains("inspect")) {
                return new CommandOutcome(0, false, false, "sha256:abc");
            }
            if (cmd.contains("run")) {
                String projectDir = cmd.get(cmd.size() - 2);
                String filter = cmd.get(cmd.size() - 1);
                assertEquals("/workspace/junit-jupiter-starter-maven", projectDir);
                assertEquals("com.example.project.CalculatorTests,com.example.project.OtherTests", filter);
                writeSurefireXml(
                        workspace.resolve("junit-jupiter-starter-maven"),
                        "com.example.project.CalculatorTests",
                        surefireXml("com.example.project.CalculatorTests", 2, 0, 0, 0, "0.10", null));
                writeSurefireXml(
                        workspace.resolve("junit-jupiter-starter-maven"),
                        "com.example.project.OtherTests",
                        surefireXml("com.example.project.OtherTests", 1, 0, 0, 0, "0.05", null));
                return new CommandOutcome(0, false, false, "");
            }
            if (cmd.contains("rm")) {
                return new CommandOutcome(0, false, false, "removed");
            }
            return new CommandOutcome(1, false, false, "unexpected");
        });

        List<SelectedTest> selectedTests = List.of(
                selected("junit-jupiter-extensions:com.example.ext.ExtensionTests"),
                selected("junit-jupiter-starter-ant:com.example.ant.AntTests"),
                selected("junit-jupiter-starter-bazel:com.example.bazel.BazelTests"),
                selected("junit-jupiter-starter-maven:com.example.project.CalculatorTests"),
                selected("junit-jupiter-starter-maven:com.example.project.OtherTests"),
                selected("junit-jupiter-starter-sbt:com.example.sbt.SbtTests"),
                selected("junit-modular-world:com.example.mod.WorldTests")
        );

        SandboxExecutionResult outcome = executor.executeSelectedTestsWithWarnings(14L, workspace, selectedTests, 60);

        List<TestExecutionResult> results = outcome.results();
        assertEquals(7, results.size());
        assertEquals(
                selectedTests.stream().map(SelectedTest::testClass).toList(),
                results.stream().map(TestExecutionResult::testClass).toList(),
                "Execution results must preserve selected test order.");

        Map<String, TestExecutionResult> byClass = results.stream()
                .collect(Collectors.toMap(TestExecutionResult::testClass, Function.identity()));

        assertEquals(Status.PASSED, byClass.get("junit-jupiter-starter-maven:com.example.project.CalculatorTests").status());
        assertEquals(Status.PASSED, byClass.get("junit-jupiter-starter-maven:com.example.project.OtherTests").status());

        assertEquals(Status.ERROR, byClass.get("junit-jupiter-extensions:com.example.ext.ExtensionTests").status());
        assertTrue(byClass.get("junit-jupiter-extensions:com.example.ext.ExtensionTests").errorMessage()
                .contains("Gradle: build.gradle"));

        assertEquals(Status.ERROR, byClass.get("junit-jupiter-starter-ant:com.example.ant.AntTests").status());
        assertTrue(byClass.get("junit-jupiter-starter-ant:com.example.ant.AntTests").errorMessage()
                .contains("Ant: build.xml"));

        assertEquals(Status.ERROR, byClass.get("junit-jupiter-starter-bazel:com.example.bazel.BazelTests").status());
        assertTrue(byClass.get("junit-jupiter-starter-bazel:com.example.bazel.BazelTests").errorMessage()
                .contains("Bazel: MODULE.bazel"));

        assertEquals(Status.ERROR, byClass.get("junit-jupiter-starter-sbt:com.example.sbt.SbtTests").status());
        assertTrue(byClass.get("junit-jupiter-starter-sbt:com.example.sbt.SbtTests").errorMessage()
                .contains("SBT: build.sbt"));

        assertEquals(Status.ERROR, byClass.get("junit-modular-world:com.example.mod.WorldTests").status());
        assertTrue(byClass.get("junit-modular-world:com.example.mod.WorldTests").errorMessage()
                .contains("no recognized build file"));

        assertEquals(5, outcome.warnings().size(), "One warning should be emitted per unsupported non-Maven module.");
        assertTrue(outcome.warnings().stream().anyMatch(w -> w.contains("junit-jupiter-extensions") && w.contains("Gradle: build.gradle")));
        assertTrue(outcome.warnings().stream().anyMatch(w -> w.contains("junit-jupiter-starter-ant") && w.contains("Ant: build.xml")));
        assertTrue(outcome.warnings().stream().anyMatch(w -> w.contains("junit-jupiter-starter-bazel") && w.contains("Bazel: MODULE.bazel")));
        assertTrue(outcome.warnings().stream().anyMatch(w -> w.contains("junit-jupiter-starter-sbt") && w.contains("SBT: build.sbt")));
        assertTrue(outcome.warnings().stream().anyMatch(w -> w.contains("junit-modular-world")));

        List<List<String>> runCmds = commands.stream().filter(c -> c.contains("run")).toList();
        List<List<String>> rmCmds = commands.stream().filter(c -> c.contains("rm")).toList();
        assertEquals(1, runCmds.size(), "Only the Maven module must be executed in Docker.");
        assertEquals(1, rmCmds.size(), "Container cleanup must run for the Maven module container.");

        EngineAnalysisResponse selection = new EngineAnalysisResponse(
                "SUCCESS", null, List.of("engine-warning"), List.of(), Map.of(),
                selectedTests, List.of(), new Summary(23, 7, 16, 0, 0, 0));
        EngineAnalysisResponse merged = AnalysisExecutionCoordinator.mergeExecutionResults(
                selection, outcome.results(), outcome.warnings());
        assertEquals(2, merged.summary().passedTests());
        assertEquals(5, merged.summary().failedTests(),
                "Unsupported modules must count as failed/error so UI does not report green Passed.");
        assertEquals(150L, merged.summary().totalExecutionTimeMs());
        assertEquals(6, merged.warnings().size());
        assertEquals("engine-warning", merged.warnings().get(0));
    }

    @Test
    void shouldNotInvokeDockerWhenOnlyNonMavenModulesAndRootAreSelected() throws Exception {
        Path workspace = Files.createDirectories(tempDir.resolve("gradle-only-ws"));
        initFile(workspace, "build.gradle.kts", "plugins {}");
        initFile(workspace.resolve("sub-gradle"), "build.gradle", "plugins {}");
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<List<String>> commands = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            commands.add(cmd);
            return new CommandOutcome(0, false, false, "");
        });

        SandboxExecutionResult outcome = executor.executeSelectedTestsWithWarnings(
                17L,
                workspace,
                List.of(selected("com.demo.RootGradleTest"), selected("sub-gradle:com.demo.SubGradleTest")),
                60);

        assertTrue(commands.isEmpty(), "Docker must not be invoked when no Maven modules exist.");
        assertEquals(2, outcome.results().size());
        assertEquals(Status.ERROR, outcome.results().get(0).status());
        assertTrue(outcome.results().get(0).errorMessage().contains("Gradle: build.gradle.kts"));
        assertTrue(outcome.results().get(0).errorMessage().contains("repository root"));
        assertEquals(Status.ERROR, outcome.results().get(1).status());
        assertTrue(outcome.results().get(1).errorMessage().contains("Gradle: build.gradle"));
        assertEquals(2, outcome.warnings().size());
        assertTrue(outcome.warnings().get(0).contains("<root>"));
        assertTrue(outcome.warnings().get(1).contains("sub-gradle"));
    }

    @Test
    void shouldRejectInvalidAndMissingModulePathsWithoutAbortingValidMavenModule() throws Exception {
        Path workspace = Files.createDirectories(tempDir.resolve("mixed-invalid-ws"));
        initModule(workspace, "mod-maven");
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        List<List<String>> runCmds = new ArrayList<>();
        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) -> {
            if (cmd.contains("info")) {
                return new CommandOutcome(0, false, false, "29.9.2");
            }
            if (cmd.contains("inspect")) {
                return new CommandOutcome(0, false, false, "sha256:abc");
            }
            if (cmd.contains("run")) {
                runCmds.add(cmd);
                assertEquals("/workspace/mod-maven", cmd.get(cmd.size() - 2));
                assertEquals("com.demo.ValidTest", cmd.get(cmd.size() - 1));
                writeSurefireXml(workspace.resolve("mod-maven"), "com.demo.ValidTest",
                        surefireXml("com.demo.ValidTest", 1, 0, 0, 0, "0.02", null));
                return new CommandOutcome(0, false, false, "");
            }
            return new CommandOutcome(0, false, false, "removed");
        });

        List<SelectedTest> tests = List.of(
                selected("../evil:com.demo.EvilTest"),
                selected("/abs:com.demo.AbsTest"),
                selected("missing-mod:com.demo.MissingTest"),
                selected("mod-maven/./sub:com.demo.DotTest"),
                selected("mod-maven:bad;id"),
                selected("a:b:com.demo.DoubleSepTest"),
                selected("mod-maven:com.demo.ValidTest")
        );

        SandboxExecutionResult outcome = executor.executeSelectedTestsWithWarnings(18L, workspace, tests, 60);

        assertEquals(1, runCmds.size(), "Only the valid Maven test should reach Docker.");
        assertEquals(7, outcome.results().size());
        Map<String, TestExecutionResult> byClass = outcome.results().stream()
                .collect(Collectors.toMap(TestExecutionResult::testClass, Function.identity()));
        assertEquals(Status.PASSED, byClass.get("mod-maven:com.demo.ValidTest").status());
        for (String bad : List.of(
                "../evil:com.demo.EvilTest",
                "/abs:com.demo.AbsTest",
                "missing-mod:com.demo.MissingTest",
                "mod-maven/./sub:com.demo.DotTest",
                "mod-maven:bad;id",
                "a:b:com.demo.DoubleSepTest")) {
            assertEquals(Status.ERROR, byClass.get(bad).status(), "Expected ERROR for " + bad);
        }
        assertTrue(outcome.warnings().isEmpty(),
                "Invalid/traversal paths should fail closed as ERROR, not be misreported as unsupported build systems.");
    }

    @Test
    void shouldForwardSandboxWarningsThroughCoordinatorWhenBothFlagsEnabled() throws Exception {
        AnalysisStateService stateService = mock(AnalysisStateService.class);
        RepositoryWorkspaceService wsService = mock(RepositoryWorkspaceService.class);
        EngineExecutionService engineService = mock(EngineExecutionService.class);
        DockerSandboxExecutor sandboxExecutor = mock(DockerSandboxExecutor.class);

        Path cloned = tempDir.resolve("cloned");
        Path exported = tempDir.resolve("exported");
        when(stateService.markRunning(30L)).thenReturn(true);
        when(wsService.cloneRepository(any(), eq("analysis-30"))).thenReturn(cloned);
        when(wsService.exportCommitWorkspace(cloned, "dev", "analysis-30-exec")).thenReturn(exported);

        List<DependencyEdge> edges = List.of(
                new DependencyEdge("mod-maven:com.demo.OkTest", "mod-maven:com.demo.Ok", RelationshipType.REFERENCE));
        EngineAnalysisResponse selection = new EngineAnalysisResponse(
                "SUCCESS", null, List.of("selection-warning"), List.of(), Map.of(),
                List.of(selected("mod-maven:com.demo.OkTest"), selected("mod-gradle:com.demo.GradleTest")),
                List.of(), new Summary(2, 2, 0, 0, 0, 0), edges);
        when(engineService.executeAnalysis(any())).thenReturn(selection);

        when(sandboxExecutor.executeSelectedTestsWithWarnings(eq(30L), eq(exported), any(), eq(120)))
                .thenReturn(new SandboxExecutionResult(
                        List.of(
                                new TestExecutionResult("mod-maven:com.demo.OkTest", Status.PASSED, 1, 0, 0, 0, 40L, null),
                                new TestExecutionResult("mod-gradle:com.demo.GradleTest", Status.ERROR, 0, 0, 1, 0, 0L,
                                        "Unsupported build system (Gradle: build.gradle)")),
                        List.of("Skipped Docker Maven execution for unsupported non-Maven module 'mod-gradle'")));

        SandboxExecutionProperties enabledProps = new SandboxExecutionProperties();
        enabledProps.setEnabled(true);
        AnalysisExecutionCoordinator coordinator = new AnalysisExecutionCoordinator(
                Runnable::run, stateService, wsService, engineService, sandboxExecutor, enabledProps, true, 120);

        coordinator.runAnalysis(new AnalysisJob(30L, "https://github.com/a/b", "main", "dev"));

        ArgumentCaptor<EngineAnalysisResponse> savedCaptor = ArgumentCaptor.forClass(EngineAnalysisResponse.class);
        verify(stateService).markCompleted(eq(30L), savedCaptor.capture());
        EngineAnalysisResponse saved = savedCaptor.getValue();
        assertEquals(2, saved.warnings().size());
        assertEquals("selection-warning", saved.warnings().get(0));
        assertTrue(saved.warnings().get(1).contains("mod-gradle"));
        assertEquals(1, saved.summary().passedTests());
        assertEquals(1, saved.summary().failedTests());
        assertEquals(40L, saved.summary().totalExecutionTimeMs());
        assertEquals(edges, saved.dependencyEdges(),
                "Sandbox-enabled merge path must preserve dependencyEdges.");
        verify(wsService).deleteWorkspace("analysis-30-exec");
        verify(wsService).deleteWorkspace("analysis-30");
    }

    @Test
    void shouldFailClosedWhenReadinessFailsWhilePreservingUnsupportedModuleWarning() throws Exception {
        Path workspace = Files.createDirectories(tempDir.resolve("mixed-docker-down-ws"));
        initModule(workspace, "mod-maven");
        initFile(workspace.resolve("mod-ant"), "build.xml", "<project/>");
        Path cache = Files.createDirectories(tempDir.resolve("m2-cache"));
        SandboxExecutionProperties props = defaultEnabledProps(cache);

        DockerSandboxExecutor executor = new DockerSandboxExecutor(props, reportParser, (cmd, t) ->
                new CommandOutcome(1, false, false, "Cannot connect to Docker daemon"));

        SandboxExecutionResult outcome = executor.executeSelectedTestsWithWarnings(
                19L,
                workspace,
                List.of(selected("mod-maven:com.demo.MavenTest"), selected("mod-ant:com.demo.AntTest")),
                60);

        Map<String, TestExecutionResult> byClass = outcome.results().stream()
                .collect(Collectors.toMap(TestExecutionResult::testClass, Function.identity()));
        assertEquals(Status.ERROR, byClass.get("mod-maven:com.demo.MavenTest").status());
        assertTrue(byClass.get("mod-maven:com.demo.MavenTest").errorMessage().contains("unavailable"));
        assertEquals(Status.ERROR, byClass.get("mod-ant:com.demo.AntTest").status());
        assertTrue(byClass.get("mod-ant:com.demo.AntTest").errorMessage().contains("Ant: build.xml"));
        assertEquals(1, outcome.warnings().size());
        assertTrue(outcome.warnings().get(0).contains("mod-ant"));
    }

    private Path initFile(Path dir, String fileName, String content) throws IOException {
        Files.createDirectories(dir);
        Path file = dir.resolve(fileName);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private SandboxExecutionProperties defaultEnabledProps(Path cacheDir) {
        SandboxExecutionProperties props = new SandboxExecutionProperties();
        props.setEnabled(true);
        props.setMavenCachePath(cacheDir.toString());
        props.setImage("impactest-sandbox:3.9.16-jdk25");
        return props;
    }

    private Path createProject(String name, boolean withPom) throws IOException {
        Path dir = Files.createDirectories(tempDir.resolve(name));
        if (withPom) {
            Files.writeString(dir.resolve("pom.xml"), "<project/>", StandardCharsets.UTF_8);
        }
        return dir;
    }

    private Path initModule(Path workspace, String moduleName) throws IOException {
        Path modDir = Files.createDirectories(workspace.resolve(moduleName));
        Path pom = modDir.resolve("pom.xml");
        Files.writeString(pom, "<project/>", StandardCharsets.UTF_8);
        return pom;
    }

    private void writeSurefireXml(Path projectDir, String fqn, String content) throws IOException {
        Path reportsDir = Files.createDirectories(projectDir.resolve("target").resolve("surefire-reports"));
        Files.writeString(reportsDir.resolve("TEST-" + fqn + ".xml"), content, StandardCharsets.UTF_8);
    }

    private String surefireXml(
            String name, int tests, int failures, int errors, int skipped, String time, String body) {
        String inner = (body == null) ? "" : "<testcase name=\"t\" classname=\"" + name + "\">" + body + "</testcase>";
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<testsuite name=\"" + name + "\" tests=\"" + tests
                + "\" failures=\"" + failures + "\" errors=\"" + errors
                + "\" skipped=\"" + skipped + "\" time=\"" + time + "\">"
                + inner + "</testsuite>";
    }

    private SelectedTest selected(String testClass) {
        return new SelectedTest(testClass, Priority.HIGH, 0, "direct");
    }

    private void runGit(Path dir, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).directory(dir.toFile()).redirectErrorStream(true).start();
        boolean finished = p.waitFor(15, TimeUnit.SECONDS);
        assertTrue(finished, "git command timed out: " + cmd);
        assertEquals(0, p.exitValue(), "git command failed: " + cmd + " output=" + new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }
}
