package com.impactest.engine.service;

import com.impactest.engine.analysis.JavaSourceAnalyzer;
import com.impactest.engine.analysis.JavaSourceAnalyzer.RepositoryAnalysisResult;
import com.impactest.engine.dependency.DependencyGraphBuilder;
import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.model.SelectedTest.Priority;
import com.impactest.engine.selection.TestImpactSelector;
import org.eclipse.jgit.api.Git;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;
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

class Java25AndModuleBoundaryRegressionTest {

    private final JavaSourceAnalyzer analyzer = new JavaSourceAnalyzer();
    private final DependencyGraphBuilder graphBuilder = new DependencyGraphBuilder();
    private final TestImpactSelector selector = new TestImpactSelector();
    private final ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();

    @Test
    void compactSourceFileWithoutTestsParsesCleanlyUnderJava25(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "starter-ant/Ant.java", """
                void main(String... args) throws Exception {
                    IO.println("Launching Ant");
                }
                """);
        writeFile(tempDir, "launcher/lib/DownloadModules.java", """
                final Path lib = Path.of("lib");
                void main() {
                    helper();
                }
                void helper() {
                    IO.println(lib.toString());
                }
                """);

        RepositoryAnalysisResult result = analyzer.analyzeRepositoryWithReport(tempDir);
        assertTrue(result.parseErrors().isEmpty(), "Valid Java 25 compact source files must not fail parsing: " + result.parseErrors());
        assertTrue(result.analysisLimitations().isEmpty(), "Compact helper scripts without tests or module imports should not warn: " + result.analysisLimitations());
    }

    @Test
    void compactSourceFileWithTestAndModuleImportTriggersLimitationAndFallback(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "pom.xml", simplePom());
        writeFile(tempDir, "src/main/java/com/demo/App.java", "package com.demo; public class App {}");
        writeFile(tempDir, "src/test/java/com/demo/AppTest.java", """
                package com.demo;
                import org.junit.jupiter.api.Test;
                public class AppTest { @Test void ok() {} }
                """);
        writeFile(tempDir, "source-launcher/src/HelloTests.java", """
                import module org.junit.start;
                void main() {
                    JUnit.run();
                }
                @Test
                void stringLength() {
                    Assertions.assertEquals(11, "Hello JUnit".length());
                }
                """);

        RepositoryAnalysisResult parsed = analyzer.analyzeRepositoryWithReport(tempDir);
        assertTrue(parsed.parseErrors().isEmpty(), "Valid Java 25 import module + compact file must parse cleanly.");
        assertFalse(parsed.analysisLimitations().isEmpty(), "Must record limitation for compact test file and module import.");
        assertTrue(parsed.analysisLimitations().stream().anyMatch(w -> w.contains("HelloTests.java")));
        assertTrue(parsed.analysisLimitations().stream().anyMatch(w -> w.contains("Compact source file containing test method")));

        initGitRepo(tempDir);
        commitChange(tempDir, "feat-app", "src/main/java/com/demo/App.java", "package com.demo; public class App { int x = 1; }");

        AnalysisResponse res = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-app", false, 60));
        assertEquals("SUCCESS", res.status());
        assertTrue(res.warnings().stream().noneMatch(w -> w.startsWith("Failed to parse")));
        assertTrue(res.warnings().stream().anyMatch(w -> w.contains("Compact source file containing test method")));
        assertEquals(1, res.selectedTests().size());
        assertEquals(Priority.HIGH, res.selectedTests().get(0).priority());
        assertEquals(0, res.selectedTests().get(0).dependencyDistance());
        assertTrue(res.selectedTests().get(0).reason().startsWith("Fallback:"));
    }

    @Test
    void compactSourceFileWithFqnTestAnnotationWithoutModuleImportTriggersLimitation(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "scripts/CheckTests.java", """
                void main() {}
                @org.junit.jupiter.api.Test
                void checksSomething() {}
                """);

        RepositoryAnalysisResult parsed = analyzer.analyzeRepositoryWithReport(tempDir);
        assertTrue(parsed.parseErrors().isEmpty());
        assertTrue(parsed.analysisLimitations().stream()
                .anyMatch(w -> w.contains("Compact source file containing test method") && w.contains("CheckTests.java")));
    }

    @Test
    void regularClassWithModuleImportRecordsLimitationWithoutParseError(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/demo/ModUser.java", """
                package com.demo;
                import module java.base;
                public class ModUser {
                    public List<String> items() { return List.of("a"); }
                }
                """);

        RepositoryAnalysisResult parsed = analyzer.analyzeRepositoryWithReport(tempDir);
        assertTrue(parsed.parseErrors().isEmpty());
        assertTrue(parsed.analysisLimitations().stream()
                .anyMatch(w -> w.contains("Module import(s)") && w.contains("ModUser.java")));
    }

    @Test
    void genuineSyntaxErrorStillProducesParseErrorAndFallback(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "pom.xml", simplePom());
        writeFile(tempDir, "src/main/java/com/demo/Ok.java", "package com.demo; public class Ok {}");
        writeFile(tempDir, "src/test/java/com/demo/AlphaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class AlphaTest { @Test void t() {} }");
        writeFile(tempDir, "src/test/java/com/demo/BetaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class BetaTest { @Test void t() {} }");
        initGitRepo(tempDir);

        commitChange(tempDir, "feat-broken", "src/main/java/com/demo/Broken.java", "package com.demo; public class Broken {");

        AnalysisResponse res = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-broken", false, 60));
        assertEquals("SUCCESS", res.status());
        assertTrue(res.warnings().stream().anyMatch(w -> w.contains("Failed to parse src/main/java/com/demo/Broken.java")));
        assertEquals(2, res.selectedTests().size());
        assertTrue(res.selectedTests().stream().allMatch(t ->
                t.priority() == Priority.HIGH
                        && t.dependencyDistance() == 0
                        && t.reason().contains("one or more Java files failed to parse")));
    }

    @Test
    void bazelYamlPropertiesAndGradleChangesTriggerConservativeFallback(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "pom.xml", simplePom());
        writeFile(tempDir, "src/main/java/com/demo/Ok.java", "package com.demo; public class Ok {}");
        writeFile(tempDir, "src/test/java/com/demo/AlphaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class AlphaTest { @Test void t() {} }");
        writeFile(tempDir, "src/test/java/com/demo/BetaTest.java",
                "package com.demo; import org.junit.jupiter.api.Test; class BetaTest { @Test void t() {} }");
        initGitRepo(tempDir);

        for (String[] tc : new String[][]{
                {"feat-bazel-module", "sub/MODULE.bazel", "bazel_dep(name = \"rules_java\", version = \"10\")"},
                {"feat-bazel-ver", "sub/.bazelversion", "9.4.0"},
                {"feat-workflow-yml", ".github/workflows/ci.yml", "name: CI"},
                {"feat-sbt-props", "sbt-sub/project/build.properties", "sbt.version=2.1.4"},
                {"feat-gradle-kts", "gradle-sub/build.gradle.kts", "plugins { java }"}
        }) {
            commitChange(tempDir, tc[0], tc[1], tc[2]);
            AnalysisResponse res = orchestrator.runAnalysis(
                    new AnalysisRequest(tempDir.toString(), "main", tc[0], false, 60));
            assertEquals("SUCCESS", res.status(), tc[0]);
            assertEquals(2, res.selectedTests().size(), tc[0]);
            assertEquals(2, res.summary().totalTestClassesInRepo(), tc[0]);
            assertEquals(2, res.summary().selectedTestCount(), tc[0]);
            assertEquals(0, res.summary().skippedTestCount(), tc[0]);
            assertTrue(res.selectedTests().stream().allMatch(t ->
                    t.priority() == Priority.HIGH
                            && t.dependencyDistance() == 0
                            && t.reason().startsWith("Fallback: build or resource/configuration file changed")),
                    tc[0]);
        }

        commitChange(tempDir, "feat-readme", "README.md", "# Just docs");
        AnalysisResponse docs = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-readme", false, 60));
        assertTrue(docs.selectedTests().isEmpty());
        assertTrue(docs.warnings().isEmpty());
    }

    @Test
    void identicalFqnsInDifferentSubprojectsStayDistinctAndPreserveModuleBoundaries(@TempDir Path tempDir) throws Exception {
        // Two separate subprojects with identical FQNs: com.example.project.Calculator and CalculatorTests
        writeFile(tempDir, "module-a/src/main/java/com/example/project/Calculator.java",
                "package com.example.project; public class Calculator { public int add(int a, int b) { return a + b; } }");
        writeFile(tempDir, "module-a/src/test/java/com/example/project/CalculatorTests.java", """
                package com.example.project;
                import org.junit.jupiter.api.Test;
                class CalculatorTests { Calculator c = new Calculator(); @Test void adds() {} }
                """);
        // Same FQN in module-a is a test class; in module-b it is a plain non-test helper (must not overwrite TypeMeta!)
        writeFile(tempDir, "module-a/src/test/java/com/example/project/MixedClass.java", """
                package com.example.project;
                import org.junit.jupiter.api.Test;
                class MixedClass { @Test void runs() {} }
                """);

        writeFile(tempDir, "module-b/src/main/java/com/example/project/Calculator.java",
                "package com.example.project; public class Calculator { public int add(int a, int b) { return a + b; } }");
        writeFile(tempDir, "module-b/src/test/java/com/example/project/CalculatorTests.java", """
                package com.example.project;
                import org.junit.jupiter.api.Test;
                class CalculatorTests { Calculator c = new Calculator(); @Test void adds() {} }
                """);
        writeFile(tempDir, "module-b/src/test/java/com/example/project/MixedClass.java",
                "package com.example.project; public class MixedClass { public void helperOnly() {} }");

        // Verify custom @Test in module-a does NOT pollute module-b
        writeFile(tempDir, "module-a/src/test/java/com/example/project/Test.java",
                "package com.example.project; public @interface Test {}");
        writeFile(tempDir, "module-a/src/test/java/com/example/project/FakeWithLocalAnn.java",
                "package com.example.project; class FakeWithLocalAnn { @Test void fake() {} }");

        initGitRepo(tempDir);

        // 1. Targeted change in module-a Calculator selects ONLY module-a tests, NOT module-b
        commitChange(tempDir, "feat-mod-a", "module-a/src/main/java/com/example/project/Calculator.java",
                "package com.example.project; public class Calculator { public int add(int a, int b) { return a + b + 0; } }");
        AnalysisResponse targeted = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-mod-a", false, 60));

        assertEquals("SUCCESS", targeted.status());
        assertTrue(targeted.warnings().isEmpty(), "Unexpected warnings: " + targeted.warnings());
        assertEquals(List.of("module-a:com.example.project.CalculatorTests"),
                targeted.selectedTests().stream().map(SelectedTest::testClass).toList());
        assertEquals(3, targeted.summary().totalTestClassesInRepo());
        assertEquals(1, targeted.summary().selectedTestCount());
        assertEquals(2, targeted.summary().skippedTestCount());

        // 2. Verify MixedClass stayed a test ONLY in module-a (not overwritten by module-b)
        RepositoryAnalysisResult parsed = analyzer.analyzeRepositoryWithReport(tempDir);
        assertTrue(parsed.classes().stream().anyMatch(c ->
                c.identityKey().equals("module-a:com.example.project.MixedClass") && c.testClass()));
        assertTrue(parsed.classes().stream().anyMatch(c ->
                c.identityKey().equals("module-b:com.example.project.MixedClass") && !c.testClass()));
        assertTrue(parsed.classes().stream().anyMatch(c ->
                c.identityKey().equals("module-a:com.example.project.FakeWithLocalAnn") && !c.testClass()));

        // 3. Conservative fallback keeps BOTH module-a and module-b CalculatorTests distinct
        commitChange(tempDir, "feat-fallback", "MODULE.bazel", "bazel_dep(name = \"rules_java\", version = \"10\")");
        AnalysisResponse fallback = orchestrator.runAnalysis(
                new AnalysisRequest(tempDir.toString(), "main", "feat-fallback", false, 60));

        assertEquals("SUCCESS", fallback.status());
        List<String> selectedIds = fallback.selectedTests().stream().map(SelectedTest::testClass).toList();
        assertEquals(List.of(
                "module-a:com.example.project.CalculatorTests",
                "module-a:com.example.project.MixedClass",
                "module-b:com.example.project.CalculatorTests"
        ), selectedIds);
        assertEquals(3, fallback.summary().totalTestClassesInRepo());
        assertEquals(3, fallback.summary().selectedTestCount());
        assertEquals(0, fallback.summary().skippedTestCount());
        assertEquals(3, fallback.impactedClasses().size());
    }

    @Test
    void selectorDeduplicatesOnlyExactSameModuleAndFqnIdentity() {
        JavaClassInfo modACopy1 = new JavaClassInfo(
                "com.example.DupTest", "DupTest", "module-a/src/test/java/com/example/DupTest.java",
                true, Set.of(), Set.of());
        JavaClassInfo modACopy2 = new JavaClassInfo(
                "com.example.DupTest", "DupTest", "module-a/src/test/java/com/example/DupTest.java",
                true, Set.of(), Set.of());
        JavaClassInfo modB = new JavaClassInfo(
                "com.example.DupTest", "DupTest", "module-b/src/test/java/com/example/DupTest.java",
                true, Set.of(), Set.of());

        List<SelectedTest> selected = selector.selectImpactedTests(
                List.of(modACopy1, modACopy2, modB),
                Map.of(
                        "module-a:com.example.DupTest", 2,
                        "module-b:com.example.DupTest", 0
                )
        );

        assertEquals(2, selected.size(), "Same-module duplicate must merge; different-module FQN must stay distinct.");
        assertEquals("module-b:com.example.DupTest", selected.get(0).testClass());
        assertEquals(Priority.HIGH, selected.get(0).priority());
        assertEquals("module-a:com.example.DupTest", selected.get(1).testClass());
        assertEquals(Priority.MEDIUM, selected.get(1).priority());

        // Graph vertices also keep module boundaries separate
        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(List.of(modACopy1, modACopy2, modB));
        assertEquals(2, graph.vertexSet().size());
        assertTrue(graph.containsVertex("module-a:com.example.DupTest"));
        assertTrue(graph.containsVertex("module-b:com.example.DupTest"));
    }

    private void initGitRepo(Path root) throws Exception {
        try (Git git = Git.init().setDirectory(root.toFile()).setInitialBranch("main").call()) {
            git.getRepository().getConfig().setString("user", null, "name", "Test User");
            git.getRepository().getConfig().setString("user", null, "email", "test@example.com");
            git.getRepository().getConfig().save();
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").call();
        }
    }

    private void commitChange(Path root, String branch, String relPath, String content) throws Exception {
        try (Git git = Git.open(root.toFile())) {
            git.checkout().setName("main").call();
            git.checkout().setCreateBranch(true).setName(branch).call();
            writeFile(root, relPath, content);
            git.add().addFilepattern(".").call();
            git.commit().setMessage(branch).call();
        }
    }

    private String simplePom() {
        return """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>com.demo</groupId>
                    <artifactId>sample</artifactId>
                    <version>1.0.0</version>
                </project>
                """;
    }

    private void writeFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
