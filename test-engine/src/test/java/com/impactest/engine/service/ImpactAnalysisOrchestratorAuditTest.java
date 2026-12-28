package com.impactest.engine.service;

import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.model.ChangedFile;
import com.impactest.engine.model.TestExecutionResult;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ImpactAnalysisOrchestratorAuditTest {

    private final ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();

    @Test
    void testSuccessfulExecutionWithStaticDependencyAndTargetCheckout(@TempDir Path tempDir) throws Exception {
        // 1. Setup repo on main branch with a static utility class
        writePom(tempDir);
        writeFile(tempDir, "src/main/java/com/demo/MathUtils.java", """
                package com.demo;
                public class MathUtils {
                    public static int add(int a, int b) { return a + b; }
                }
                """);
        writeFile(tempDir, "src/main/java/com/demo/CalculatorService.java", """
                package com.demo;
                import static com.demo.MathUtils.add;
                public class CalculatorService {
                    public int sum(int a, int b) { return add(a, b); }
                }
                """);
        writeFile(tempDir, "src/test/java/com/demo/CalculatorServiceTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class CalculatorServiceTest {
                    @Test void testSum() { assertEquals(10, new CalculatorService().sum(4, 6)); }
                }
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial commit").call();

            // 2. Create feature branch modifying MathUtils
            git.checkout().setCreateBranch(true).setName("feature/static-fix").call();
            writeFile(tempDir, "src/main/java/com/demo/MathUtils.java", """
                    package com.demo;
                    public class MathUtils {
                        public static int add(int a, int b) { return a + b + 0; }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Update MathUtils").call();

            // 3. Switch BACK to main so working directory != targetRef
            git.checkout().setName("main").call();
        }

        // 4. Run engine targeting feature/static-fix while main is checked out
        AnalysisRequest req = new AnalysisRequest(
                tempDir.toString(), "main", "feature/static-fix", true, 120
        );
        AnalysisResponse res = orchestrator.runAnalysis(req);

        assertEquals("SUCCESS", res.status());
        assertTrue(res.impactedClasses().containsKey("com.demo.CalculatorService"),
                "Static import/call dependency should mark CalculatorService as impacted");
        assertEquals(1, res.selectedTests().size());
        assertEquals("com.demo.CalculatorServiceTest", res.selectedTests().get(0).testClass());
        assertEquals(TestExecutionResult.Status.PASSED, res.executionResults().get(0).status());
        assertEquals(1, res.summary().passedTests());
        assertEquals(0, res.summary().failedTests());
    }

    @Test
    void testFailedExecutionDeletesStaleSurefireReports(@TempDir Path tempDir) throws Exception {
        writePom(tempDir);
        writeFile(tempDir, "src/main/java/com/demo/PriceService.java", """
                package com.demo;
                public class PriceService {
                    public int price() { return 100; }
                }
                """);
        writeFile(tempDir, "src/test/java/com/demo/PriceServiceTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class PriceServiceTest {
                    @Test void testPrice() { assertEquals(100, new PriceService().price()); }
                }
                """);

        // Plant a fake stale PASSED Surefire report
        writeFile(tempDir, "target/surefire-reports/TEST-com.demo.PriceServiceTest.xml", """
                <testsuite name="com.demo.PriceServiceTest" tests="1" failures="0" errors="0" skipped="0" time="0.01"/>
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern("pom.xml").addFilepattern("src").call();
            git.commit().setMessage("Initial").call();

            git.checkout().setCreateBranch(true).setName("feature/break-price").call();
            writeFile(tempDir, "src/main/java/com/demo/PriceService.java", """
                    package com.demo;
                    public class PriceService {
                        public int price() { return 999; } // breaks test
                    }
                    """);
            git.add().addFilepattern("src").call();
            git.commit().setMessage("Break price").call();
        }

        AnalysisRequest req = new AnalysisRequest(
                tempDir.toString(), "main", "feature/break-price", true, 120
        );
        AnalysisResponse res = orchestrator.runAnalysis(req);

        assertEquals("SUCCESS", res.status());
        assertEquals(1, res.executionResults().size());
        assertEquals(TestExecutionResult.Status.FAILED, res.executionResults().get(0).status());
        assertNotNull(res.executionResults().get(0).errorMessage());
        assertEquals(0, res.summary().passedTests());
        assertEquals(1, res.summary().failedTests());
    }

    @Test
    void testDeletedAndRenamedClassesAndParseErrors(@TempDir Path tempDir) throws Exception {
        writePom(tempDir);
        writeFile(tempDir, "src/main/java/com/demo/OldHelper.java", """
                package com.demo;
                public class OldHelper {
                    public String help() { return "ok"; }
                }
                """);
        writeFile(tempDir, "src/main/java/com/demo/LegacyService.java", """
                package com.demo;
                public class LegacyService {
                    public String run() { return "legacy"; }
                }
                """);
        writeFile(tempDir, "src/test/java/com/demo/ConsumerTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                class ConsumerTest {
                    @Test void testRefs() {
                        OldHelper h = new OldHelper();
                        LegacyService l = new LegacyService();
                    }
                }
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial").call();

            git.checkout().setCreateBranch(true).setName("feature/rename-delete").call();
            // Rename OldHelper -> NewHelper
            Files.delete(tempDir.resolve("src/main/java/com/demo/OldHelper.java"));
            writeFile(tempDir, "src/main/java/com/demo/NewHelper.java", """
                    package com.demo;
                    public class NewHelper {
                        public String help() { return "ok"; }
                    }
                    """);
            // Delete LegacyService
            Files.delete(tempDir.resolve("src/main/java/com/demo/LegacyService.java"));
            // Add a broken Java file to verify parse error reporting
            writeFile(tempDir, "src/main/java/com/demo/BrokenSyntax.java", "package com.demo; public class BrokenSyntax {");

            git.add().addFilepattern(".").call();
            git.rm().addFilepattern("src/main/java/com/demo/OldHelper.java").call();
            git.rm().addFilepattern("src/main/java/com/demo/LegacyService.java").call();
            git.commit().setMessage("Rename, delete, and add syntax error").call();
        }

        AnalysisRequest req = new AnalysisRequest(
                tempDir.toString(), "main", "feature/rename-delete", false, 120
        );
        AnalysisResponse res = orchestrator.runAnalysis(req);

        assertEquals("SUCCESS", res.status());
        // Verify parse error was captured in warnings instead of silently skipped
        assertFalse(res.warnings().isEmpty(), "Syntax error should be reported in warnings");

        // Verify deleted/renamed classes are tracked and ConsumerTest is selected
        List<String> selectedNames = res.selectedTests().stream()
                .map(t -> t.testClass())
                .toList();
        assertTrue(selectedNames.contains("com.demo.ConsumerTest"),
                "ConsumerTest referencing deleted/renamed classes should be selected");

        boolean hasDeletedOrRenamed = res.changedFiles().stream()
                .anyMatch(cf -> cf.changeType() == ChangedFile.ChangeType.DELETED
                        || (cf.changeType() == ChangedFile.ChangeType.RENAMED && cf.oldFilePath() != null));
        assertTrue(hasDeletedOrRenamed, "Deleted or renamed files should be detected");
    }


    private void writePom(Path root) throws Exception {
        writeFile(root, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.demo</groupId>
                    <artifactId>audit-sample</artifactId>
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
                    <build>
                        <plugins>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-compiler-plugin</artifactId>
                                <version>3.13.0</version>
                            </plugin>
                            <plugin>
                                <groupId>org.apache.maven.plugins</groupId>
                                <artifactId>maven-surefire-plugin</artifactId>
                                <version>3.5.2</version>
                            </plugin>
                        </plugins>
                    </build>
                </project>
                """);
    }

    private void writeFile(Path root, String relativePath, String content) throws Exception {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
