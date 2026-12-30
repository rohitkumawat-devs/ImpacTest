package com.impactest.backend.service;

import com.impactest.backend.config.SandboxExecutionProperties;
import com.impactest.backend.engine.EngineAnalysisResponse.SelectedTest;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Executes selected JUnit test classes inside a hardened, offline Docker container.
 * Fails closed whenever sandbox execution is disabled, misconfigured, or Docker is
 * unavailable; never falls back to host-side Maven execution.
 */
@Service
public class DockerSandboxExecutor {

    private static final Logger log = LoggerFactory.getLogger(DockerSandboxExecutor.class);

    private static final Pattern FQN_PATTERN = Pattern.compile(
            "^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$");
    private static final Pattern MODULE_ROOT_PATTERN = Pattern.compile(
            "^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$");
    private static final int MAX_FILTER_LENGTH = 8192;

    private record BuildMarker(String fileName, String tool) {
    }

    private static final List<BuildMarker> NON_MAVEN_BUILD_MARKERS = List.of(
            new BuildMarker("build.gradle.kts", "Gradle"),
            new BuildMarker("build.gradle", "Gradle"),
            new BuildMarker("settings.gradle.kts", "Gradle"),
            new BuildMarker("settings.gradle", "Gradle"),
            new BuildMarker("build.xml", "Ant"),
            new BuildMarker("MODULE.bazel", "Bazel"),
            new BuildMarker("WORKSPACE.bazel", "Bazel"),
            new BuildMarker("WORKSPACE", "Bazel"),
            new BuildMarker("BUILD.bazel", "Bazel"),
            new BuildMarker("BUILD", "Bazel"),
            new BuildMarker("build.sbt", "SBT")
    );

    public record SandboxExecutionResult(
            List<TestExecutionResult> results,
            List<String> warnings) {
    }

    private record TestClassificationPlan(
            Map<String, List<String>> mavenTestsByModule,
            Map<String, Path> mavenModuleDirs,
            Map<String, TestExecutionResult> nonRunnableByKey,
            List<String> orderedKeys,
            List<TestExecutionResult> blankErrors,
            List<String> warnings) {
    }

    private record ModuleCheck(
            ModuleKind kind,
            Path realDir,
            String detail) {
    }

    private enum ModuleKind {
        MAVEN,
        UNSUPPORTED_NON_MAVEN,
        INVALID
    }
    private static final long READINESS_TIMEOUT_SECONDS = 15;
    private static final long CLEANUP_TIMEOUT_SECONDS = 15;
    private static final long TERMINATION_WAIT_SECONDS = 5;
    private static final long OUTPUT_DRAIN_WAIT_MILLIS = 2000;
    private static final long OUTPUT_CLOSE_WAIT_MILLIS = 500;
    private static final int STREAM_BUFFER_BYTES = 4096;

    private static final Set<String> SAFE_DOCKER_CLI_ENV = Set.of(
            "PATH", "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR", "COMSPEC", "PATHEXT",
            "DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_CONFIG", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH",
            "USERPROFILE", "HOME", "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA",
            "TEMP", "TMP", "TMPDIR"
    );

    private static final String CONTAINER_MAVEN_OPTS =
            "-Xmx512m -XX:+UseSerialGC -Djava.io.tmpdir=/tmp -Djansi.mode=strip -Dstyle.color=never";

    record CommandOutcome(int exitCode, boolean timedOut, boolean interrupted, String output) {
    }

    @FunctionalInterface
    interface CommandRunner {
        CommandOutcome run(List<String> command, long timeoutSeconds) throws IOException;
    }

    private final SandboxExecutionProperties properties;
    private final SurefireReportParser reportParser;
    private final CommandRunner commandRunner;

    @Autowired
    public DockerSandboxExecutor(
            SandboxExecutionProperties properties,
            SurefireReportParser reportParser) {
        this.properties = properties;
        this.reportParser = reportParser;
        this.commandRunner = this::executeProcess;
    }

    DockerSandboxExecutor(
            SandboxExecutionProperties properties,
            SurefireReportParser reportParser,
            CommandRunner commandRunner) {
        this.properties = properties;
        this.reportParser = reportParser;
        this.commandRunner = commandRunner;
    }

    /**
     * Executes only the provided selected tests inside isolated Docker containers.
     * Returns structured {@link TestExecutionResult} records, failing closed with
     * {@link Status#ERROR} if prerequisites or execution fail.
     */
    public List<TestExecutionResult> executeSelectedTests(
            Long analysisId,
            Path workspaceDir,
            List<SelectedTest> selectedTests,
            int timeoutSeconds) {
        return executeSelectedTestsWithWarnings(analysisId, workspaceDir, selectedTests, timeoutSeconds)
                .results();
    }

    /**
     * Executes only selected tests belonging to valid Maven modules inside isolated
     * Docker containers. Non-Maven modules are never passed to the Maven runner and
     * instead receive explicit {@link Status#ERROR} results plus warnings.
     */
    public SandboxExecutionResult executeSelectedTestsWithWarnings(
            Long analysisId,
            Path workspaceDir,
            List<SelectedTest> selectedTests,
            int timeoutSeconds) {

        if (selectedTests == null || selectedTests.isEmpty()) {
            return new SandboxExecutionResult(List.of(), List.of());
        }

        if (!properties.isEnabled()) {
            return new SandboxExecutionResult(
                    errorForAll(selectedTests,
                            "Docker sandbox execution is disabled (impactest.sandbox.enabled=false)."),
                    List.of());
        }

        int effectiveTimeoutSeconds = timeoutSeconds > 0
                ? Math.min(timeoutSeconds, properties.getTimeoutSeconds())
                : properties.getTimeoutSeconds();
        if (effectiveTimeoutSeconds <= 0) {
            return new SandboxExecutionResult(
                    errorForAll(selectedTests, "Sandbox timeout must be greater than zero."),
                    List.of());
        }

        Path workspaceReal;
        Path cacheReal;
        try {
            validateSandboxConfiguration();
            workspaceReal = validateDirectoryForMount(workspaceDir, "Workspace directory");
            cacheReal = validateMavenCacheDirectory(properties.getMavenCachePath());
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return new SandboxExecutionResult(
                    errorForAll(selectedTests, exception.getMessage()),
                    List.of());
        }

        TestClassificationPlan plan = classifySelectedTests(selectedTests, workspaceReal);
        Map<String, TestExecutionResult> resultsByKey = new LinkedHashMap<>(plan.nonRunnableByKey());
        List<String> warnings = new ArrayList<>(plan.warnings());

        if (!plan.mavenTestsByModule().isEmpty()) {
            // Fail closed if Docker daemon or sandbox image is unavailable.
            String readinessError = verifyDockerReadiness();
            if (readinessError != null) {
                putErrorsForModules(resultsByKey, plan.mavenTestsByModule(), readinessError);
            } else {
                boolean reportsCleared = true;
                try {
                    reportParser.deleteStaleReports(workspaceReal);
                } catch (IOException exception) {
                    putErrorsForModules(resultsByKey, plan.mavenTestsByModule(),
                            "Failed to clear stale Surefire reports before execution: " + exception.getMessage());
                    reportsCleared = false;
                }

                if (reportsCleared) {
                    long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(effectiveTimeoutSeconds);
                    for (Map.Entry<String, List<String>> entry : plan.mavenTestsByModule().entrySet()) {
                        String moduleRoot = entry.getKey();
                        List<String> fqns = entry.getValue();

                        long remainingSeconds = TimeUnit.NANOSECONDS.toSeconds(deadlineNanos - System.nanoTime());
                        List<TestExecutionResult> moduleResults;
                        if (remainingSeconds <= 0) {
                            moduleResults = errorForModule(moduleRoot, fqns,
                                    "Sandbox execution timed out after " + effectiveTimeoutSeconds + " seconds.");
                        } else {
                            Path localProjectDir = plan.mavenModuleDirs().getOrDefault(
                                    moduleRoot,
                                    moduleRoot.isEmpty() ? workspaceReal : workspaceReal.resolve(moduleRoot));
                            moduleResults = runModuleInContainer(
                                    analysisId,
                                    workspaceReal,
                                    localProjectDir,
                                    cacheReal,
                                    moduleRoot,
                                    fqns,
                                    remainingSeconds);
                        }
                        for (TestExecutionResult result : moduleResults) {
                            resultsByKey.put(result.testClass(), result);
                        }
                    }
                }
            }
        }

        List<TestExecutionResult> orderedResults = new ArrayList<>();
        orderedResults.addAll(plan.blankErrors());
        for (String key : plan.orderedKeys()) {
            TestExecutionResult result = resultsByKey.get(key);
            if (result != null) {
                orderedResults.add(result);
            }
        }
        return new SandboxExecutionResult(orderedResults, warnings);
    }

    private List<TestExecutionResult> runModuleInContainer(
            Long analysisId,
            Path workspaceReal,
            Path localProjectDir,
            Path cacheReal,
            String moduleRoot,
            List<String> fqns,
            long timeoutSeconds) {

        String containerName = buildContainerName(analysisId);
        String containerProjectDir = moduleRoot.isEmpty() ? "/workspace" : "/workspace/" + moduleRoot;
        String testFilter = String.join(",", fqns);

        List<String> command = buildDockerRunCommand(
                containerName,
                analysisId,
                workspaceReal,
                cacheReal,
                containerProjectDir,
                testFilter);

        try {
            CommandOutcome outcome = commandRunner.run(command, timeoutSeconds);

            if (outcome.interrupted()) {
                Thread.currentThread().interrupt();
                return errorForModule(moduleRoot, fqns,
                        "Sandbox execution was interrupted; container cleanup requested.");
            }

            if (outcome.timedOut()) {
                return errorForModule(moduleRoot, fqns,
                        "Sandbox execution timed out after " + timeoutSeconds + " seconds."
                                + formatOutputSuffix(outcome.output()));
            }

            return reportParser.parseResults(
                    localProjectDir,
                    moduleRoot,
                    fqns,
                    outcome.exitCode(),
                    outcome.output(),
                    properties.getMaxReportBytes(),
                    properties.getMaxTotalReportBytes());

        } catch (IOException exception) {
            return errorForModule(moduleRoot, fqns,
                    "Failed to launch Docker sandbox process: " + exception.getMessage());
        } finally {
            removeContainerQuietly(containerName);
        }
    }

    List<String> buildDockerRunCommand(
            String containerName,
            Long analysisId,
            Path workspaceReal,
            Path cacheReal,
            String containerProjectDir,
            String testFilter) {

        List<String> cmd = new ArrayList<>();
        cmd.add(properties.getDockerExecutable());
        cmd.add("run");
        cmd.add("--rm");
        cmd.add("--name");
        cmd.add(containerName);
        cmd.add("--label");
        cmd.add("impactest.managed=true");
        cmd.add("--label");
        cmd.add("impactest.analysis-id=" + (analysisId != null ? analysisId : "unknown"));
        cmd.add("--network=none");
        cmd.add("--cpus=" + properties.getCpus());
        cmd.add("--memory=" + properties.getMemory());
        cmd.add("--memory-swap=" + properties.getMemorySwap());
        cmd.add("--pids-limit=" + properties.getPidsLimit());
        cmd.add("--user=" + properties.getUser());
        cmd.add("--cap-drop=ALL");
        cmd.add("--security-opt=no-new-privileges:true");
        cmd.add("--read-only");
        cmd.add("--ulimit");
        cmd.add("nofile=" + properties.getUlimitNofile());
        cmd.add("--tmpfs");
        cmd.add("/tmp:rw,noexec,nosuid,size=" + properties.getTmpfsSize());
        cmd.add("--mount");
        cmd.add("type=bind,source=" + workspaceReal + ",target=/workspace");
        cmd.add("--mount");
        cmd.add("type=bind,source=" + cacheReal + ",target=/m2-cache,readonly");
        cmd.add("-e");
        cmd.add("MAVEN_OFFLINE=true");
        cmd.add("-e");
        cmd.add("MAVEN_REPO_LOCAL=/m2-cache");
        cmd.add("-e");
        cmd.add("MAVEN_OPTS=" + CONTAINER_MAVEN_OPTS);
        cmd.add(properties.getImage());
        cmd.add(containerProjectDir);
        cmd.add(testFilter);
        return cmd;
    }

    private String verifyDockerReadiness() {
        try {
            CommandOutcome info = commandRunner.run(
                    List.of(properties.getDockerExecutable(), "info", "--format", "{{.ServerVersion}}"),
                    READINESS_TIMEOUT_SECONDS);
            if (info.timedOut() || info.exitCode() != 0) {
                return "Docker daemon is unavailable; refusing to execute tests on host."
                        + formatOutputSuffix(info.output());
            }

            CommandOutcome inspect = commandRunner.run(
                    List.of(properties.getDockerExecutable(), "image", "inspect", "--format", "{{.Id}}", properties.getImage()),
                    READINESS_TIMEOUT_SECONDS);
            if (inspect.timedOut() || inspect.exitCode() != 0) {
                return "Sandbox Docker image not found: " + properties.getImage()
                        + ". Build it from infrastructure/sandbox first.";
            }
            return null;
        } catch (IOException exception) {
            return "Docker executable is unavailable (" + properties.getDockerExecutable()
                    + "); refusing to execute tests on host.";
        }
    }

    private void removeContainerQuietly(String containerName) {
        boolean wasInterrupted = Thread.interrupted();
        try {
            CommandOutcome outcome = commandRunner.run(
                    List.of(properties.getDockerExecutable(), "rm", "-f", containerName),
                    CLEANUP_TIMEOUT_SECONDS);
            if (outcome.exitCode() != 0 && !isNoSuchContainer(outcome.output())) {
                log.warn("Failed to remove sandbox container {} (exit {}): {}",
                        containerName, outcome.exitCode(), outcome.output());
            }
        } catch (Exception exception) {
            log.warn("Error while removing sandbox container {}: {}",
                    containerName, exception.getMessage());
        } finally {
            if (wasInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private boolean isNoSuchContainer(String output) {
        return output != null && output.toLowerCase(Locale.ROOT).contains("no such container");
    }

    private void validateSandboxConfiguration() {
        if (isBlank(properties.getDockerExecutable()) || properties.getDockerExecutable().startsWith("-")) {
            throw new IllegalArgumentException("Invalid Docker executable configuration.");
        }
        String image = properties.getImage();
        if (isBlank(image) || image.startsWith("-") || containsWhitespaceOrControl(image)) {
            throw new IllegalArgumentException("Invalid sandbox Docker image configuration.");
        }
        if (isBlank(properties.getCpus()) || properties.getCpus().startsWith("-")) {
            throw new IllegalArgumentException("Invalid sandbox CPU limit configuration.");
        }
        if (isBlank(properties.getMemory()) || isBlank(properties.getMemorySwap())) {
            throw new IllegalArgumentException("Invalid sandbox memory limit configuration.");
        }
        if (properties.getPidsLimit() <= 0) {
            throw new IllegalArgumentException("Sandbox PIDs limit must be greater than zero.");
        }
        if (isBlank(properties.getUser()) || properties.getUser().startsWith("-")) {
            throw new IllegalArgumentException("Invalid sandbox user configuration.");
        }
        if (isBlank(properties.getTmpfsSize()) || isBlank(properties.getUlimitNofile())) {
            throw new IllegalArgumentException("Invalid sandbox tmpfs or ulimit configuration.");
        }
        if (properties.getMaxReportBytes() <= 0 || properties.getMaxTotalReportBytes() <= 0) {
            throw new IllegalArgumentException("Surefire report size limits must be greater than zero.");
        }
    }

    private Path validateMavenCacheDirectory(String rawCachePath) {
        if (isBlank(rawCachePath)) {
            throw new IllegalStateException(
                    "Offline Maven cache path is not configured (impactest.sandbox.maven-cache-path). "
                            + "Refusing to mount host ~/.m2 or enable network access.");
        }
        return validateDirectoryForMount(Path.of(rawCachePath), "Offline Maven cache directory");
    }

    private Path validateDirectoryForMount(Path path, String label) {
        if (path == null || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(path)
                || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException(label + " does not exist or is not a regular directory: " + path);
        }
        Path real;
        try {
            real = path.toRealPath();
        } catch (IOException exception) {
            throw new IllegalStateException("Unable to resolve " + label + ": " + path, exception);
        }
        String text = real.toString();
        // Guard against --mount CSV option injection (e.g., ",readonly=false").
        if (text.contains(",") || text.contains("\n") || text.contains("\r")) {
            throw new IllegalArgumentException(label + " path contains unsupported characters for Docker bind mount.");
        }
        return real;
    }

    private TestClassificationPlan classifySelectedTests(
            List<SelectedTest> selectedTests,
            Path workspaceReal) {

        Map<String, Set<String>> mavenGrouped = new LinkedHashMap<>();
        Map<String, Path> mavenModuleDirs = new LinkedHashMap<>();
        Map<String, TestExecutionResult> nonRunnableByKey = new LinkedHashMap<>();
        Map<String, Integer> unsupportedCountByModule = new LinkedHashMap<>();
        Map<String, String> unsupportedDetailByModule = new LinkedHashMap<>();
        Map<String, ModuleCheck> moduleCheckCache = new LinkedHashMap<>();
        List<String> orderedKeys = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();
        List<TestExecutionResult> blankErrors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        for (SelectedTest test : selectedTests) {
            if (test == null || isBlank(test.testClass())) {
                blankErrors.add(errorResult(
                        test != null ? test.testClass() : "",
                        "Selected test class name must not be blank."));
                continue;
            }

            String raw = test.testClass().trim();
            if (!seenKeys.add(raw)) {
                continue;
            }
            orderedKeys.add(raw);

            int sep = raw.indexOf(':');
            String moduleRoot;
            String fqn;
            if (sep >= 0) {
                if (sep == 0 || raw.indexOf(':', sep + 1) >= 0) {
                    nonRunnableByKey.put(raw, errorResult(raw, "Invalid module-scoped test identifier: " + raw));
                    continue;
                }
                moduleRoot = raw.substring(0, sep);
                fqn = raw.substring(sep + 1);
            } else {
                moduleRoot = "";
                fqn = raw;
            }

            if (!FQN_PATTERN.matcher(fqn).matches()) {
                nonRunnableByKey.put(raw, errorResult(raw, "Invalid Java test class name: " + fqn));
                continue;
            }

            ModuleCheck check = moduleCheckCache.computeIfAbsent(
                    moduleRoot, key -> inspectModuleRoot(key, workspaceReal));

            if (check.kind() == ModuleKind.INVALID) {
                nonRunnableByKey.put(raw, errorResult(raw, check.detail()));
            } else if (check.kind() == ModuleKind.UNSUPPORTED_NON_MAVEN) {
                nonRunnableByKey.put(raw, errorResult(raw, check.detail()));
                unsupportedDetailByModule.putIfAbsent(moduleRoot, check.detail());
                unsupportedCountByModule.merge(moduleRoot, 1, Integer::sum);
            } else {
                mavenModuleDirs.putIfAbsent(moduleRoot, check.realDir());
                mavenGrouped.computeIfAbsent(moduleRoot, k -> new LinkedHashSet<>()).add(fqn);
            }
        }

        Map<String, List<String>> mavenTestsByModule = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : mavenGrouped.entrySet()) {
            String moduleRoot = entry.getKey();
            List<String> fqns = new ArrayList<>(entry.getValue());
            String joined = String.join(",", fqns);
            if (joined.length() > MAX_FILTER_LENGTH) {
                String msg = "Selected test filter exceeds maximum length (" + MAX_FILTER_LENGTH + ").";
                for (String fqn : fqns) {
                    String key = formatTestKey(moduleRoot, fqn);
                    nonRunnableByKey.put(key, errorResult(key, msg));
                }
                warnings.add("Skipped Docker Maven execution for module '"
                        + displayModuleName(moduleRoot) + "': " + msg);
            } else {
                mavenTestsByModule.put(moduleRoot, fqns);
            }
        }

        for (Map.Entry<String, Integer> entry : unsupportedCountByModule.entrySet()) {
            String moduleRoot = entry.getKey();
            int count = entry.getValue();
            String detail = unsupportedDetailByModule.getOrDefault(moduleRoot, "no pom.xml found");
            warnings.add("Skipped Docker Maven execution for unsupported non-Maven module '"
                    + displayModuleName(moduleRoot) + "' (" + count + " selected test"
                    + (count == 1 ? "" : "s") + " marked ERROR): " + detail);
        }

        return new TestClassificationPlan(
                mavenTestsByModule,
                mavenModuleDirs,
                nonRunnableByKey,
                orderedKeys,
                blankErrors,
                warnings);
    }

    private ModuleCheck inspectModuleRoot(String moduleRoot, Path workspaceReal) {
        if (moduleRoot.isEmpty()) {
            return inspectPomPresence("", workspaceReal);
        }

        if (isBlank(moduleRoot)
                || moduleRoot.startsWith("-")
                || moduleRoot.startsWith("/")
                || moduleRoot.endsWith("/")
                || moduleRoot.contains("\\")
                || moduleRoot.contains("..")
                || !MODULE_ROOT_PATTERN.matcher(moduleRoot).matches()
                || hasDotSegment(moduleRoot)) {
            return new ModuleCheck(ModuleKind.INVALID, null, "Invalid module path: " + moduleRoot);
        }

        Path current = workspaceReal;
        for (String segment : moduleRoot.split("/")) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                return new ModuleCheck(ModuleKind.INVALID, null,
                        "Module directory must not be or traverse a symlink: " + moduleRoot);
            }
        }

        Path candidate = current.normalize();
        if (!candidate.startsWith(workspaceReal)
                || !Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(candidate, LinkOption.NOFOLLOW_LINKS)) {
            return new ModuleCheck(ModuleKind.INVALID, null,
                    "Module directory not found inside workspace: " + moduleRoot);
        }

        Path realModule;
        try {
            realModule = candidate.toRealPath();
            if (!realModule.startsWith(workspaceReal)) {
                return new ModuleCheck(ModuleKind.INVALID, null,
                        "Module directory escapes workspace: " + moduleRoot);
            }
        } catch (IOException exception) {
            return new ModuleCheck(ModuleKind.INVALID, null,
                    "Unable to resolve module directory: " + moduleRoot);
        }

        return inspectPomPresence(moduleRoot, realModule);
    }

    private ModuleCheck inspectPomPresence(String moduleRoot, Path moduleDir) {
        Path pomFile = moduleDir.resolve("pom.xml");
        if (Files.isSymbolicLink(pomFile)) {
            String message = moduleRoot.isEmpty()
                    ? "Root pom.xml must be a regular file, not a symlink."
                    : "pom.xml in module directory must be a regular file, not a symlink: " + moduleRoot;
            return new ModuleCheck(ModuleKind.INVALID, null, message);
        }
        if (Files.isRegularFile(pomFile, LinkOption.NOFOLLOW_LINKS)) {
            return new ModuleCheck(ModuleKind.MAVEN, moduleDir, null);
        }

        String detected = detectNonMavenBuildFile(moduleDir);
        String targetLabel = moduleRoot.isEmpty() ? "repository root" : "module directory '" + moduleRoot + "'";
        String message = (detected != null)
                ? "Unsupported build system (" + detected + ") in " + targetLabel
                        + ": no pom.xml found. Docker sandbox currently executes Maven modules only."
                : "Unsupported module (no pom.xml found in " + targetLabel
                        + "; no recognized build file detected). Docker sandbox currently executes Maven modules only.";
        return new ModuleCheck(ModuleKind.UNSUPPORTED_NON_MAVEN, moduleDir, message);
    }

    private String detectNonMavenBuildFile(Path moduleDir) {
        for (BuildMarker marker : NON_MAVEN_BUILD_MARKERS) {
            Path file = moduleDir.resolve(marker.fileName());
            if (!Files.isSymbolicLink(file) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                return marker.tool() + ": " + marker.fileName();
            }
        }
        return null;
    }

    private boolean hasDotSegment(String moduleRoot) {
        for (String segment : moduleRoot.split("/")) {
            if (".".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private String displayModuleName(String moduleRoot) {
        return moduleRoot.isEmpty() ? "<root>" : moduleRoot;
    }

    private String formatTestKey(String moduleRoot, String fqn) {
        return moduleRoot.isEmpty() ? fqn : moduleRoot + ":" + fqn;
    }

    private void putErrorsForModules(
            Map<String, TestExecutionResult> resultsByKey,
            Map<String, List<String>> modules,
            String message) {
        for (Map.Entry<String, List<String>> entry : modules.entrySet()) {
            for (TestExecutionResult error : errorForModule(entry.getKey(), entry.getValue(), message)) {
                resultsByKey.put(error.testClass(), error);
            }
        }
    }

    private TestExecutionResult errorResult(String testClass, String message) {
        return new TestExecutionResult(testClass, Status.ERROR, 0, 0, 1, 0, 0L, message);
    }

    private CommandOutcome executeProcess(List<String> command, long timeoutSeconds) throws IOException {
        ProcessBuilder processBuilder = new ProcessBuilder(command);
        processBuilder.redirectErrorStream(true);
        sanitizeDockerCliEnvironment(processBuilder.environment());

        BoundedOutputCollector collector = new BoundedOutputCollector(
                properties.getMaxOutputHeadBytes(),
                properties.getMaxOutputTailBytes());

        Process process = processBuilder.start();
        closeQuietly(process.getOutputStream());

        InputStream stream = process.getInputStream();
        Thread reader = new Thread(() -> {
            byte[] buffer = new byte[STREAM_BUFFER_BYTES];
            try {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    collector.append(buffer, 0, read);
                }
            } catch (IOException ignored) {
                // Stream closed during termination.
            }
        }, "impactest-docker-output-reader");
        reader.setDaemon(true);
        reader.start();

        boolean completed;
        try {
            completed = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            terminateProcessTree(process);
            String output = finishReader(reader, stream, collector);
            Thread.currentThread().interrupt();
            return new CommandOutcome(-1, false, true, output);
        }

        if (!completed) {
            terminateProcessTree(process);
            String output = finishReader(reader, stream, collector);
            return new CommandOutcome(-1, true, false, output);
        }

        int exitCode = process.exitValue();
        String output = finishReader(reader, stream, collector);
        return new CommandOutcome(exitCode, false, false, output);
    }

    private void sanitizeDockerCliEnvironment(Map<String, String> env) {
        Map<String, String> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            if (SAFE_DOCKER_CLI_ENV.contains(entry.getKey().toUpperCase(Locale.ROOT))) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        env.clear();
        env.putAll(filtered);
    }

    private String finishReader(Thread reader, InputStream stream, BoundedOutputCollector collector) {
        boolean interrupted = false;
        try {
            reader.join(OUTPUT_DRAIN_WAIT_MILLIS);
        } catch (InterruptedException e) {
            interrupted = true;
        }
        if (reader.isAlive()) {
            closeQuietly(stream);
            reader.interrupt();
            try {
                reader.join(OUTPUT_CLOSE_WAIT_MILLIS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return collector.buildOutput();
    }

    private void terminateProcessTree(Process process) {
        boolean interrupted = false;
        try {
            destroyTree(process);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TERMINATION_WAIT_SECONDS);
            while (process.isAlive() && System.nanoTime() < deadline) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    break;
                }
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            destroyTree(process);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void destroyTree(Process process) {
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            descendants.addAll(process.descendants().toList());
        } catch (UnsupportedOperationException ignored) {
            // Platform does not expose descendants.
        }
        Collections.reverse(descendants);
        for (ProcessHandle descendant : descendants) {
            try {
                if (descendant.isAlive()) {
                    descendant.destroyForcibly();
                }
            } catch (RuntimeException ignored) {
                // Exited concurrently.
            }
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private String buildContainerName(Long analysisId) {
        String idPart = (analysisId != null && analysisId > 0) ? String.valueOf(analysisId) : "run";
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return "impactest-run-" + idPart + "-" + suffix;
    }

    private List<TestExecutionResult> errorForAll(List<SelectedTest> selectedTests, String message) {
        return selectedTests.stream()
                .map(t -> new TestExecutionResult(
                        t.testClass(), Status.ERROR, 0, 0, 1, 0, 0L, message))
                .toList();
    }

    private List<TestExecutionResult> errorForModule(String moduleRoot, List<String> fqns, String message) {
        return fqns.stream()
                .map(fqn -> new TestExecutionResult(
                        moduleRoot.isEmpty() ? fqn : moduleRoot + ":" + fqn,
                        Status.ERROR, 0, 0, 1, 0, 0L, message))
                .toList();
    }

    private String formatOutputSuffix(String output) {
        if (isBlank(output)) {
            return "";
        }
        String tail = output.length() > 600 ? output.substring(output.length() - 600) : output;
        return " Output: " + tail.trim();
    }

    private boolean containsWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Best effort.
        }
    }
}
