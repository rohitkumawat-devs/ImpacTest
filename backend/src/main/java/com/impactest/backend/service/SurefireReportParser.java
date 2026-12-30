package com.impactest.backend.service;

import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult;
import com.impactest.backend.engine.EngineAnalysisResponse.TestExecutionResult.Status;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

@Component
public class SurefireReportParser {

    private static final int MAX_ERROR_DETAIL_CHARS = 1500;
    private static final int OOM_EXIT_CODE = 137;

    /**
     * Deletes existing {@code target/surefire-reports} directories under {@code workspaceRoot}
     * without following symbolic links.
     */
    public void deleteStaleReports(Path workspaceRoot) throws IOException {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> reportDirs;
        try (Stream<Path> walk = Files.walk(workspaceRoot)) {
            reportDirs = walk
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.endsWith(Path.of("target", "surefire-reports")))
                    .toList();
        }
        for (Path dir : reportDirs) {
            try (Stream<Path> paths = Files.walk(dir)) {
                paths.sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> {
                            try {
                                p.toFile().setWritable(true);
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                                // Best-effort cleanup of stale report files.
                            }
                        });
            }
        }
    }

    /**
     * Parses Surefire XML reports securely (XXE disabled, symlinks rejected, size-bounded)
     * and cross-checks Docker's exit code so passing XML alone is never blindly trusted.
     */
    public List<TestExecutionResult> parseResults(
            Path projectDir,
            String moduleRoot,
            List<String> fqns,
            int containerExitCode,
            String outputTail,
            long maxReportBytes,
            long maxTotalReportBytes) {

        long remainingBudget = Math.max(0L, maxTotalReportBytes);
        List<Path> availableXmls = findSurefireXmls(projectDir, moduleRoot);
        List<TestExecutionResult> results = new ArrayList<>();

        for (String fqn : fqns) {
            String reportedClass = (moduleRoot == null || moduleRoot.isEmpty())
                    ? fqn
                    : moduleRoot + ":" + fqn;
            String exactName = "TEST-" + fqn + ".xml";
            String nestedPrefix = "TEST-" + fqn + "$";

            List<Path> matching = availableXmls.stream()
                    .filter(p -> {
                        String fileName = p.getFileName().toString();
                        return fileName.equals(exactName)
                                || (fileName.startsWith(nestedPrefix) && fileName.endsWith(".xml"));
                    })
                    .toList();

            if (matching.isEmpty()) {
                results.add(new TestExecutionResult(
                        reportedClass,
                        Status.ERROR,
                        0, 0, 1, 0, 0L,
                        missingReportMessage(containerExitCode, outputTail)
                ));
                continue;
            }

            ParsedAggregate aggregate = parseAndAggregate(
                    reportedClass, matching, maxReportBytes, remainingBudget);
            remainingBudget = Math.max(0L, remainingBudget - aggregate.bytesRead());
            results.add(aggregate.result());
        }

        if (containerExitCode != 0) {
            boolean anyFailureOrError = results.stream()
                    .anyMatch(r -> r.status() == Status.FAILED || r.status() == Status.ERROR);
            if (!anyFailureOrError) {
                String exitMsg = formatNonZeroExitOverride(containerExitCode, outputTail);
                return results.stream()
                        .map(r -> new TestExecutionResult(
                                r.testClass(),
                                Status.ERROR,
                                r.testsRun(),
                                r.failures(),
                                r.errors() + 1,
                                r.skipped(),
                                r.executionTimeMs(),
                                exitMsg
                        ))
                        .toList();
            }
        }

        return results;
    }

    private record ParsedAggregate(TestExecutionResult result, long bytesRead) {
    }

    private List<Path> findSurefireXmls(Path projectDir, String moduleRoot) {
        if (projectDir == null || !Files.isDirectory(projectDir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        Path reportDir = projectDir.resolve("target").resolve("surefire-reports");
        if (!Files.isDirectory(reportDir, LinkOption.NOFOLLOW_LINKS)) {
            // For root single-module reactor builds, check non-symlink report directories below projectDir.
            if (moduleRoot != null && !moduleRoot.isEmpty()) {
                return List.of();
            }
            try (Stream<Path> walk = Files.walk(projectDir)) {
                return walk
                        .filter(p -> !Files.isSymbolicLink(p))
                        .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                        .filter(p -> {
                            String normalized = p.toString().replace('\\', '/');
                            String name = p.getFileName().toString();
                            return normalized.contains("/target/surefire-reports/")
                                    && name.startsWith("TEST-")
                                    && name.endsWith(".xml");
                        })
                        .toList();
            } catch (IOException e) {
                return List.of();
            }
        }

        try (Stream<Path> walk = Files.list(reportDir)) {
            return walk
                    .filter(p -> !Files.isSymbolicLink(p))
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith("TEST-") && name.endsWith(".xml");
                    })
                    .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private ParsedAggregate parseAndAggregate(
            String reportedClass,
            List<Path> xmlFiles,
            long maxReportBytes,
            long remainingBudget) {

        int totalRun = 0;
        int totalFailures = 0;
        int totalErrors = 0;
        int totalSkipped = 0;
        long totalTimeMs = 0L;
        long totalBytesRead = 0L;
        String firstError = null;

        try {
            DocumentBuilder builder = createSecureDocumentBuilder();

            for (Path xmlFile : xmlFiles) {
                if (Files.isSymbolicLink(xmlFile) || !Files.isRegularFile(xmlFile, LinkOption.NOFOLLOW_LINKS)) {
                    return errorAggregate(reportedClass, totalBytesRead,
                            "Rejected non-regular or symlink Surefire report: " + xmlFile.getFileName());
                }

                long size = Files.size(xmlFile);
                long allowedBytes = Math.min(maxReportBytes, remainingBudget - totalBytesRead);
                if (allowedBytes <= 0 || size > allowedBytes) {
                    return errorAggregate(reportedClass, totalBytesRead,
                            "Surefire XML report exceeded allowed size limit (" + size + " bytes): " + xmlFile.getFileName());
                }

                byte[] bytes = readBounded(xmlFile, allowedBytes);
                if (bytes == null) {
                    return errorAggregate(reportedClass, totalBytesRead,
                            "Surefire XML report grew past allowed size limit while reading: " + xmlFile.getFileName());
                }
                totalBytesRead += bytes.length;

                Document doc = builder.parse(new ByteArrayInputStream(bytes));
                Element suite = doc.getDocumentElement();
                if (suite == null || !"testsuite".equals(suite.getTagName())) {
                    return errorAggregate(reportedClass, totalBytesRead,
                            "Malformed Surefire XML report (expected <testsuite> root): " + xmlFile.getFileName());
                }

                int tests = parseNonNegativeInt(suite, "tests");
                int failures = parseNonNegativeInt(suite, "failures");
                int errors = parseNonNegativeInt(suite, "errors");
                int skipped = parseNonNegativeInt(suite, "skipped");
                double seconds = parseNonNegativeDouble(suite, "time");

                totalRun += tests;
                totalFailures += failures;
                totalErrors += errors;
                totalSkipped += skipped;
                totalTimeMs += Math.round(seconds * 1000.0);

                if (firstError == null) {
                    firstError = extractErrorMessage(doc);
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

            return new ParsedAggregate(
                    new TestExecutionResult(
                            reportedClass, status, totalRun, totalFailures, totalErrors, totalSkipped,
                            totalTimeMs, trimDetail(firstError)),
                    totalBytesRead
            );
        } catch (Exception e) {
            return errorAggregate(reportedClass, totalBytesRead,
                    "Failed to parse Surefire XML report safely: " + trimDetail(e.getMessage()));
        }
    }

    private byte[] readBounded(Path file, long maxBytes) throws IOException {
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = in.readNBytes((int) Math.min(Integer.MAX_VALUE - 8, maxBytes + 1));
            if (buffer.length > maxBytes) {
                return null;
            }
            return buffer;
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

    private int parseNonNegativeInt(Element el, String attr) {
        String val = el.getAttribute(attr);
        if (val == null || val.isBlank()) {
            return 0;
        }
        int parsed = Integer.parseInt(val.trim());
        if (parsed < 0) {
            throw new IllegalArgumentException("Negative attribute value for '" + attr + "'");
        }
        return parsed;
    }

    private double parseNonNegativeDouble(Element el, String attr) {
        String val = el.getAttribute(attr);
        if (val == null || val.isBlank()) {
            return 0.0;
        }
        double parsed = Double.parseDouble(val.trim());
        if (!Double.isFinite(parsed) || parsed < 0.0) {
            throw new IllegalArgumentException("Invalid attribute value for '" + attr + "'");
        }
        return parsed;
    }

    private String extractErrorMessage(Document doc) {
        NodeList failures = doc.getElementsByTagName("failure");
        if (failures.getLength() > 0) {
            Element el = (Element) failures.item(0);
            String msg = el.getAttribute("message");
            return (msg == null || msg.isBlank()) ? el.getTextContent().trim() : msg.trim();
        }
        NodeList errors = doc.getElementsByTagName("error");
        if (errors.getLength() > 0) {
            Element el = (Element) errors.item(0);
            String msg = el.getAttribute("message");
            return (msg == null || msg.isBlank()) ? el.getTextContent().trim() : msg.trim();
        }
        return null;
    }

    private ParsedAggregate errorAggregate(String reportedClass, long bytesRead, String message) {
        return new ParsedAggregate(
                new TestExecutionResult(reportedClass, Status.ERROR, 0, 0, 1, 0, 0L, trimDetail(message)),
                bytesRead
        );
    }

    private String missingReportMessage(int exitCode, String outputTail) {
        String base = (exitCode == OOM_EXIT_CODE)
                ? "Sandbox container exited with code 137 (likely out of memory) before producing a Surefire report."
                : (exitCode != 0)
                        ? "Sandbox container exited with code " + exitCode + " and no Surefire report was generated."
                        : "Surefire report not found for selected test class.";
        return appendTail(base, outputTail);
    }

    private String formatNonZeroExitOverride(int exitCode, String outputTail) {
        String base = (exitCode == OOM_EXIT_CODE)
                ? "Sandbox container exited with code 137 (likely out of memory) despite passing Surefire XML."
                : "Sandbox container exited with non-zero code (" + exitCode + ") despite passing Surefire XML.";
        return appendTail(base, outputTail);
    }

    private String appendTail(String message, String outputTail) {
        if (outputTail == null || outputTail.isBlank()) {
            return trimDetail(message);
        }
        String tail = outputTail.length() > 600
                ? outputTail.substring(outputTail.length() - 600)
                : outputTail;
        return trimDetail(message + " Output tail: " + tail.trim());
    }

    private String trimDetail(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.length() <= MAX_ERROR_DETAIL_CHARS) {
            return trimmed;
        }
        return trimmed.substring(0, MAX_ERROR_DETAIL_CHARS - 15) + "... [truncated]";
    }
}
