package com.impactest.backend.service;

import com.impactest.backend.engine.EngineAnalysisRequest;
import com.impactest.backend.engine.EngineAnalysisResponse;
import com.impactest.backend.engine.EngineExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

@Service
public class EngineExecutionService {

    private static final Logger log = LoggerFactory.getLogger(EngineExecutionService.class);

    private static final String SUCCESS_STATUS = "SUCCESS";
    private static final int HEAD_OUTPUT_BYTES = 16 * 1024;
    private static final int TAIL_OUTPUT_BYTES = 48 * 1024;
    private static final int STREAM_BUFFER_BYTES = 4096;
    private static final long TERMINATION_WAIT_SECONDS = 5;
    private static final long OUTPUT_DRAIN_WAIT_MILLIS = 2000;
    private static final long OUTPUT_CLOSE_WAIT_MILLIS = 500;

    private final ObjectMapper objectMapper;
    private final Path engineJarPath;
    private final long timeoutBufferSeconds;
    private final String javaExecutable;

    public EngineExecutionService(
            ObjectMapper objectMapper,
            @Value("${impactest.engine.jar-path}") String engineJarPath,
            @Value("${impactest.engine.timeout-buffer-seconds:60}") long timeoutBufferSeconds) {

        if (objectMapper == null) {
            throw new IllegalArgumentException("ObjectMapper must not be null.");
        }
        if (engineJarPath == null || engineJarPath.isBlank()) {
            throw new IllegalArgumentException("Engine JAR path must not be blank.");
        }
        if (timeoutBufferSeconds < 0) {
            throw new IllegalArgumentException("Engine timeout buffer must not be negative.");
        }

        this.objectMapper = objectMapper;
        this.engineJarPath = Path.of(engineJarPath).toAbsolutePath().normalize();
        this.timeoutBufferSeconds = timeoutBufferSeconds;
        this.javaExecutable = resolveJavaExecutable();
    }

    /**
     * Executes the packaged ImpacTest engine JAR for the given request using isolated
     * temporary JSON files and returns the validated analysis response.
     *
     * @param request engine request parameters
     * @return validated {@link EngineAnalysisResponse} with status {@code SUCCESS}
     */
    public EngineAnalysisResponse executeAnalysis(EngineAnalysisRequest request) {
        validateRequest(request);

        if (!Files.isRegularFile(engineJarPath)) {
            throw new EngineExecutionException(
                    "Engine JAR file not found at: " + engineJarPath);
        }

        Path tempDir = null;
        Process process = null;
        Thread outputReaderThread = null;
        BoundedOutputCollector outputCollector = new BoundedOutputCollector(
                HEAD_OUTPUT_BYTES, TAIL_OUTPUT_BYTES);
        boolean processExited = false;

        try {
            tempDir = Files.createTempDirectory("impactest-engine-");
            Path requestFile = tempDir.resolve("request.json");
            Path responseFile = tempDir.resolve("response.json");

            objectMapper.writeValue(requestFile, request);

            List<String> command = List.of(
                    javaExecutable,
                    "-jar",
                    engineJarPath.toString(),
                    "--input",
                    requestFile.toString(),
                    "--output",
                    responseFile.toString()
            );

            ProcessBuilder processBuilder = new ProcessBuilder(command);
            processBuilder.redirectErrorStream(true);

            process = processBuilder.start();
            closeQuietly(process.getOutputStream());

            InputStream processOutput = process.getInputStream();
            outputReaderThread = startOutputReader(processOutput, outputCollector);

            long totalTimeoutSeconds = (long) request.effectiveTimeoutSeconds() + timeoutBufferSeconds;
            boolean completed = process.waitFor(totalTimeoutSeconds, TimeUnit.SECONDS);

            if (!completed) {
                terminateProcessTree(process);
                processExited = true;
                String capturedOutput = finishOutputReader(outputReaderThread, processOutput, outputCollector);
                throw new EngineExecutionException(
                        "Engine execution timed out after " + totalTimeoutSeconds + " seconds."
                                + formatOutputSuffix(capturedOutput),
                        null,
                        null,
                        capturedOutput);
            }

            processExited = true;
            int exitCode = process.exitValue();
            String capturedOutput = finishOutputReader(outputReaderThread, processOutput, outputCollector);

            if (exitCode != 0) {
                throw new EngineExecutionException(
                        "Engine exited with non-zero code " + exitCode + "."
                                + formatOutputSuffix(capturedOutput),
                        exitCode,
                        null,
                        capturedOutput);
            }

            if (!Files.isRegularFile(responseFile)) {
                throw new EngineExecutionException(
                        "Engine completed with exit code 0 but did not produce an output JSON file."
                                + formatOutputSuffix(capturedOutput),
                        exitCode,
                        null,
                        capturedOutput);
            }

            if (Files.size(responseFile) == 0) {
                throw new EngineExecutionException(
                        "Engine produced an empty output JSON file."
                                + formatOutputSuffix(capturedOutput),
                        exitCode,
                        null,
                        capturedOutput);
            }

            EngineAnalysisResponse response = readResponse(responseFile, exitCode, capturedOutput);

            if (!SUCCESS_STATUS.equals(response.status())) {
                String engineError = (response.errorMessage() != null && !response.errorMessage().isBlank())
                        ? " Error: " + response.errorMessage()
                        : "";
                throw new EngineExecutionException(
                        "Engine returned non-success status '" + response.status() + "'."
                                + engineError
                                + formatOutputSuffix(capturedOutput),
                        exitCode,
                        response.status(),
                        capturedOutput);
            }

            log.debug("Engine execution succeeded. Selected tests: {}",
                    response.summary() != null ? response.summary().selectedTestCount() : "unknown");
            return response;

        } catch (InterruptedException exception) {
            if (process != null) {
                terminateProcessTree(process);
                processExited = true;
            }
            String capturedOutput = process != null
                    ? finishOutputReader(outputReaderThread, process.getInputStream(), outputCollector)
                    : "";
            Thread.currentThread().interrupt();
            throw new EngineExecutionException(
                    "Engine execution was interrupted." + formatOutputSuffix(capturedOutput),
                    null,
                    null,
                    capturedOutput,
                    exception);

        } catch (JacksonException exception) {
            throw new EngineExecutionException(
                    "Failed to serialize engine request JSON: " + exception.getMessage(),
                    exception);

        } catch (IOException exception) {
            throw new EngineExecutionException(
                    "I/O failure while executing engine: " + exception.getMessage(),
                    exception);

        } finally {
            if (process != null && !processExited) {
                terminateProcessTree(process);
            }
            if (process != null && outputReaderThread != null && outputReaderThread.isAlive()) {
                finishOutputReader(outputReaderThread, process.getInputStream(), outputCollector);
            }
            deleteDirectory(tempDir);
        }
    }

    private EngineAnalysisResponse readResponse(
            Path responseFile,
            int exitCode,
            String capturedOutput) {
        try {
            EngineAnalysisResponse response = objectMapper.readValue(
                    responseFile, EngineAnalysisResponse.class);
            if (response == null) {
                throw new EngineExecutionException(
                        "Engine output JSON deserialized to null." + formatOutputSuffix(capturedOutput),
                        exitCode,
                        null,
                        capturedOutput);
            }
            return response;
        } catch (JacksonException exception) {
            throw new EngineExecutionException(
                    "Engine produced invalid JSON output: " + exception.getMessage()
                            + formatOutputSuffix(capturedOutput),
                    exitCode,
                    null,
                    capturedOutput,
                    exception);
        }
    }

    private void validateRequest(EngineAnalysisRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("Engine analysis request must not be null.");
        }
        if (request.repoPath() == null || request.repoPath().isBlank()) {
            throw new IllegalArgumentException("Repository path must not be blank.");
        }
        if (request.baseRef() == null || request.baseRef().isBlank()) {
            throw new IllegalArgumentException("Base ref must not be blank.");
        }
        if (request.targetRef() == null || request.targetRef().isBlank()) {
            throw new IllegalArgumentException("Target ref must not be blank.");
        }
        if (request.timeoutSeconds() != null && request.timeoutSeconds() <= 0) {
            throw new IllegalArgumentException("Timeout seconds must be greater than zero.");
        }
    }

    private Thread startOutputReader(
            InputStream stream,
            BoundedOutputCollector collector) {
        Thread thread = new Thread(() -> {
            byte[] buffer = new byte[STREAM_BUFFER_BYTES];
            try {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    collector.append(buffer, 0, read);
                }
            } catch (IOException ignored) {
                // Stream closed during process termination or shutdown.
            }
        }, "impactest-engine-output-reader");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private String finishOutputReader(
            Thread readerThread,
            InputStream stream,
            BoundedOutputCollector collector) {
        if (readerThread != null) {
            boolean interrupted = false;
            try {
                readerThread.join(OUTPUT_DRAIN_WAIT_MILLIS);
            } catch (InterruptedException e) {
                interrupted = true;
            }
            if (readerThread.isAlive()) {
                // Close stream and interrupt reader if a stubborn descendant keeps the pipe open.
                closeQuietly(stream);
                readerThread.interrupt();
                try {
                    readerThread.join(OUTPUT_CLOSE_WAIT_MILLIS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return collector.buildOutput();
    }

    private void terminateProcessTree(Process process) {
        boolean interrupted = false;
        try {
            destroyProcessTreeForcibly(process);
            long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(TERMINATION_WAIT_SECONDS);
            while (process.isAlive()) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    break;
                }
                try {
                    process.waitFor(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            // Second pass in case a child spawned concurrently during teardown.
            destroyProcessTreeForcibly(process);
            awaitAliveDescendants(process, deadlineNanos);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void destroyProcessTreeForcibly(Process process) {
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            descendants.addAll(process.descendants().toList());
        } catch (UnsupportedOperationException ignored) {
            // Platform does not expose descendant handles.
        }
        Collections.reverse(descendants);
        for (ProcessHandle descendant : descendants) {
            try {
                if (descendant.isAlive()) {
                    descendant.destroyForcibly();
                }
            } catch (RuntimeException ignored) {
                // Process may have exited concurrently.
            }
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
    }

    private void awaitAliveDescendants(Process process, long deadlineNanos) {
        List<ProcessHandle> descendants;
        try {
            descendants = process.descendants().toList();
        } catch (UnsupportedOperationException ignored) {
            return;
        }
        for (ProcessHandle descendant : descendants) {
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                break;
            }
            if (descendant.isAlive()) {
                try {
                    descendant.onExit().get(remainingNanos, TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ignored) {
                    // Best-effort wait within bounded deadline.
                }
            }
        }
    }

    private String resolveJavaExecutable() {
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            boolean isWindows = System.getProperty("os.name", "")
                    .toLowerCase(Locale.ROOT)
                    .contains("win");
            Path candidate = Path.of(javaHome, "bin", isWindows ? "java.exe" : "java");
            if (Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        return "java";
    }

    private String formatOutputSuffix(String capturedOutput) {
        if (capturedOutput == null || capturedOutput.isBlank()) {
            return "";
        }
        return " Output: " + capturedOutput;
    }

    private void closeQuietly(java.io.Closeable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Best-effort stream close.
        }
    }

    private void deleteDirectory(Path directory) {
        if (directory == null || !Files.exists(directory)) {
            return;
        }
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            log.warn("Failed to delete temporary engine path {}: {}",
                                    path, exception.getMessage());
                        }
                    });
        } catch (IOException exception) {
            log.warn("Failed to clean up temporary engine directory {}: {}",
                    directory, exception.getMessage());
        }
    }

    /**
     * Collects process output using fixed-size head and circular tail byte buffers so
     * memory usage stays bounded regardless of how much output the engine emits.
     */
    private static final class BoundedOutputCollector {

        private final byte[] head;
        private final byte[] tail;
        private int headLength;
        private int tailStart;
        private int tailLength;
        private long totalBytes;

        BoundedOutputCollector(int headCapacity, int tailCapacity) {
            this.head = new byte[headCapacity];
            this.tail = new byte[tailCapacity];
        }

        synchronized void append(byte[] buffer, int offset, int length) {
            if (length <= 0) {
                return;
            }
            totalBytes += length;

            int remainingOffset = offset;
            int remainingLength = length;

            if (headLength < head.length) {
                int toCopy = Math.min(head.length - headLength, remainingLength);
                System.arraycopy(buffer, remainingOffset, head, headLength, toCopy);
                headLength += toCopy;
                remainingOffset += toCopy;
                remainingLength -= toCopy;
            }

            if (remainingLength == 0 || tail.length == 0) {
                return;
            }

            if (remainingLength >= tail.length) {
                System.arraycopy(
                        buffer,
                        remainingOffset + remainingLength - tail.length,
                        tail,
                        0,
                        tail.length);
                tailStart = 0;
                tailLength = tail.length;
                return;
            }

            int writePos = (tailStart + tailLength) % tail.length;
            int firstChunk = Math.min(tail.length - writePos, remainingLength);
            System.arraycopy(buffer, remainingOffset, tail, writePos, firstChunk);
            int secondChunk = remainingLength - firstChunk;
            if (secondChunk > 0) {
                System.arraycopy(buffer, remainingOffset + firstChunk, tail, 0, secondChunk);
            }

            int newTailLength = tailLength + remainingLength;
            if (newTailLength > tail.length) {
                tailStart = (tailStart + (newTailLength - tail.length)) % tail.length;
                tailLength = tail.length;
            } else {
                tailLength = newTailLength;
            }
        }

        synchronized String buildOutput() {
            if (totalBytes == 0) {
                return "";
            }
            if (tailLength == 0) {
                return new String(head, 0, headLength, StandardCharsets.UTF_8).trim();
            }

            byte[] tailBytes = unwrapTail();
            long omittedBytes = totalBytes - headLength - tailLength;
            if (omittedBytes <= 0) {
                byte[] combined = new byte[headLength + tailBytes.length];
                System.arraycopy(head, 0, combined, 0, headLength);
                System.arraycopy(tailBytes, 0, combined, headLength, tailBytes.length);
                return new String(combined, StandardCharsets.UTF_8).trim();
            }

            String headText = new String(head, 0, headLength, StandardCharsets.UTF_8);
            String tailText = new String(tailBytes, StandardCharsets.UTF_8);
            return (headText + "\n... [truncated " + omittedBytes + " bytes] ...\n" + tailText).trim();
        }

        private byte[] unwrapTail() {
            byte[] result = new byte[tailLength];
            if (tailLength < tail.length || tailStart == 0) {
                System.arraycopy(tail, tailStart, result, 0, tailLength);
                return result;
            }
            int firstChunk = tail.length - tailStart;
            System.arraycopy(tail, tailStart, result, 0, firstChunk);
            System.arraycopy(tail, 0, result, firstChunk, tailLength - firstChunk);
            return result;
        }
    }
}
