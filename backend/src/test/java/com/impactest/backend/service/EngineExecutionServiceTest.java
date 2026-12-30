package com.impactest.backend.service;

import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineAnalysisResponse.ChangedFile.ChangeType;
import com.impactest.backend.engine.EngineAnalysisResponse.DependencyEdge.RelationshipType;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest.Priority;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
import com.impactest.backend.engine.EngineExecutionException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.*;

class EngineExecutionServiceTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @TempDir
    static Path sharedTempDir;

    private static Path fakeEngineJar;

    @TempDir
    Path caseTempDir;

    @BeforeAll
    static void buildFakeEngineJar() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK compiler is required to build the fake engine JAR for tests.");

        Path srcDir = sharedTempDir.resolve("src");
        Path classesDir = sharedTempDir.resolve("classes");
        Files.createDirectories(srcDir);
        Files.createDirectories(classesDir);

        Path sourceFile = srcDir.resolve("FakeEngineMain.java");
        Files.writeString(sourceFile, fakeEngineSource(), StandardCharsets.UTF_8);

        try (StandardJavaFileManager fileManager =
                     compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var units = fileManager.getJavaFileObjectsFromPaths(List.of(sourceFile));
            List<String> options = List.of("-d", classesDir.toString());
            boolean compiled = compiler.getTask(null, fileManager, null, options, null, units).call();
            assertTrue(compiled, "FakeEngineMain.java failed to compile.");
        }

        fakeEngineJar = sharedTempDir.resolve("fake-engine.jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "FakeEngineMain");

        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(fakeEngineJar), manifest)) {
            try (var files = Files.walk(classesDir)) {
                List<Path> classFiles = files.filter(Files::isRegularFile).toList();
                for (Path classFile : classFiles) {
                    String entryName = classesDir.relativize(classFile).toString().replace('\\', '/');
                    jos.putNextEntry(new JarEntry(entryName));
                    Files.copy(classFile, jos);
                    jos.closeEntry();
                }
            }
        }
    }

    @Test
    void shouldExecuteEngineParseFullResponseAndCleanUpTempFiles() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineAnalysisRequest request = new EngineAnalysisRequest(
                caseTempDir.toString(),
                "SUCCESS",
                "feature/auth",
                true,
                120
        );

        EngineAnalysisResponse response = service.executeAnalysis(request);

        assertEquals("SUCCESS", response.status());
        assertNull(response.errorMessage());
        assertEquals(List.of("warn-1"), response.warnings());
        assertEquals(1, response.changedFiles().size());
        assertEquals("src/main/java/App.java", response.changedFiles().get(0).filePath());
        assertEquals(ChangeType.MODIFIED, response.changedFiles().get(0).changeType());
        assertEquals(0, response.impactedClasses().get("com.example.App"));
        assertEquals(1, response.selectedTests().size());
        assertEquals(Priority.HIGH, response.selectedTests().get(0).priority());
        assertEquals(1, response.executionResults().size());
        assertEquals(Status.PASSED, response.executionResults().get(0).status());
        assertNotNull(response.summary());
        assertEquals(5, response.summary().totalTestClassesInRepo());
        assertEquals(1, response.summary().selectedTestCount());
        assertEquals(4, response.summary().skippedTestCount());
        assertEquals(1, response.summary().passedTests());
        assertEquals(0, response.summary().failedTests());
        assertEquals(42L, response.summary().totalExecutionTimeMs());
        assertNull(response.dependencyEdges(), "Legacy engine output without dependencyEdges should deserialize as null.");

        String capturedRequestJson = Files.readString(caseTempDir.resolve("captured-request.json"));
        EngineAnalysisRequest serialized = OBJECT_MAPPER.readValue(
                capturedRequestJson, EngineAnalysisRequest.class);
        assertEquals(request, serialized);

        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldDeserializeDependencyEdgesWithAllRelationshipCategories() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineAnalysisResponse response = service.executeAnalysis(new EngineAnalysisRequest(
                caseTempDir.toString(), "SUCCESS_WITH_EDGES", "main", false, 60));

        assertNotNull(response.dependencyEdges());
        assertEquals(4, response.dependencyEdges().size());
        assertEquals("com.example.AppTest", response.dependencyEdges().get(0).source());
        assertEquals("com.example.App", response.dependencyEdges().get(0).target());
        assertEquals(RelationshipType.REFERENCE, response.dependencyEdges().get(0).relationshipType());
        assertEquals(RelationshipType.IMPORT, response.dependencyEdges().get(1).relationshipType());
        assertEquals(RelationshipType.SUBTYPE_PROPAGATION, response.dependencyEdges().get(2).relationshipType());
        assertEquals(RelationshipType.REMOVED_OR_RENAMED, response.dependencyEdges().get(3).relationshipType());
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldThrowWhenEngineReturnsErrorStatusWithZeroExitCode() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "ENGINE_ERROR", "main", false, 30))
        );

        assertEquals(0, exception.getExitCode());
        assertEquals("ERROR", exception.getEngineStatus());
        assertTrue(exception.getMessage().contains("ERROR"));
        assertTrue(exception.getMessage().contains("Simulated git failure"));
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldThrowWhenEngineReturnsUnexpectedOrNullStatus() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException unexpected = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "UNEXPECTED_STATUS", "main", false, 30))
        );
        assertEquals("PARTIAL", unexpected.getEngineStatus());
        assertTempFilesCleanedUp(caseTempDir);

        Path secondDir = Files.createDirectory(caseTempDir.resolve("null-status"));
        EngineExecutionException nullStatus = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        secondDir.toString(), "NULL_STATUS", "main", false, 30))
        );
        assertNull(nullStatus.getEngineStatus());
        assertTempFilesCleanedUp(secondDir);
    }

    @Test
    void shouldCaptureStdoutAndStderrOnNonZeroExitCode() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "NON_ZERO_EXIT", "main", false, 30))
        );

        assertEquals(42, exception.getExitCode());
        assertNotNull(exception.getProcessOutput());
        assertTrue(exception.getProcessOutput().contains("fake-stdout-line"));
        assertTrue(exception.getProcessOutput().contains("fake-stderr-line"));
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldBoundLargeProcessOutputWhileKeepingHeadAndTail() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "LARGE_OUTPUT", "main", false, 30))
        );

        assertEquals(7, exception.getExitCode());
        String output = exception.getProcessOutput();
        assertNotNull(output);
        assertTrue(output.contains("HEAD_MARKER"));
        assertTrue(output.contains("TAIL_MARKER"));
        assertTrue(output.contains("... [truncated "));
        assertTrue(output.length() < 70_000,
                "Expected bounded output < 70000 chars, got " + output.length());
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldFailWhenJarIsMissing() {
        Path missingJar = caseTempDir.resolve("does-not-exist.jar");
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, missingJar.toString(), 5);

        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "SUCCESS", "main", false, 30))
        );

        assertTrue(exception.getMessage().contains("not found"));
    }

    @Test
    void shouldFailOnMissingOrEmptyOutputFile() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException missing = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "MISSING_OUTPUT", "main", false, 30))
        );
        assertEquals(0, missing.getExitCode());
        assertTrue(missing.getMessage().contains("did not produce"));
        assertTempFilesCleanedUp(caseTempDir);

        Path secondDir = Files.createDirectory(caseTempDir.resolve("empty-output"));
        EngineExecutionException empty = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        secondDir.toString(), "EMPTY_OUTPUT", "main", false, 30))
        );
        assertEquals(0, empty.getExitCode());
        assertTrue(empty.getMessage().contains("empty"));
        assertTempFilesCleanedUp(secondDir);
    }

    @Test
    void shouldFailOnInvalidJsonOutput() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "INVALID_JSON", "main", false, 30))
        );

        assertEquals(0, exception.getExitCode());
        assertTrue(exception.getMessage().contains("invalid JSON"));
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldTerminateParentAndChildProcessesOnTimeout() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 0);

        long startNanos = System.nanoTime();
        EngineExecutionException exception = assertThrows(
                EngineExecutionException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "TIMEOUT_WITH_CHILD", "main", false, 1))
        );
        long elapsedSeconds = Duration.ofNanos(System.nanoTime() - startNanos).toSeconds();

        assertTrue(exception.getMessage().contains("timed out"));
        assertTrue(elapsedSeconds < 20, "Timeout handling took too long: " + elapsedSeconds + "s");

        assertProcessesTerminated(caseTempDir.resolve("pids.txt"));
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldTerminateParentAndChildProcessesOnInterruption() throws Exception {
        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interruptFlagRestored = new AtomicBoolean(false);

        Thread worker = new Thread(() -> {
            try {
                service.executeAnalysis(new EngineAnalysisRequest(
                        caseTempDir.toString(), "TIMEOUT_WITH_CHILD", "main", false, 60));
            } catch (Throwable throwable) {
                interruptFlagRestored.set(Thread.currentThread().isInterrupted());
                failure.set(throwable);
            }
        });

        worker.start();

        Path pidsFile = caseTempDir.resolve("pids.txt");
        waitForFileWithLines(pidsFile, 2, Duration.ofSeconds(15));

        worker.interrupt();
        worker.join(Duration.ofSeconds(15));

        assertFalse(worker.isAlive(), "Worker thread should finish promptly after interruption.");
        assertInstanceOf(EngineExecutionException.class, failure.get());
        assertTrue(failure.get().getMessage().contains("interrupted"));
        assertTrue(interruptFlagRestored.get(), "Thread interrupt flag must be restored.");

        assertProcessesTerminated(pidsFile);
        assertTempFilesCleanedUp(caseTempDir);
    }

    @Test
    void shouldValidateConstructorAndRequestArguments() {
        assertThrows(IllegalArgumentException.class,
                () -> new EngineExecutionService(null, fakeEngineJar.toString(), 5));
        assertThrows(IllegalArgumentException.class,
                () -> new EngineExecutionService(OBJECT_MAPPER, "   ", 5));
        assertThrows(IllegalArgumentException.class,
                () -> new EngineExecutionService(OBJECT_MAPPER, fakeEngineJar.toString(), -1));

        EngineExecutionService service = new EngineExecutionService(
                OBJECT_MAPPER, fakeEngineJar.toString(), 5);

        assertThrows(IllegalArgumentException.class, () -> service.executeAnalysis(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest(" ", "main", "dev", false, 10)));
        assertThrows(IllegalArgumentException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest("repo", "", "dev", false, 10)));
        assertThrows(IllegalArgumentException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest("repo", "main", null, false, 10)));
        assertThrows(IllegalArgumentException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest("repo", "main", "dev", false, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> service.executeAnalysis(new EngineAnalysisRequest("repo", "main", "dev", false, -5)));
    }

    private void assertTempFilesCleanedUp(Path dir) throws IOException {
        Path recorded = dir.resolve("recorded-paths.txt");
        assertTrue(Files.exists(recorded), "Expected fake engine to record temp file paths.");
        List<String> lines = Files.readAllLines(recorded, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());

        Path inputPath = Path.of(lines.get(0));
        Path outputPath = Path.of(lines.get(1));
        assertFalse(Files.exists(inputPath), "Temp request.json was not deleted: " + inputPath);
        assertFalse(Files.exists(outputPath), "Temp response.json was not deleted: " + outputPath);
        assertFalse(Files.exists(inputPath.getParent()),
                "Temp execution directory was not deleted: " + inputPath.getParent());
    }

    private void waitForFileWithLines(Path file, int minLines, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (Files.exists(file)) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                if (lines.size() >= minLines) {
                    return;
                }
            }
            Thread.sleep(50);
        }
        fail("Timed out waiting for " + file + " to contain " + minLines + " lines.");
    }

    private void assertProcessesTerminated(Path pidsFile) throws Exception {
        assertTrue(Files.exists(pidsFile), "Expected fake engine to record parent and child PIDs.");
        List<String> lines = Files.readAllLines(pidsFile, StandardCharsets.UTF_8);
        assertEquals(2, lines.size());

        for (String line : lines) {
            long pid = Long.parseLong(line.trim());
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            boolean alive = isPidAlive(pid);
            while (alive && System.nanoTime() < deadline) {
                Thread.sleep(50);
                alive = isPidAlive(pid);
            }
            assertFalse(alive, "Expected process PID " + pid + " to be terminated.");
        }
    }

    private boolean isPidAlive(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    private static String fakeEngineSource() {
        return """
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.List;
                import java.util.regex.Matcher;
                import java.util.regex.Pattern;

                public class FakeEngineMain {
                    public static void main(String[] args) throws Exception {
                        if (args.length == 1 && "--child-sleep".equals(args[0])) {
                            Thread.sleep(60_000);
                            return;
                        }

                        String input = null;
                        String output = null;
                        for (int i = 0; i < args.length; i++) {
                            if ("--input".equals(args[i]) && i + 1 < args.length) {
                                input = args[++i];
                            } else if ("--output".equals(args[i]) && i + 1 < args.length) {
                                output = args[++i];
                            }
                        }

                        if (input == null || output == null) {
                            System.err.println("Missing --input or --output");
                            System.exit(2);
                        }

                        Path inputPath = Path.of(input);
                        Path outputPath = Path.of(output);
                        String requestJson = Files.readString(inputPath, StandardCharsets.UTF_8);

                        String repoPathStr = extractJsonString(requestJson, "repoPath");
                        String mode = extractJsonString(requestJson, "baseRef");
                        Path recordDir = Path.of(repoPathStr);
                        Files.createDirectories(recordDir);
                        Files.write(
                                recordDir.resolve("recorded-paths.txt"),
                                List.of(inputPath.toString(), outputPath.toString()),
                                StandardCharsets.UTF_8
                        );
                        Files.writeString(
                                recordDir.resolve("captured-request.json"),
                                requestJson,
                                StandardCharsets.UTF_8
                        );

                        switch (mode) {
                            case "SUCCESS" -> Files.writeString(outputPath,
                                "{\\"status\\":\\"SUCCESS\\",\\"errorMessage\\":null,\\"warnings\\":[\\"warn-1\\"],"
                                + "\\"changedFiles\\":[{\\"filePath\\":\\"src/main/java/App.java\\",\\"changeType\\":\\"MODIFIED\\",\\"oldFilePath\\":null}],"
                                + "\\"impactedClasses\\":{\\"com.example.App\\":0},"
                                + "\\"selectedTests\\":[{\\"testClass\\":\\"com.example.AppTest\\",\\"priority\\":\\"HIGH\\",\\"dependencyDistance\\":0,\\"reason\\":\\"direct\\"}],"
                                + "\\"executionResults\\":[{\\"testClass\\":\\"com.example.AppTest\\",\\"status\\":\\"PASSED\\",\\"testsRun\\":1,\\"failures\\":0,\\"errors\\":0,\\"skipped\\":0,\\"executionTimeMs\\":42,\\"errorMessage\\":null}],"
                                + "\\"summary\\":{\\"totalTestClassesInRepo\\":5,\\"selectedTestCount\\":1,\\"skippedTestCount\\":4,\\"passedTests\\":1,\\"failedTests\\":0,\\"totalExecutionTimeMs\\":42},"
                                + "\\"futureExtraField\\":\\"ignored\\"}",
                                StandardCharsets.UTF_8);
                            case "SUCCESS_WITH_EDGES" -> Files.writeString(outputPath,
                                "{\\"status\\":\\"SUCCESS\\",\\"errorMessage\\":null,\\"warnings\\":[],\\"changedFiles\\":[],"
                                + "\\"impactedClasses\\":{\\"com.example.App\\":0,\\"com.example.AppTest\\":1},"
                                + "\\"selectedTests\\":[],\\"executionResults\\":[],"
                                + "\\"summary\\":{\\"totalTestClassesInRepo\\":1,\\"selectedTestCount\\":0,\\"skippedTestCount\\":1,\\"passedTests\\":0,\\"failedTests\\":0,\\"totalExecutionTimeMs\\":0},"
                                + "\\"dependencyEdges\\":["
                                + "{\\"source\\":\\"com.example.AppTest\\",\\"target\\":\\"com.example.App\\",\\"relationshipType\\":\\"REFERENCE\\"},"
                                + "{\\"source\\":\\"com.example.A\\",\\"target\\":\\"com.example.B\\",\\"relationshipType\\":\\"IMPORT\\"},"
                                + "{\\"source\\":\\"com.example.Base\\",\\"target\\":\\"com.example.Sub\\",\\"relationshipType\\":\\"SUBTYPE_PROPAGATION\\"},"
                                + "{\\"source\\":\\"com.example.Client\\",\\"target\\":\\"com.example.Old\\",\\"relationshipType\\":\\"REMOVED_OR_RENAMED\\"}"
                                + "]}",
                                StandardCharsets.UTF_8);
                            case "ENGINE_ERROR" -> Files.writeString(outputPath,
                                "{\\"status\\":\\"ERROR\\",\\"errorMessage\\":\\"Simulated git failure\\","
                                + "\\"warnings\\":[],\\"changedFiles\\":[],\\"impactedClasses\\":{},\\"selectedTests\\":[],\\"executionResults\\":[],"
                                + "\\"summary\\":{\\"totalTestClassesInRepo\\":0,\\"selectedTestCount\\":0,\\"skippedTestCount\\":0,\\"passedTests\\":0,\\"failedTests\\":0,\\"totalExecutionTimeMs\\":0}}",
                                StandardCharsets.UTF_8);
                            case "UNEXPECTED_STATUS" -> Files.writeString(outputPath,
                                "{\\"status\\":\\"PARTIAL\\",\\"errorMessage\\":null}", StandardCharsets.UTF_8);
                            case "NULL_STATUS" -> Files.writeString(outputPath,
                                "{\\"status\\":null,\\"errorMessage\\":null}", StandardCharsets.UTF_8);
                            case "NON_ZERO_EXIT" -> {
                                System.out.println("fake-stdout-line");
                                System.err.println("fake-stderr-line");
                                System.exit(42);
                            }
                            case "LARGE_OUTPUT" -> {
                                System.out.println("HEAD_MARKER");
                                String chunk = "X".repeat(1024);
                                for (int i = 0; i < 200; i++) {
                                    System.out.println(chunk);
                                }
                                System.out.println("TAIL_MARKER");
                                System.exit(7);
                            }
                            case "MISSING_OUTPUT" -> {
                                // Intentionally write no output file.
                            }
                            case "EMPTY_OUTPUT" -> Files.writeString(outputPath, "", StandardCharsets.UTF_8);
                            case "INVALID_JSON" -> Files.writeString(outputPath, "{not-valid-json", StandardCharsets.UTF_8);
                            case "TIMEOUT_WITH_CHILD" -> {
                                Path ownJar = Path.of(
                                        FakeEngineMain.class.getProtectionDomain()
                                                .getCodeSource()
                                                .getLocation()
                                                .toURI()
                                );
                                Path javaBin = Path.of(
                                        System.getProperty("java.home"),
                                        "bin",
                                        System.getProperty("os.name", "").toLowerCase().contains("win")
                                                ? "java.exe"
                                                : "java"
                                );
                                Process child = new ProcessBuilder(
                                        javaBin.toString(), "-jar", ownJar.toString(), "--child-sleep"
                                ).start();
                                Files.write(
                                        recordDir.resolve("pids.txt"),
                                        List.of(
                                                String.valueOf(ProcessHandle.current().pid()),
                                                String.valueOf(child.pid())
                                        ),
                                        StandardCharsets.UTF_8
                                );
                                Thread.sleep(60_000);
                            }
                            default -> {
                                System.err.println("Unknown mode: " + mode);
                                System.exit(3);
                            }
                        }
                    }

                    private static String extractJsonString(String json, String key) {
                        Pattern pattern = Pattern.compile("\\"" + Pattern.quote(key) + "\\"\\\\s*:\\\\s*\\"((?:\\\\\\\\.|[^\\"\\\\\\\\])*)\\"");
                        Matcher matcher = pattern.matcher(json);
                        if (!matcher.find()) {
                            throw new IllegalArgumentException("Key not found in JSON: " + key);
                        }
                        String raw = matcher.group(1);
                        StringBuilder out = new StringBuilder();
                        for (int i = 0; i < raw.length(); i++) {
                            char c = raw.charAt(i);
                            if (c == '\\\\' && i + 1 < raw.length()) {
                                char next = raw.charAt(++i);
                                switch (next) {
                                    case '\\\\' -> out.append('\\\\');
                                    case '"' -> out.append('"');
                                    case 'n' -> out.append('\\n');
                                    case 'r' -> out.append('\\r');
                                    case 't' -> out.append('\\t');
                                    case '/' -> out.append('/');
                                    default -> out.append(next);
                                }
                            } else {
                                out.append(c);
                            }
                        }
                        return out.toString();
                    }
                }
                """;
    }
}
