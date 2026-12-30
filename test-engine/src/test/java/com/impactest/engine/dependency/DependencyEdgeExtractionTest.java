package com.impactest.engine.dependency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.impactest.engine.dependency.DependencyGraphBuilder.EdgeKey;
import com.impactest.engine.dependency.DependencyGraphBuilder.GraphBuildResult;
import com.impactest.engine.dependency.DependencyGraphBuilder.SubgraphEdgesResult;
import com.impactest.engine.model.AnalysisRequest;
import com.impactest.engine.model.AnalysisResponse;
import com.impactest.engine.model.DependencyEdge;
import com.impactest.engine.model.DependencyEdge.RelationshipType;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.service.ImpactAnalysisOrchestrator;
import org.eclipse.jgit.api.Git;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DependencyEdgeExtractionTest {

    private final DependencyGraphBuilder graphBuilder = new DependencyGraphBuilder();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void buildGraphAndBuildGraphWithMetadataProduceIdenticalTopologyAndBfs() {
        List<JavaClassInfo> classes = List.of(
                new JavaClassInfo(
                        "com.demo.Service", "Service", "src/main/java/com/demo/Service.java", false,
                        Set.of(), Set.of(), Set.of()),
                new JavaClassInfo(
                        "com.demo.ServiceImpl", "ServiceImpl", "src/main/java/com/demo/ServiceImpl.java", false,
                        Set.of("com.demo.Service"), Set.of("Service"), Set.of("Service")),
                new JavaClassInfo(
                        "com.demo.Controller", "Controller", "src/main/java/com/demo/Controller.java", false,
                        Set.of("com.demo.Service"), Set.of("Service"), Set.of()),
                new JavaClassInfo(
                        "com.demo.ControllerTest", "ControllerTest", "src/test/java/com/demo/ControllerTest.java", true,
                        Set.of(), Set.of("Controller"), Set.of())
        );

        Graph<String, DefaultEdge> plain = graphBuilder.buildGraph(classes);
        GraphBuildResult rich = graphBuilder.buildGraphWithMetadata(classes);

        assertEquals(plain.vertexSet(), rich.graph().vertexSet());
        Set<String> plainEdges = plain.edgeSet().stream()
                .map(e -> plain.getEdgeSource(e) + "->" + plain.getEdgeTarget(e))
                .collect(LinkedHashSet::new, Set::add, Set::addAll);
        Set<String> richEdges = rich.graph().edgeSet().stream()
                .map(e -> rich.graph().getEdgeSource(e) + "->" + rich.graph().getEdgeTarget(e))
                .collect(LinkedHashSet::new, Set::add, Set::addAll);
        assertEquals(plainEdges, richEdges);

        Map<String, Integer> plainImpact = graphBuilder.findImpactedClasses(plain, Set.of("com.demo.Service"));
        Map<String, Integer> richImpact = graphBuilder.findImpactedClasses(rich.graph(), Set.of("com.demo.Service"));
        assertEquals(plainImpact, richImpact);
    }

    @Test
    void extractsAllBuilderRelationshipTypesAndAppliesDeterministicPrecedence() {
        JavaClassInfo base = new JavaClassInfo(
                "com.demo.Base", "Base", "src/main/java/com/demo/Base.java", false,
                Set.of(), Set.of(), Set.of());
        // Imports, references, AND extends Base -> SUPERTYPE must win over IMPORT and REFERENCE.
        JavaClassInfo child = new JavaClassInfo(
                "com.demo.Child", "Child", "src/main/java/com/demo/Child.java", false,
                Set.of("com.demo.Base"), Set.of("Base"), Set.of("Base"));
        // Only imports Helper -> IMPORT.
        JavaClassInfo helper = new JavaClassInfo(
                "com.demo.Helper", "Helper", "src/main/java/com/demo/Helper.java", false,
                Set.of(), Set.of(), Set.of());
        JavaClassInfo importer = new JavaClassInfo(
                "com.demo.Importer", "Importer", "src/main/java/com/demo/Importer.java", false,
                Set.of("com.demo.Helper"), Set.of("Helper"), Set.of());
        // Same-package reference only -> REFERENCE.
        JavaClassInfo refOnly = new JavaClassInfo(
                "com.demo.RefOnly", "RefOnly", "src/main/java/com/demo/RefOnly.java", true,
                Set.of(), Set.of("Helper"), Set.of());
        // Manual *Impl without superTypes -> IMPL_CONVENTION reverse edge.
        JavaClassInfo repo = new JavaClassInfo(
                "com.demo.Repo", "Repo", "src/main/java/com/demo/Repo.java", false,
                Set.of(), Set.of(), Set.of());
        JavaClassInfo repoImpl = new JavaClassInfo(
                "com.demo.RepoImpl", "RepoImpl", "src/main/java/com/demo/RepoImpl.java", false,
                Set.of(), Set.of("Repo"), Set.of());

        GraphBuildResult result = graphBuilder.buildGraphWithMetadata(
                List.of(base, child, helper, importer, refOnly, repo, repoImpl));
        Map<EdgeKey, RelationshipType> types = result.edgeTypes();

        assertEquals(RelationshipType.SUPERTYPE, types.get(new EdgeKey("com.demo.Child", "com.demo.Base")));
        assertEquals(RelationshipType.SUBTYPE_PROPAGATION, types.get(new EdgeKey("com.demo.Base", "com.demo.Child")));
        assertEquals(RelationshipType.IMPORT, types.get(new EdgeKey("com.demo.Importer", "com.demo.Helper")));
        assertEquals(RelationshipType.REFERENCE, types.get(new EdgeKey("com.demo.RefOnly", "com.demo.Helper")));
        assertEquals(RelationshipType.REFERENCE, types.get(new EdgeKey("com.demo.RepoImpl", "com.demo.Repo")));
        assertEquals(RelationshipType.IMPL_CONVENTION, types.get(new EdgeKey("com.demo.Repo", "com.demo.RepoImpl")));

        // Verify higher precedence cannot be downgraded by later lower-precedence rule.
        graphBuilder.addTypedEdge(result.graph(), types, "com.demo.Child", "com.demo.Base", RelationshipType.REMOVED_OR_RENAMED);
        graphBuilder.addTypedEdge(result.graph(), types, "com.demo.Child", "com.demo.Base", RelationshipType.REFERENCE);
        assertEquals(RelationshipType.SUPERTYPE, types.get(new EdgeKey("com.demo.Child", "com.demo.Base")));
    }

    @Test
    void preservesModuleScopedIdentityKeysWithoutCrossModuleEdges() {
        JavaClassInfo aApp = new JavaClassInfo(
                "com.demo.App", "App", "mod-a/src/main/java/com/demo/App.java", false,
                Set.of(), Set.of(), Set.of());
        JavaClassInfo aTest = new JavaClassInfo(
                "com.demo.AppTest", "AppTest", "mod-a/src/test/java/com/demo/AppTest.java", true,
                Set.of(), Set.of("App"), Set.of());
        JavaClassInfo bApp = new JavaClassInfo(
                "com.demo.App", "App", "mod-b/src/main/java/com/demo/App.java", false,
                Set.of(), Set.of(), Set.of());
        JavaClassInfo bTest = new JavaClassInfo(
                "com.demo.AppTest", "AppTest", "mod-b/src/test/java/com/demo/AppTest.java", true,
                Set.of(), Set.of("App"), Set.of());

        GraphBuildResult result = graphBuilder.buildGraphWithMetadata(List.of(aApp, aTest, bApp, bTest));
        SubgraphEdgesResult edges = graphBuilder.extractSubgraphEdges(
                result.graph(),
                result.edgeTypes(),
                Set.of("mod-a:com.demo.App", "mod-a:com.demo.AppTest", "mod-b:com.demo.App", "mod-b:com.demo.AppTest"),
                500);

        assertFalse(edges.truncated());
        assertEquals(2, edges.edges().size());
        assertEquals(new DependencyEdge("mod-a:com.demo.AppTest", "mod-a:com.demo.App", RelationshipType.REFERENCE), edges.edges().get(0));
        assertEquals(new DependencyEdge("mod-b:com.demo.AppTest", "mod-b:com.demo.App", RelationshipType.REFERENCE), edges.edges().get(1));
    }

    @Test
    void filtersToImpactedSubgraphSortsDeterministicallyAndCaps() {
        GraphBuildResult result = graphBuilder.buildGraphWithMetadata(List.of());
        Set<String> included = new LinkedHashSet<>();
        included.add("com.demo.Target");
        for (int i = 5; i >= 1; i--) {
            String src = "com.demo.Src" + i;
            result.graph().addVertex(src);
            result.graph().addVertex("com.demo.Target");
            graphBuilder.addTypedEdge(result.graph(), result.edgeTypes(), src, "com.demo.Target", RelationshipType.REFERENCE);
            included.add(src);
        }
        // Unimpacted edge outside included set must be excluded.
        result.graph().addVertex("com.demo.UnrelatedA");
        result.graph().addVertex("com.demo.UnrelatedB");
        graphBuilder.addTypedEdge(result.graph(), result.edgeTypes(), "com.demo.UnrelatedA", "com.demo.UnrelatedB", RelationshipType.IMPORT);

        SubgraphEdgesResult full = graphBuilder.extractSubgraphEdges(result.graph(), result.edgeTypes(), included, 500);
        assertFalse(full.truncated());
        assertEquals(5, full.totalMatchingEdges());
        assertEquals(
                List.of("com.demo.Src1", "com.demo.Src2", "com.demo.Src3", "com.demo.Src4", "com.demo.Src5"),
                full.edges().stream().map(DependencyEdge::source).toList());

        SubgraphEdgesResult capped = graphBuilder.extractSubgraphEdges(result.graph(), result.edgeTypes(), included, 3);
        assertTrue(capped.truncated());
        assertEquals(5, capped.totalMatchingEdges());
        assertEquals(3, capped.edges().size());
        assertEquals(
                List.of("com.demo.Src1", "com.demo.Src2", "com.demo.Src3"),
                capped.edges().stream().map(DependencyEdge::source).toList());
        assertEquals(500, ImpactAnalysisOrchestrator.MAX_DEPENDENCY_EDGES);
    }

    @Test
    void orchestratorExposesRemovedOrRenamedEdgeAndSerializesJson() throws Exception {
        Path repo = tempDir.resolve("sample-repo");
        Path mainPkg = Files.createDirectories(repo.resolve("src/main/java/com/demo"));
        Path testPkg = Files.createDirectories(repo.resolve("src/test/java/com/demo"));
        Files.writeString(mainPkg.resolve("Legacy.java"),
                "package com.demo; public class Legacy { public String v() { return \"ok\"; } }",
                StandardCharsets.UTF_8);
        Files.writeString(testPkg.resolve("LegacyTest.java"),
                "package com.demo; import org.junit.jupiter.api.Test; public class LegacyTest { @Test void t() { new Legacy(); } }",
                StandardCharsets.UTF_8);

        String baseSha;
        String targetSha;
        try (Git git = Git.init().setDirectory(repo.toFile()).call()) {
            git.add().addFilepattern(".").call();
            baseSha = git.commit().setMessage("base").setAuthor("t", "t@e.com").call().getName();

            Files.delete(mainPkg.resolve("Legacy.java"));
            git.rm().addFilepattern("src/main/java/com/demo/Legacy.java").call();
            targetSha = git.commit().setMessage("delete legacy").setAuthor("t", "t@e.com").call().getName();
        }

        ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();
        AnalysisResponse response = orchestrator.runAnalysis(
                new AnalysisRequest(repo.toString(), baseSha, targetSha, false, 60));

        assertEquals("SUCCESS", response.status());
        assertNotNull(response.dependencyEdges());
        assertTrue(response.dependencyEdges().contains(
                new DependencyEdge("com.demo.LegacyTest", "com.demo.Legacy", RelationshipType.REMOVED_OR_RENAMED)),
                "Expected REMOVED_OR_RENAMED edge, got: " + response.dependencyEdges());

        String json = objectMapper.writeValueAsString(response);
        AnalysisResponse roundTrip = objectMapper.readValue(json, AnalysisResponse.class);
        assertEquals(response.dependencyEdges(), roundTrip.dependencyEdges());
    }

    @Test
    void orchestratorCapsEdgesAt500AndEmitsWarning() throws Exception {
        Path repo = tempDir.resolve("cap-repo");
        Path mainPkg = Files.createDirectories(repo.resolve("src/main/java/com/demo"));
        Files.writeString(mainPkg.resolve("Core.java"),
                "package com.demo; public class Core {}",
                StandardCharsets.UTF_8);
        for (int i = 0; i < 510; i++) {
            Files.writeString(mainPkg.resolve("Client" + i + ".java"),
                    "package com.demo; public class Client" + i + " { Core c; }",
                    StandardCharsets.UTF_8);
        }

        String baseSha;
        String targetSha;
        try (Git git = Git.init().setDirectory(repo.toFile()).call()) {
            git.add().addFilepattern(".").call();
            baseSha = git.commit().setMessage("base").setAuthor("t", "t@e.com").call().getName();

            Files.writeString(mainPkg.resolve("Core.java"),
                    "package com.demo; public class Core { int x = 1; }",
                    StandardCharsets.UTF_8);
            git.add().addFilepattern("src/main/java/com/demo/Core.java").call();
            targetSha = git.commit().setMessage("modify core").setAuthor("t", "t@e.com").call().getName();
        }

        ImpactAnalysisOrchestrator orchestrator = new ImpactAnalysisOrchestrator();
        AnalysisResponse response = orchestrator.runAnalysis(
                new AnalysisRequest(repo.toString(), baseSha, targetSha, false, 120));

        assertEquals("SUCCESS", response.status());
        assertEquals(500, response.dependencyEdges().size());
        assertTrue(response.warnings().stream().anyMatch(w ->
                w.contains("Dependency graph edges capped at 500 of 510")),
                "Expected truncation warning, got: " + response.warnings());
    }
}
