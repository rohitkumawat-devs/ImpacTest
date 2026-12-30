
package com.impactest.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Service
public class RepositoryWorkspaceService {

    private static final Logger log = LoggerFactory.getLogger(RepositoryWorkspaceService.class);

    private static final Duration CLONE_TIMEOUT =
            Duration.ofMinutes(2);

    private static final long TERMINATION_WAIT_SECONDS = 5;

    private static final Pattern WORKSPACE_KEY_PATTERN =
            Pattern.compile("[a-zA-Z0-9_-]+");

    private final Path workspaceRoot;

    public RepositoryWorkspaceService(
            @Value("${impactest.workspace.root}") String workspaceRoot) {

        this.workspaceRoot = Path.of(workspaceRoot)
                .toAbsolutePath()
                .normalize();
    }

    /**
     * Clones a public GitHub repository into its own workspace and fetches all
     * remote branches and tags into local refs so non-default branches and tags
     * resolve reliably when passed to the engine.
     *
     * @param repositoryUrl HTTPS GitHub repository URL
     * @param workspaceKey unique safe identifier for this workspace
     * @return absolute path of the cloned repository
     */
    public Path cloneRepository(
            String repositoryUrl,
            String workspaceKey) {

        validateRepositoryUrl(repositoryUrl);
        Path destination = resolveWorkspacePath(workspaceKey);

        if (Files.exists(destination)) {
            throw new IllegalStateException(
                    "Workspace already exists: " + workspaceKey);
        }

        long deadlineNanos = System.nanoTime() + CLONE_TIMEOUT.toNanos();

        try {
            Files.createDirectories(workspaceRoot);

            runGitCommand(
                    List.of(
                            "git",
                            "clone",
                            "--",
                            repositoryUrl,
                            destination.toString()
                    ),
                    deadlineNanos,
                    "Git clone"
            );

            // Detach HEAD so fetching refs/heads/* can safely update even the default branch ref.
            runGitCommand(
                    List.of(
                            "git",
                            "-C",
                            destination.toString(),
                            "checkout",
                            "--detach",
                            "HEAD"
                    ),
                    deadlineNanos,
                    "Git checkout --detach HEAD"
            );

            runGitCommand(
                    List.of(
                            "git",
                            "-C",
                            destination.toString(),
                            "fetch",
                            "--force",
                            "origin",
                            "+refs/heads/*:refs/heads/*",
                            "+refs/tags/*:refs/tags/*"
                    ),
                    deadlineNanos,
                    "Git fetch branches and tags"
            );

            return destination.toRealPath();

        } catch (IOException exception) {
            deleteDirectory(destination);
            throw new IllegalStateException(
                    "Unable to clone repository.", exception);

        } catch (RuntimeException exception) {
            deleteDirectory(destination);
            throw exception;
        }
    }

    /**
     * Exports the exact commit identified by {@code targetRef} into a clean isolated
     * workspace directory with {@code .git/} removed so container execution runs the
     * exact target source tree without Git history or hooks.
     *
     * @param clonedRepoPath path returned by {@link #cloneRepository(String, String)}
     * @param targetRef Git branch, tag, or commit SHA to materialize
     * @param exportWorkspaceKey unique safe workspace identifier for the exported tree
     * @return absolute path of the clean exported workspace directory
     */
    public Path exportCommitWorkspace(
            Path clonedRepoPath,
            String targetRef,
            String exportWorkspaceKey) {

        if (clonedRepoPath == null || !Files.isDirectory(clonedRepoPath)) {
            throw new IllegalArgumentException("Cloned repository directory does not exist.");
        }
        if (targetRef == null || targetRef.isBlank() || targetRef.startsWith("-")
                || targetRef.contains("\n") || targetRef.contains("\r")) {
            throw new IllegalArgumentException("Invalid target Git reference.");
        }

        Path destination = resolveWorkspacePath(exportWorkspaceKey);
        if (Files.exists(destination)) {
            throw new IllegalStateException("Workspace already exists: " + exportWorkspaceKey);
        }

        long deadlineNanos = System.nanoTime() + CLONE_TIMEOUT.toNanos();

        try {
            Files.createDirectories(workspaceRoot);

            String resolvedSha = runGitCommandForOutput(
                    List.of(
                            "git",
                            "-C",
                            clonedRepoPath.toString(),
                            "rev-parse",
                            "--verify",
                            "--end-of-options",
                            targetRef + "^{commit}"
                    ),
                    deadlineNanos,
                    "Git resolve targetRef"
            ).trim();

            if (!resolvedSha.matches("^[0-9a-f]{40}$")) {
                throw new IllegalStateException("Resolved targetRef is not a valid commit SHA.");
            }

            runGitCommand(
                    List.of(
                            "git",
                            "clone",
                            "--no-hardlinks",
                            "--",
                            clonedRepoPath.toString(),
                            destination.toString()
                    ),
                    deadlineNanos,
                    "Git local export clone"
            );

            runGitCommand(
                    List.of(
                            "git",
                            "-C",
                            destination.toString(),
                            "checkout",
                            "--detach",
                            resolvedSha
                    ),
                    deadlineNanos,
                    "Git checkout targetRef"
            );

            String actualHead = runGitCommandForOutput(
                    List.of(
                            "git",
                            "-C",
                            destination.toString(),
                            "rev-parse",
                            "HEAD"
                    ),
                    deadlineNanos,
                    "Git verify exported HEAD"
            ).trim();

            if (!resolvedSha.equals(actualHead)) {
                throw new IllegalStateException(
                        "Exported workspace HEAD does not match resolved targetRef commit.");
            }

            // Strip .git so hooks/history/config are never mounted into the sandbox container.
            deleteDirectory(destination.resolve(".git"));

            return destination.toRealPath();

        } catch (IOException exception) {
            deleteDirectory(destination);
            throw new IllegalStateException("Unable to export target commit workspace.", exception);

        } catch (RuntimeException exception) {
            deleteDirectory(destination);
            throw exception;
        }
    }

    /**
     * Deletes a workspace directory created for the given key (best-effort, including
     * read-only {@code .git} files on Windows).
     *
     * @param workspaceKey safe workspace identifier
     */
    public void deleteWorkspace(String workspaceKey) {
        Path destination = resolveWorkspacePath(workspaceKey);
        deleteDirectory(destination);
    }

    private Path resolveWorkspacePath(String workspaceKey) {
        validateWorkspaceKey(workspaceKey);

        Path destination = workspaceRoot
                .resolve(workspaceKey)
                .normalize();

        if (!destination.startsWith(workspaceRoot) || destination.equals(workspaceRoot)) {
            throw new IllegalArgumentException(
                    "Invalid workspace destination.");
        }

        return destination;
    }

    private void runGitCommand(
            List<String> command,
            long deadlineNanos,
            String stepName) {
        runGitCommandForOutput(command, deadlineNanos, stepName);
    }

    private String runGitCommandForOutput(
            List<String> command,
            long deadlineNanos,
            String stepName) {

        long remainingSeconds = Math.max(
                1L,
                TimeUnit.NANOSECONDS.toSeconds(deadlineNanos - System.nanoTime()));
        if (System.nanoTime() >= deadlineNanos) {
            throw new IllegalStateException(stepName + " timed out.");
        }

        Path logFile = null;
        Process process = null;

        try {
            logFile = workspaceRoot.resolve(
                    "git-" + UUID.randomUUID() + ".log");

            ProcessBuilder processBuilder = new ProcessBuilder(command);
            processBuilder.redirectErrorStream(true);
            processBuilder.redirectOutput(
                    ProcessBuilder.Redirect.to(logFile.toFile()));

            process = processBuilder.start();

            boolean completed = process.waitFor(remainingSeconds, TimeUnit.SECONDS);

            if (!completed) {
                terminateProcessTree(process);
                throw new IllegalStateException(stepName + " timed out.");
            }

            String output = Files.exists(logFile)
                    ? Files.readString(logFile)
                    : "";

            if (process.exitValue() != 0) {
                throw new IllegalStateException(stepName + " failed: " + output);
            }
            return output;

        } catch (InterruptedException exception) {
            if (process != null) {
                terminateProcessTree(process);
            }
            Thread.currentThread().interrupt();
            throw new IllegalStateException(stepName + " was interrupted.", exception);

        } catch (IOException exception) {
            throw new IllegalStateException(stepName + " failed due to I/O error.", exception);

        } finally {
            if (logFile != null) {
                try {
                    Files.deleteIfExists(logFile);
                } catch (IOException ignored) {
                    // Log cleanup failure does not affect command result.
                }
            }
        }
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
            destroyProcessTreeForcibly(process);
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

    private void validateRepositoryUrl(String repositoryUrl) {

        try {
            URI uri = URI.create(repositoryUrl);

            String path = uri.getPath();

            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"github.com".equalsIgnoreCase(uri.getHost())
                    || uri.getUserInfo() != null
                    || uri.getPort() != -1
                    || uri.getQuery() != null
                    || uri.getFragment() != null
                    || path == null
                    || !path.matches(
                    "/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(?:\\.git)?/?")) {

                throw new IllegalArgumentException(
                        "Only valid public HTTPS GitHub repository URLs are supported.");
            }

        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "Invalid GitHub repository URL.", exception);
        }
    }

    private void validateWorkspaceKey(String workspaceKey) {

        if (workspaceKey == null
                || !WORKSPACE_KEY_PATTERN.matcher(workspaceKey).matches()) {

            throw new IllegalArgumentException(
                    "Invalid workspace identifier.");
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
                            // Windows marks .git pack/index files read-only; clear flag before deleting.
                            path.toFile().setWritable(true);
                            Files.deleteIfExists(path);
                        } catch (IOException exception) {
                            log.warn("Failed to delete workspace path {}: {}",
                                    path, exception.getMessage());
                        }
                    });
        } catch (IOException exception) {
            log.warn("Failed to traverse workspace directory {} for cleanup: {}",
                    directory, exception.getMessage());
        }
    }
}

