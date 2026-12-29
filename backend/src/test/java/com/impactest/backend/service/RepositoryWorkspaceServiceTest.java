
package com.impactest.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RepositoryWorkspaceServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldClonePublicGitHubRepository() throws Exception {
        RepositoryWorkspaceService service =
                new RepositoryWorkspaceService(tempDir.toString());

        Path clonedPath = service.cloneRepository(
                "https://github.com/octocat/Hello-World.git",
                "test-workspace"
        );

        assertTrue(Files.exists(clonedPath));
        assertTrue(Files.exists(clonedPath.resolve(".git")));
        assertTrue(Files.isDirectory(clonedPath));
    }

    @Test
    void shouldRejectInvalidWorkspaceKey() {
        RepositoryWorkspaceService service =
                new RepositoryWorkspaceService(tempDir.toString());

        assertThrows(
                IllegalArgumentException.class,
                () -> service.cloneRepository(
                        "https://github.com/octocat/Hello-World.git",
                        "../invalid"
                )
        );
    }

    @Test
    void shouldRejectNonGitHubRepositoryUrl() {
        RepositoryWorkspaceService service =
                new RepositoryWorkspaceService(tempDir.toString());

        assertThrows(
                IllegalArgumentException.class,
                () -> service.cloneRepository(
                        "https://example.com/user/repo.git",
                        "test-workspace"
                )
        );
    }
}
