package com.impactest.engine.git;

import com.impactest.engine.model.ChangedFile;
import com.impactest.engine.model.ChangedFile.ChangeType;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GitChangeDetectorTest {

    private final GitChangeDetector detector = new GitChangeDetector();

    @Test
    void detectsAddedModifiedDeletedAndFiltersNonJava(@TempDir Path tempDir) throws Exception {
        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            // 1. Initial commit on main
            Path service = tempDir.resolve("PaymentService.java");
            Path oldHelper = tempDir.resolve("OldHelper.java");
            Files.writeString(service, "public class PaymentService {}");
            Files.writeString(oldHelper, "public class OldHelper {}");

            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial commit").call();

            // 2. Create feature branch and make changes
            git.checkout().setCreateBranch(true).setName("feature/payment-update").call();

            Files.writeString(service, "public class PaymentService { void pay() {} }"); // MODIFIED
            Files.delete(oldHelper);                                                     // DELETED
            Files.writeString(tempDir.resolve("NewValidator.java"), "public class NewValidator {}"); // ADDED
            Files.writeString(tempDir.resolve("README.md"), "# Docs");                   // NON-JAVA

            git.add().addFilepattern(".").call();
            git.add().setUpdate(true).addFilepattern(".").call();
            git.commit().setMessage("Update payment logic").call();
        }

        // Test with javaFilesOnly = true
        List<ChangedFile> javaChanges = detector.detectChangedFiles(
                tempDir.toString(), "main", "feature/payment-update", true
        );

        assertEquals(3, javaChanges.size());
        assertTrue(javaChanges.contains(new ChangedFile("PaymentService.java", ChangeType.MODIFIED)));
        assertTrue(javaChanges.contains(new ChangedFile("OldHelper.java", ChangeType.DELETED)));
        assertTrue(javaChanges.contains(new ChangedFile("NewValidator.java", ChangeType.ADDED)));

        // Test with javaFilesOnly = false
        List<ChangedFile> allChanges = detector.detectChangedFiles(
                tempDir.toString(), "main", "feature/payment-update", false
        );

        assertEquals(4, allChanges.size());
        assertTrue(allChanges.contains(new ChangedFile("README.md", ChangeType.ADDED)));
    }

    @Test
    void throwsOnInvalidRepositoryPath(@TempDir Path emptyDir) {
        assertThrows(IllegalArgumentException.class, () ->
                detector.detectChangedFiles(emptyDir.toString(), "main", "feature", true)
        );
    }

    @Test
    void throwsOnInvalidGitRef(@TempDir Path tempDir) throws Exception {
        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(tempDir.resolve("App.java"), "public class App {}");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init").call();
        }

        assertThrows(IllegalArgumentException.class, () ->
                detector.detectChangedFiles(tempDir.toString(), "main", "non-existent-branch", true)
        );
    }
}
