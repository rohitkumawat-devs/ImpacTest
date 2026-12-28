package com.impactest.engine.service;

import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.model.TestExecutionResult;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class AuditRegressionTest {

    private final ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();

    @Test
    void testModernJava21SyntaxAndNestedJUnitTests(@TempDir Path tempDir) throws Exception {
        writePom(tempDir);
        writeFile(tempDir, "src/main/java/com/demo/OrderRecord.java", """
                package com.demo;
                public record OrderRecord(String id, int amount) {
                    public String describe(Object obj) {
                        if (obj instanceof String s) {
                            return switch (s) {
                                case "VIP" -> \"\"\"
                                        VIP Order
                                        \"\"\".trim();
                                default -> "Standard";
                            };
                        }
                        return "Unknown";
                    }
                }
                """);
        writeFile(tempDir, "src/test/java/com/demo/OrderRecordTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class OrderRecordTest {
                    @Nested
                    class DescribeTests {
                        @Test void testVip() {
                            assertEquals("VIP Order", new OrderRecord("1", 50).describe("VIP"));
                        }
                    }
                }
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init").call();

            git.checkout().setCreateBranch(true).setName("feature/java21").call();
            writeFile(tempDir, "src/main/java/com/demo/OrderRecord.java", """
                    package com.demo;
                    public record OrderRecord(String id, int amount) {
                        public String describe(Object obj) {
                            if (obj instanceof String s) {
                                return switch (s) {
                                    case "VIP" -> \"\"\"
                                            VIP Order
                                            \"\"\".trim();
                                    default -> "Regular";
                                };
                            }
                            return "Unknown";
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Update Java 21 record").call();
        }

        AnalysisResponse res = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feature/java21", true, 120)
        );

        assertEquals("SUCCESS", res.status());
        assertTrue(res.warnings().isEmpty(), "Java 21 syntax should parse without warnings");
        assertEquals(1, res.selectedTests().size());
        assertEquals(TestExecutionResult.Status.PASSED, res.executionResults().get(0).status());
        assertEquals(1, res.executionResults().get(0).testsRun());
    }

    @Test
    void testConcurrentIsolatedRunsAndOriginalRepoUntouched(@TempDir Path tempDir) throws Exception {
        writePom(tempDir);
        writeFile(tempDir, "src/main/java/com/demo/Alpha.java", "package com.demo; public class Alpha { public int v() { return 1; } }");
        writeFile(tempDir, "src/main/java/com/demo/Beta.java", "package com.demo; public class Beta { public int v() { return 1; } }");
        writeFile(tempDir, "src/test/java/com/demo/AlphaTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class AlphaTest { @Test void t() { assertEquals(2, new Alpha().v()); } }
                """);
        writeFile(tempDir, "src/test/java/com/demo/BetaTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                import static org.junit.jupiter.api.Assertions.assertEquals;
                class BetaTest { @Test void t() { assertEquals(2, new Beta().v()); } }
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init").call();

            // Branch A fixes Alpha
            git.checkout().setCreateBranch(true).setName("branch-alpha").call();
            writeFile(tempDir, "src/main/java/com/demo/Alpha.java", "package com.demo; public class Alpha { public int v() { return 2; } }");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Fix Alpha").call();

            // Branch B fixes Beta
            git.checkout().setName("main").call();
            git.checkout().setCreateBranch(true).setName("branch-beta").call();
            writeFile(tempDir, "src/main/java/com/demo/Beta.java", "package com.demo; public class Beta { public int v() { return 2; } }");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Fix Beta").call();

            // Stay on main and create an untracked file to verify original repo is untouched
            git.checkout().setName("main").call();
            writeFile(tempDir, "UNTRACKED_NOTE.txt", "do-not-touch");
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<AnalysisResponse> f1 = pool.submit(() -> orchestrator.runAnalysis(
                    new AnalysisRequest(tempDir.toString(), "main", "branch-alpha", true, 120)));
            Future<AnalysisResponse> f2 = pool.submit(() -> orchestrator.runAnalysis(
                    new AnalysisRequest(tempDir.toString(), "main", "branch-beta", true, 120)));

            AnalysisResponse r1 = f1.get();
            AnalysisResponse r2 = f2.get();

            assertEquals("SUCCESS", r1.status());
            assertEquals("SUCCESS", r2.status());
            assertEquals("com.demo.AlphaTest", r1.selectedTests().get(0).testClass());
            assertEquals("com.demo.BetaTest", r2.selectedTests().get(0).testClass());
            assertEquals(TestExecutionResult.Status.PASSED, r1.executionResults().get(0).status(),
                    "r1 error: " + r1.executionResults().get(0).errorMessage());
            assertEquals(TestExecutionResult.Status.PASSED, r2.executionResults().get(0).status(),
                    "r2 error: " + r2.executionResults().get(0).errorMessage());
        } finally {
            pool.shutdownNow();
        }

        // Verify original repo is still on main and untracked file is intact
        try (Git git = Git.open(tempDir.toFile())) {
            assertEquals("main", git.getRepository().getBranch());
        }
        assertTrue(Files.exists(tempDir.resolve("UNTRACKED_NOTE.txt")));
    }

    @Test
    void testPomChangeFallsBackToSelectingAllTests(@TempDir Path tempDir) throws Exception {
        writePom(tempDir);
        writeFile(tempDir, "src/test/java/com/demo/AnyTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                class AnyTest { @Test void ok() {} }
                """);

        try (Git git = Git.init().setDirectory(tempDir.toFile()).setInitialBranch("main").call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init").call();

            git.checkout().setCreateBranch(true).setName("feature/pom-update").call();
            String pom = Files.readString(tempDir.resolve("pom.xml"));
            Files.writeString(tempDir.resolve("pom.xml"), pom + "\n<!-- updated -->");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Update pom.xml").call();
        }

        AnalysisResponse res = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feature/pom-update", false, 120)
        );

        assertEquals("SUCCESS", res.status());
        assertEquals(1, res.selectedTests().size(), "pom.xml change should fall back to selecting all tests");
        assertFalse(res.warnings().isEmpty(), "Fallback should be reported in warnings");
    }

    private void writePom(Path root) throws Exception {
        writeFile(root, "pom.xml", """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.demo</groupId>
                    <artifactId>regression-sample</artifactId>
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
<configuration><argLine>-XX:+UseSerialGC -Xms32m -Xmx128m -XX:MaxMetaspaceSize=96m</argLine></configuration>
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
