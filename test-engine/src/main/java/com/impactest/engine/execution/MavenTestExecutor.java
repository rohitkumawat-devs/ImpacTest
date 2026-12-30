package com.impactest.engine.execution;

import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.model.TestExecutionResult;
import com.impactest.engine.model.TestExecutionResult.Status;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class MavenTestExecutor {

    // Allowlist of safe OS/JVM/Maven variables; prevents leaking backend secrets to untrusted tests
    private static final Set<String> SAFE_ENV_VARS = Set.of(
            "PATH", "JAVA_HOME", "MAVEN_HOME", "M2_HOME", "MAVEN_OPTS",
            "SYSTEMROOT", "SYSTEMDRIVE", "WINDIR", "COMSPEC", "PATHEXT", "OS",
            "NUMBER_OF_PROCESSORS", "PROCESSOR_ARCHITECTURE",
            "TEMP", "TMP", "TMPDIR", "USERPROFILE", "HOME", "HOMEDRIVE", "HOMEPATH",
            "APPDATA", "LOCALAPPDATA", "LANG", "LC_ALL"
    );

    public List<TestExecutionResult> executeTests(Path repoRoot, List<SelectedTest> selectedTests)
            throws IOException, InterruptedException {
        return executeTests(repoRoot, selectedTests, AnalysisRequest.DEFAULT_TIMEOUT_SECONDS);
    }

    public List<TestExecutionResult> executeTests(
            Path repoRoot,
            List<SelectedTest> selectedTests,
            int timeoutSeconds
    ) throws IOException, InterruptedException {

        if (selectedTests == null || selectedTests.isEmpty()) {
            return List.of();
        }

        // 1. Delete all stale Surefire reports across single- and multi-module projects
        deleteAllSurefireReportDirs(repoRoot);

        // 2. Build Maven command with sanitized environment (strip module prefix for -Dtest)
        String testFilter = selectedTests.stream()
                .map(t -> JavaClassInfo.stripModulePrefix(t.testClass()))
                .distinct()
                .collect(Collectors.joining(","));

        ProcessBuilder pb = new ProcessBuilder(buildMavenCommand(testFilter));
        pb.directory(repoRoot.toFile());
        pb.redirectErrorStream(true);
        sanitizeEnvironment(pb.environment());

        final Process process;
        try {
            process = pb.start();
        } catch (IOException e) {
            return selectedTests.stream()
                    .map(t -> new TestExecutionResult(
                            t.testClass(),
                            Status.ERROR,
                            0, 0, 1, 0, 0,
                            "Failed to launch Maven process (is Maven installed and on PATH?): " + e.getMessage()
                    ))
                    .toList();
        }

        // Register shutdown hook so killing the engine (Ctrl+C / SIGTERM) never orphans Maven
        Thread shutdownHook = new Thread(() -> terminateProcessTree(process));
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook);
        } catch (IllegalStateException e) {
            terminateProcessTree(process);
            throw new InterruptedException("JVM is shutting down; aborted Maven test execution.");
        }

        try {
            // 3. Drain process output on a background thread so timeout wait never blocks
            StringBuffer outputLog = new StringBuffer();
            Thread logReader = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        outputLog.append(line).append(System.lineSeparator());
                    }
                } catch (IOException ignored) {
                    // Stream closed when process is terminated
                }
            });
            logReader.setDaemon(true);
            logReader.start();

            // 4. Wait with timeout and kill entire process tree if exceeded
            boolean finished;
            try {
                finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                terminateProcessTree(process);
                Thread.currentThread().interrupt();
                throw e;
            }

            if (!finished) {
                terminateProcessTree(process);
                logReader.join(2000);

                return selectedTests.stream()
                        .map(test -> new TestExecutionResult(
                                test.testClass(),
                                Status.ERROR,
                                0, 0, 1, 0,
                                timeoutSeconds * 1000L,
                                "Test execution timed out after " + timeoutSeconds + " seconds and process tree was terminated."
                        ))
                        .toList();
            }

            logReader.join(5000);
            int exitCode = process.exitValue();

            // 5. Recursively locate all generated Surefire XML reports (supports multi-module + @Nested)
            List<Path> allReportXmls = findAllSurefireXmls(repoRoot);

            List<TestExecutionResult> results = new ArrayList<>();
            for (SelectedTest test : selectedTests) {
                String moduleRoot = JavaClassInfo.extractModuleRoot(test.testClass());
                String className = JavaClassInfo.stripModulePrefix(test.testClass());
                String exactName = "TEST-" + className + ".xml";
                String nestedPrefix = "TEST-" + className + "$";

                List<Path> matchingXmls = allReportXmls.stream()
                        .filter(p -> {
                            String normalized = p.toString().replace('\\', '/');
                            if (!moduleRoot.isEmpty()
                                    && !normalized.contains("/" + moduleRoot + "/target/surefire-reports/")) {
                                return false;
                            }
                            String fileName = p.getFileName().toString();
                            return fileName.equals(exactName)
                                    || (fileName.startsWith(nestedPrefix) && fileName.endsWith(".xml"));
                        })
                        .toList();

                if (!matchingXmls.isEmpty()) {
                    results.add(parseAndAggregateReports(test.testClass(), matchingXmls));
                } else {
                    String tail = outputLog.length() > 600
                            ? outputLog.substring(outputLog.length() - 600)
                            : outputLog.toString();
                    String reason = (exitCode != 0)
                            ? "Maven exited with code " + exitCode + " and no Surefire report was generated. Output tail: " + tail.trim()
                            : "Surefire report not found for selected test class.";
                    results.add(new TestExecutionResult(
                            test.testClass(),
                            Status.ERROR,
                            0, 0, 1, 0, 0,
                            reason
                    ));
                }
            }

            // Safety check: never report all PASSED if Maven exited with a non-zero code
            boolean anyFailureOrError = results.stream()
                    .anyMatch(r -> r.status() == Status.FAILED || r.status() == Status.ERROR);

            if (exitCode != 0 && !anyFailureOrError) {
                List<TestExecutionResult> adjusted = new ArrayList<>();
                for (TestExecutionResult r : results) {
                    adjusted.add(new TestExecutionResult(
                            r.testClass(),
                            Status.ERROR,
                            r.testsRun(),
                            r.failures(),
                            r.errors() + 1,
                            r.skipped(),
                            r.executionTimeMs(),
                            "Maven process exited with non-zero code (" + exitCode + ") despite passing Surefire XML."
                    ));
                }
                return adjusted;
            }

            return results;
        } finally {
            removeShutdownHookSafely(shutdownHook);
        }
    }

    private void removeShutdownHookSafely(Thread hook) {
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ignored) {
            // JVM shutdown already in progress
        }
    }

    private void sanitizeEnvironment(Map<String, String> env) {
        Map<String, String> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : env.entrySet()) {
            if (SAFE_ENV_VARS.contains(entry.getKey().toUpperCase(Locale.ROOT))) {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        env.clear();
        env.putAll(filtered);
    }

    private void deleteAllSurefireReportDirs(Path repoRoot) throws IOException {
        if (!Files.exists(repoRoot)) {
            return;
        }
        List<Path> reportDirs;
        try (Stream<Path> walk = Files.walk(repoRoot)) {
            reportDirs = walk
                    .filter(Files::isDirectory)
                    .filter(p -> p.endsWith(Path.of("target", "surefire-reports")))
                    .toList();
        }
        for (Path dir : reportDirs) {
            deleteDirectoryIfExists(dir);
        }
    }

    private List<Path> findAllSurefireXmls(Path repoRoot) throws IOException {
        if (!Files.exists(repoRoot)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(repoRoot)) {
            return walk
                    .filter(Files::isRegularFile)
                    .filter(p -> {
                        String normalized = p.toString().replace('\\', '/');
                        String fileName = p.getFileName().toString();
                        return normalized.contains("/target/surefire-reports/")
                                && fileName.startsWith("TEST-")
                                && fileName.endsWith(".xml");
                    })
                    .toList();
        }
    }

    private void deleteDirectoryIfExists(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
        }
    }

    private void terminateProcessTree(Process process) {
        ProcessHandle handle = process.toHandle();
        handle.descendants().forEach(ProcessHandle::destroyForcibly);
        handle.destroyForcibly();
        process.destroyForcibly();
    }

    private List<String> buildMavenCommand(String testFilter) {
        boolean isWindows = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");
        List<String> command = new ArrayList<>();

        if (isWindows) {
            command.add("cmd.exe");
            command.add("/c");
            command.add("mvn");
        } else {
            command.add("mvn");
        }

        command.add("test");
        command.add("-Dtest=" + testFilter);
        command.add("-DfailIfNoTests=false");
        return command;
    }

    private TestExecutionResult parseAndAggregateReports(String testClass, List<Path> xmlFiles) {
        int totalRun = 0;
        int totalFailures = 0;
        int totalErrors = 0;
        int totalSkipped = 0;
        long totalTimeMs = 0;
        String firstErrorMessage = null;

        try {
            DocumentBuilder builder = createSecureDocumentBuilder();

            for (Path xmlFile : xmlFiles) {
                Document doc = builder.parse(xmlFile.toFile());
                Element suite = doc.getDocumentElement();

                totalRun += parseIntAttr(suite, "tests");
                totalFailures += parseIntAttr(suite, "failures");
                totalErrors += parseIntAttr(suite, "errors");
                totalSkipped += parseIntAttr(suite, "skipped");
                totalTimeMs += Math.round(parseDoubleAttr(suite, "time") * 1000.0);

                if (firstErrorMessage == null) {
                    firstErrorMessage = extractErrorMessage(doc);
                }
            }

            Status status;
            if (totalErrors > 0) {
                status = Status.ERROR;
            } else if (totalFailures > 0) {
                status = Status.FAILED;
            } else if (totalRun > 0 && totalSkipped == totalRun) {
                status = Status.SKIPPED;
            } else {
                status = Status.PASSED;
            }

            return new TestExecutionResult(
                    testClass, status, totalRun, totalFailures, totalErrors, totalSkipped, totalTimeMs, firstErrorMessage
            );
        } catch (Exception e) {
            return new TestExecutionResult(
                    testClass, Status.ERROR, 0, 0, 1, 0, 0,
                    "Failed to parse Surefire XML report: " + e.getMessage()
            );
        }
    }

    private DocumentBuilder createSecureDocumentBuilder() throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder();
    }

    private String extractErrorMessage(Document doc) {
        NodeList failures = doc.getElementsByTagName("failure");
        if (failures.getLength() > 0) {
            Element el = (Element) failures.item(0);
            String msg = el.getAttribute("message");
            return msg.isEmpty() ? el.getTextContent().trim() : msg;
        }

        NodeList errors = doc.getElementsByTagName("error");
        if (errors.getLength() > 0) {
            Element el = (Element) errors.item(0);
            String msg = el.getAttribute("message");
            return msg.isEmpty() ? el.getTextContent().trim() : msg;
        }

        return null;
    }

    private int parseIntAttr(Element el, String attr) {
        String val = el.getAttribute(attr);
        return val.isEmpty() ? 0 : Integer.parseInt(val);
    }

    private double parseDoubleAttr(Element el, String attr) {
        String val = el.getAttribute(attr);
        return val.isEmpty() ? 0.0 : Double.parseDouble(val);
    }
}
