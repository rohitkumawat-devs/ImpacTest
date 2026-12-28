package com.impactest.engine.selection;

import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.model.ChangedFile.ChangeType;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.model.SelectedTest.Priority;
import com.impactest.engine.service.ImpactAnalysisOrchestrator;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TestSelectionFallbackRegressionTest {

    private final TestImpactSelector selector = new TestImpactSelector();
    private final ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();

    // ==================== 1. Cross-package naming collision ====================

    @Test
    void crossPackageSameSimpleNameDoesNotCollideOrOverwriteDistance() {
        JavaClassInfo paymentSvc = new JavaClassInfo(
                "com.payment.PaymentService", "PaymentService",
                "src/main/java/com/payment/PaymentService.java", false, Set.of(), Set.of());
        JavaClassInfo notificationSvc = new JavaClassInfo(
                "com.notification.PaymentService", "PaymentService",
                "src/main/java/com/notification/PaymentService.java", false, Set.of(), Set.of());
        JavaClassInfo paymentTest = new JavaClassInfo(
                "com.payment.PaymentServiceTest", "PaymentServiceTest",
                "src/test/java/com/payment/PaymentServiceTest.java", true, Set.of(), Set.of());
        JavaClassInfo notificationTest = new JavaClassInfo(
                "com.notification.PaymentServiceTest", "PaymentServiceTest",
                "src/test/java/com/notification/PaymentServiceTest.java", true, Set.of(), Set.of());

        List<JavaClassInfo> all = List.of(paymentSvc, notificationSvc, paymentTest, notificationTest);

        // Changing com.payment.PaymentService must select ONLY com.payment.PaymentServiceTest.
        List<SelectedTest> single = selector.selectImpactedTests(all, Map.of("com.payment.PaymentService", 0));
        assertEquals(List.of("com.payment.PaymentServiceTest"),
                single.stream().map(SelectedTest::testClass).toList());
        assertEquals(Priority.HIGH, single.get(0).priority());
        assertEquals(1, single.get(0).dependencyDistance());

        // When both classes are impacted at different distances, each test keeps its own package's distance.
        List<SelectedTest> both = selector.selectImpactedTests(
                all, Map.of("com.payment.PaymentService", 0, "com.notification.PaymentService", 3));
        assertEquals(2, both.size());
        assertEquals("com.payment.PaymentServiceTest", both.get(0).testClass());
        assertEquals(Priority.HIGH, both.get(0).priority());
        assertEquals(1, both.get(0).dependencyDistance());
        assertEquals("com.notification.PaymentServiceTest", both.get(1).testClass());
        assertEquals(Priority.LOW, both.get(1).priority());
        assertEquals(4, both.get(1).dependencyDistance());
    }

    // ==================== 2. Build and resource/configuration changes ====================

    @Test
    void buildModuleAndResourceConfigChangesTriggerConservativeFallbackWithClearReason(@TempDir Path tempDir) throws Exception {
        initRepoWithTwoTests(tempDir);

        for (String[] tc : new String[][]{
                {"feat-pom", "pom.xml", readPom() + "\n<!-- update -->"},
                {"feat-mvn-cfg", ".mvn/maven.config", "-B"},
                {"feat-gradle-settings", "settings.gradle", "rootProject.name = 'demo'"},
                {"feat-app-props", "src/main/resources/application.properties", "server.port=8081"},
                {"feat-res-json", "src/main/resources/config.json", "{\"mode\":\"strict\"}"},
                {"feat-config-dir", "config/runtime.conf", "enabled=true"}
        }) {
            AnalysisResponse res = commitOnBranchAndAnalyze(tempDir, tc[0], tc[1], tc[2]);
            assertEquals("SUCCESS", res.status(), tc[0]);
            assertEquals(2, res.selectedTests().size(), tc[0] + " should select all discoverable tests");
            assertFalse(res.warnings().isEmpty(), tc[0] + " should record fallback warning");
            assertTrue(res.selectedTests().stream().allMatch(t -> t.reason().startsWith("Fallback:")),
                    tc[0] + " should report a truthful fallback reason, not 'directly modified'");
        }

        // Documentation-only changes must NOT trigger fallback to run all tests.
        AnalysisResponse docsRes = commitOnBranchAndAnalyze(tempDir, "feat-docs", "README.md", "# Docs update");
        assertEquals("SUCCESS", docsRes.status());
        assertTrue(docsRes.selectedTests().isEmpty(), "Docs-only change should not run all tests");
        assertTrue(docsRes.warnings().isEmpty());
    }

    // ==================== 3. Incomplete / uncertain analysis ====================

    @Test
    void parseFailureTriggersConservativeFallbackWithoutMisleadingReason(@TempDir Path tempDir) throws Exception {
        initRepoWithTwoTests(tempDir);
        AnalysisResponse res = commitOnBranchAndAnalyze(
                tempDir, "feat-parse-err", "src/main/java/com/demo/Broken.java", "package com.demo; public class Broken {");

        assertEquals("SUCCESS", res.status());
        assertEquals(2, res.selectedTests().size(), "Parse error should fall back to all discoverable tests");
        assertTrue(res.warnings().size() >= 2, "Should include both parse error and fallback warnings");
        assertTrue(res.selectedTests().stream().allMatch(t -> t.reason().startsWith("Fallback:")));
    }

    @Test
    void unmappedChangedJavaFileTriggersConservativeFallback(@TempDir Path tempDir) throws Exception {
        initRepoWithTwoTests(tempDir);
        // src/main/java/com/build/BuilderSvc.java is skipped by JavaSourceAnalyzer.isIgnoredPath()
        // and therefore cannot be mapped to a parsed class in the dependency graph.
        AnalysisResponse res = commitOnBranchAndAnalyze(
                tempDir, "feat-unmapped", "src/main/java/com/build/BuilderSvc.java", "package com.build; public class BuilderSvc {}");

        assertEquals("SUCCESS", res.status());
        assertEquals(2, res.selectedTests().size(), "Unmapped changed Java file should trigger fallback");
        assertFalse(res.warnings().isEmpty());
        assertTrue(res.warnings().stream().anyMatch(w -> w.contains("could not be mapped")));
        assertTrue(res.selectedTests().stream().allMatch(t -> t.reason().startsWith("Fallback:")));
    }

    @Test
    void invalidRepositoryOrRefReturnsErrorNotSuccess(@TempDir Path tempDir) throws Exception {
        initRepoWithTwoTests(tempDir);
        AnalysisResponse badRef = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "non-existent-branch", false, 60));
        assertEquals("ERROR", badRef.status());
        assertNotNull(badRef.errorMessage());

        AnalysisResponse badRepo = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.resolve("missing").toString(), "main", "main", false, 60));
        assertEquals("ERROR", badRepo.status());
        assertNotNull(badRepo.errorMessage());
    }

    @Test
    void missingGraphInformationUsesConservativeFallbackWhenPassedToSelector() {
        // Simulates a caller providing fallbackOnlyTests when a changed class is absent from the graph.
        JavaClassInfo alphaTest = new JavaClassInfo(
                "com.demo.AlphaTest", "AlphaTest", "src/test/java/com/demo/AlphaTest.java", true, Set.of(), Set.of());
        JavaClassInfo betaTest = new JavaClassInfo(
                "com.demo.BetaTest", "BetaTest", "src/test/java/com/demo/BetaTest.java", true, Set.of(), Set.of());

        List<SelectedTest> selected = selector.selectImpactedTests(
                List.of(alphaTest, betaTest),
                Map.of("com.demo.AlphaTest", 0, "com.demo.BetaTest", 0),
                Set.of("com.demo.AlphaTest", "com.demo.BetaTest"),
                "Fallback: changed class missing from dependency graph"
        );

        assertEquals(2, selected.size());
        assertTrue(selected.stream().allMatch(t -> t.priority() == Priority.HIGH
                && t.reason().equals("Fallback: changed class missing from dependency graph")));
    }

    // ==================== 4. No-change scenario ====================

    @Test
    void noChangeBetweenRefsSelectsZeroTestsWithoutFallback(@TempDir Path tempDir) throws Exception {
        initRepoWithTwoTests(tempDir);
        AnalysisResponse res = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "main", false, 60));

        assertEquals("SUCCESS", res.status());
        assertTrue(res.changedFiles().isEmpty());
        assertTrue(res.selectedTests().isEmpty(), "No changes should not trigger fallback");
        assertTrue(res.warnings().isEmpty());
        assertEquals(2, res.summary().totalTestClassesInRepo());
        assertEquals(2, res.summary().skippedTestCount());
    }

    // ==================== 5. Deleted and renamed production classes ====================

    @Test
    void deletedAndRenamedClassesSelectAffectedTestsWithoutCrossPackageCollision(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "pom.xml", readPom());
        writeFile(tempDir, "src/main/java/com/demo/OldSvc.java", """
                package com.demo;
                public class OldSvc {
                    public int a() { return 1; }
                    public int b() { return 2; }
                    public int c() { return 3; }
                }
                """);
        writeFile(tempDir, "src/main/java/com/demo/CallerSvc.java",
                "package com.demo; public class CallerSvc { OldSvc o = new OldSvc(); }");
        writeFile(tempDir, "src/test/java/com/demo/CallerSvcTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class CallerSvcTest { CallerSvc c = new CallerSvc(); @Test void t(){} }");
        writeFile(tempDir, "src/main/java/com/other/OldSvc.java",
                "package com.other; public class OldSvc {}");
        writeFile(tempDir, "src/test/java/com/other/OtherCallerTest.java",
                "package com.other; import org.junit.jupiter.api.Test; class OtherCallerTest { OldSvc o = new OldSvc(); @Test void t(){} }");

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            configureGitUser(git);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").call();

            // Delete com.demo.OldSvc while com.other.OldSvc remains
            git.checkout().setCreateBranch(true).setName("feat-delete").call();
            Files.delete(tempDir.resolve("src/main/java/com/demo/OldSvc.java"));
            git.rm().addFilepattern("src/main/java/com/demo/OldSvc.java").call();
            git.commit().setMessage("delete com.demo.OldSvc").call();

            // Rename com.demo.OldSvc -> com.demo.NewSvc
            git.checkout().setName("main").call();
            git.checkout().setCreateBranch(true).setName("feat-rename").call();
            Files.delete(tempDir.resolve("src/main/java/com/demo/OldSvc.java"));
            writeFile(tempDir, "src/main/java/com/demo/NewSvc.java", """
                    package com.demo;
                    public class NewSvc {
                        public int a() { return 1; }
                        public int b() { return 2; }
                        public int c() { return 3; }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.rm().addFilepattern("src/main/java/com/demo/OldSvc.java").call();
            git.commit().setMessage("rename OldSvc to NewSvc").call();
        }

        AnalysisResponse delRes = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-delete", false, 60));
        assertEquals("SUCCESS", delRes.status());
        assertTrue(delRes.changedFiles().stream().anyMatch(cf -> cf.changeType() == ChangeType.DELETED));
        List<String> delSelected = delRes.selectedTests().stream().map(SelectedTest::testClass).toList();
        assertEquals(List.of("com.demo.CallerSvcTest"), delSelected,
                "Deleted com.demo.OldSvc must select com.demo.CallerSvcTest and NOT unrelated com.other.OtherCallerTest");

        AnalysisResponse renRes = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-rename", false, 60));
        assertEquals("SUCCESS", renRes.status());
        assertTrue(renRes.changedFiles().stream().anyMatch(cf -> cf.changeType() == ChangeType.RENAMED && cf.oldFilePath() != null));
        List<String> renSelected = renRes.selectedTests().stream().map(SelectedTest::testClass).toList();
        assertEquals(List.of("com.demo.CallerSvcTest"), renSelected,
                "Renamed com.demo.OldSvc -> NewSvc must select com.demo.CallerSvcTest and NOT unrelated com.other.OtherCallerTest");
    }

    private void initRepoWithTwoTests(Path root) throws Exception {
        writeFile(root, "pom.xml", readPom());
        writeFile(root, "src/main/java/com/demo/Svc.java", "package com.demo; public class Svc { public int v() { return 1; } }");
        writeFile(root, "src/test/java/com/demo/AlphaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class AlphaTest { Svc s; @Test void t() {} }");
        writeFile(root, "src/test/java/com/demo/BetaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class BetaTest { @Test void t() {} }");
        try (Git git = Git.init().setDirectory(root.toFile()).setInitialBranch("main").call()) {
            configureGitUser(git);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").call();
        }
    }

    private AnalysisResponse commitOnBranchAndAnalyze(Path root, String branch, String relPath, String content) throws Exception {
        try (Git git = Git.open(root.toFile())) {
            git.checkout().setName("main").call();
            git.checkout().setCreateBranch(true).setName(branch).call();
            writeFile(root, relPath, content);
            git.add().addFilepattern(".").call();
            git.commit().setMessage(branch).call();
        }
        return orchestrator.runAnalysis(new AnalysisRequest(root.toString(), "main", branch, false, 60));
    }

    private void configureGitUser(Git git) throws IOException {
        git.getRepository().getConfig().setString("user", null, "name", "Test User");
        git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
        git.getRepository().getConfig().save();
    }

    private String readPom() {
        return """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.demo</groupId>
                    <artifactId>s5-sample</artifactId>
                    <version>1.0.0</version>
                    <properties>
                        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
                        <maven.compiler.release>21</maven.compiler.release>
                    </properties>
                    <dependencies>
                        <dependency>
                            <groupId>org.junit.jupiter</groupId>
                            <artifactId>junit-jupiter</artifactId>
                            <version>5.11.3</version>
                            <scope>test</scope>
                        </dependency>
                    </dependencies>
                </project>
                """;
    }

    private void writeFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
