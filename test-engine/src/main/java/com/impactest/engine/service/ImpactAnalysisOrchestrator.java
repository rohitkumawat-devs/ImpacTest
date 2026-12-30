package com.impactest.engine.service;

import com.impactest.engine.analysis.JavaSourceAnalyzer;
import com.impactest.engine.analysis.JavaSourceAnalyzer.RepositoryAnalysisResult;
import com.impactest.engine.dependency.DependencyGraphBuilder;
import com.impactest.engine.dependency.DependencyGraphBuilder.EdgeKey;
import com.impactest.engine.dependency.DependencyGraphBuilder.GraphBuildResult;
import com.impactest.engine.dependency.DependencyGraphBuilder.SubgraphEdgesResult;
import com.impactest.engine.execution.MavenTestExecutor;
import com.impactest.engine.git.GitChangeDetector;
import com.impactest.engine.model.*;
import com.impactest.engine.model.AnalysisResponse.Summary;
import com.impactest.engine.model.ChangedFile.ChangeType;
import com.impactest.engine.model.DependencyEdge.RelationshipType;
import com.impactest.engine.model.TestExecutionResult.Status;
import com.impactest.engine.selection.TestImpactSelector;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

public class ImpactAnalysisOrchestrator {

    public static final int MAX_DEPENDENCY_EDGES = 500;

    private final GitChangeDetector gitChangeDetector;
    private final JavaSourceAnalyzer sourceAnalyzer;
    private final DependencyGraphBuilder graphBuilder;
    private final TestImpactSelector testSelector;
    private final MavenTestExecutor testExecutor;

    public ImpactAnalysisOrchestrator() {
        this.gitChangeDetector = new GitChangeDetector();
        this.sourceAnalyzer = new JavaSourceAnalyzer();
        this.graphBuilder = new DependencyGraphBuilder();
        this.testSelector = new TestImpactSelector();
        this.testExecutor = new MavenTestExecutor();
    }

    public AnalysisResponse runAnalysis(AnalysisRequest request) {
        Path isolatedWorkspace = null;
        Thread workspaceShutdownHook = null;
        try {
            // 1. Detect ALL changed files via JGit (Java + build/resource files)
            List<ChangedFile> allChangedFiles = gitChangeDetector.detectChangedFiles(
                    request.repoPath(),
                    request.baseRef(),
                    request.targetRef(),
                    false
            );

            List<ChangedFile> changedJavaFiles = allChangedFiles.stream()
                    .filter(cf -> isJavaFile(cf.filePath()) || isJavaFile(cf.oldFilePath()))
                    .toList();

            boolean buildOrResourceChanged = allChangedFiles.stream()
                    .anyMatch(cf -> isBuildOrResourceFile(cf.filePath())
                            || isBuildOrResourceFile(cf.oldFilePath()));

            // 2. Create an isolated temp clone at targetRef (original repo is never modified)
            isolatedWorkspace = gitChangeDetector.createIsolatedWorkspace(
                    request.repoPath(),
                    request.targetRef()
            );

            final Path workspaceToClean = isolatedWorkspace;
            workspaceShutdownHook = new Thread(() -> gitChangeDetector.cleanupWorkspace(workspaceToClean));
            try {
                Runtime.getRuntime().addShutdownHook(workspaceShutdownHook);
            } catch (IllegalStateException ignored) {
                workspaceShutdownHook = null;
            }

            // 3. Parse all Java files in the isolated workspace and capture parse errors & limitations
            RepositoryAnalysisResult analysisResult = sourceAnalyzer.analyzeRepositoryWithReport(isolatedWorkspace);
            List<JavaClassInfo> allClasses = analysisResult.classes();
            List<String> warnings = new ArrayList<>(analysisResult.parseErrors());
            warnings.addAll(analysisResult.analysisLimitations());

            // 4. Map changed Java file paths (and old paths for deleted/renamed files) to module-scoped identities
            Set<String> changedFilePaths = changedJavaFiles.stream()
                    .map(ChangedFile::filePath)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            Set<String> changedClassIdentities = allClasses.stream()
                    .filter(cls -> changedFilePaths.contains(cls.filePath()))
                    .map(JavaClassInfo::identityKey)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            Set<String> removedOrRenamedOldIdentities = new LinkedHashSet<>();
            List<String> unmappedChangedJavaFiles = new ArrayList<>();
            boolean unmappedRemovedOrRenamed = false;
            Set<String> parsedFilePaths = allClasses.stream()
                    .map(JavaClassInfo::filePath)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            for (ChangedFile cf : changedJavaFiles) {
                if (cf.changeType() != ChangeType.DELETED
                        && cf.filePath() != null
                        && !parsedFilePaths.contains(cf.filePath())) {
                    unmappedChangedJavaFiles.add(cf.filePath());
                }

                String pathToDerive = null;
                if (cf.changeType() == ChangeType.DELETED) {
                    pathToDerive = cf.filePath();
                } else if (cf.changeType() == ChangeType.RENAMED) {
                    pathToDerive = cf.oldFilePath();
                }
                if (pathToDerive != null) {
                    String oldClassName = deriveClassNameFromPath(pathToDerive);
                    if (oldClassName != null) {
                        String oldModule = JavaClassInfo.deriveModuleRoot(pathToDerive);
                        String oldIdentity = JavaClassInfo.qualifiedIdentity(oldModule, oldClassName);
                        changedClassIdentities.add(oldIdentity);
                        removedOrRenamedOldIdentities.add(oldIdentity);
                    } else {
                        unmappedRemovedOrRenamed = true;
                        warnings.add("Could not map deleted/renamed Java file to a class name: " + pathToDerive);
                    }
                }
            }

            // 5. Build dependency graph preserving module boundaries & link deleted/renamed classes
            GraphBuildResult graphResult = graphBuilder.buildGraphWithMetadata(allClasses);
            Graph<String, DefaultEdge> graph = graphResult.graph();
            Map<EdgeKey, RelationshipType> edgeTypes = graphResult.edgeTypes();
            linkRemovedOrRenamedClasses(graph, edgeTypes, allClasses, removedOrRenamedOldIdentities);

            // 6. Find impacted classes (Reverse BFS)
            Map<String, Integer> impactedClasses = new LinkedHashMap<>(
                    graphBuilder.findImpactedClasses(graph, changedClassIdentities)
            );

            // 7. Safe conservative fallback when diffs exist and impact cannot be determined reliably:
            //    build/resource/config changes, parse errors, analysis limitations (e.g. compact test files,
            //    module imports, same-module duplicate FQNs), unmapped files, or missing graph vertices.
            Set<String> fallbackOnlyTests = new LinkedHashSet<>();
            List<String> fallbackReasons = new ArrayList<>();
            if (!allChangedFiles.isEmpty()) {
                if (buildOrResourceChanged) {
                    warnings.add("Build or resource file changed (e.g., pom.xml/resources). Falling back to selecting all tests.");
                    fallbackReasons.add("build or resource/configuration file changed");
                }
                if (!analysisResult.parseErrors().isEmpty()) {
                    warnings.add("One or more Java files failed to parse. Falling back to selecting all tests for safety.");
                    fallbackReasons.add("one or more Java files failed to parse");
                }
                if (!analysisResult.analysisLimitations().isEmpty()) {
                    warnings.add("Analysis encountered unsupported or ambiguous Java constructs. Falling back to selecting all tests for safety.");
                    fallbackReasons.add("analysis encountered unsupported or ambiguous Java constructs");
                }
                if (!unmappedChangedJavaFiles.isEmpty()) {
                    warnings.add("Changed Java file(s) could not be mapped to parsed classes: " + unmappedChangedJavaFiles
                            + ". Falling back to selecting all tests for safety.");
                    fallbackReasons.add("changed Java file could not be mapped to a parsed class");
                }
                if (unmappedRemovedOrRenamed) {
                    fallbackReasons.add("deleted or renamed Java file could not be mapped to a class name");
                }
                List<String> missingFromGraph = changedClassIdentities.stream()
                        .filter(id -> !graph.containsVertex(id))
                        .toList();
                if (!missingFromGraph.isEmpty()) {
                    warnings.add("Changed class(es) missing from dependency graph: " + missingFromGraph
                            + ". Falling back to selecting all tests for safety.");
                    fallbackReasons.add("changed class missing from dependency graph");
                }

                if (!fallbackReasons.isEmpty()) {
                    markAllTestsImpacted(allClasses, impactedClasses, fallbackOnlyTests);
                }
            }

            // 8. Select and prioritize impacted tests (deduplicated strictly by module-scoped identityKey)
            String fallbackReasonText = fallbackReasons.isEmpty()
                    ? null
                    : "Fallback: " + String.join("; ", fallbackReasons);
            List<SelectedTest> selectedTests = testSelector.selectImpactedTests(
                    allClasses, impactedClasses, fallbackOnlyTests, fallbackReasonText
            );

            // 9. Execute selected tests inside the isolated workspace if requested
            List<TestExecutionResult> executionResults = List.of();
            if (request.executeTests() && !selectedTests.isEmpty()) {
                executionResults = testExecutor.executeTests(
                        isolatedWorkspace,
                        selectedTests,
                        request.effectiveTimeoutSeconds()
                );
            }

            // 10. Build summary metrics over distinct module-scoped test-class identities
            int totalTestClasses = (int) allClasses.stream()
                    .filter(JavaClassInfo::testClass)
                    .map(JavaClassInfo::identityKey)
                    .distinct()
                    .count();
            int selectedCount = selectedTests.size();
            int skippedCount = Math.max(0, totalTestClasses - selectedCount);

            int passed = (int) executionResults.stream().filter(r -> r.status() == Status.PASSED).count();
            int failed = (int) executionResults.stream()
                    .filter(r -> r.status() == Status.FAILED || r.status() == Status.ERROR)
                    .count();
            long totalTimeMs = executionResults.stream().mapToLong(TestExecutionResult::executionTimeMs).sum();

            Summary summary = new Summary(
                    totalTestClasses,
                    selectedCount,
                    skippedCount,
                    passed,
                    failed,
                    totalTimeMs
            );

            SubgraphEdgesResult subgraphEdges = graphBuilder.extractSubgraphEdges(
                    graph,
                    edgeTypes,
                    impactedClasses.keySet(),
                    MAX_DEPENDENCY_EDGES
            );
            if (subgraphEdges.truncated()) {
                warnings.add("Dependency graph edges capped at " + MAX_DEPENDENCY_EDGES
                        + " of " + subgraphEdges.totalMatchingEdges()
                        + " verified edges in the impacted subgraph.");
            }

            return new AnalysisResponse(
                    "SUCCESS",
                    null,
                    warnings,
                    allChangedFiles,
                    impactedClasses,
                    selectedTests,
                    executionResults,
                    summary,
                    subgraphEdges.edges()
            );

        } catch (Exception e) {
            return new AnalysisResponse(
                    "ERROR",
                    e.getMessage(),
                    List.of(),
                    List.of(),
                    Map.of(),
                    List.of(),
                    List.of(),
                    new Summary(0, 0, 0, 0, 0, 0),
                    List.of()
            );
        } finally {
            if (workspaceShutdownHook != null) {
                try {
                    Runtime.getRuntime().removeShutdownHook(workspaceShutdownHook);
                } catch (IllegalStateException ignored) {
                }
            }
            gitChangeDetector.cleanupWorkspace(isolatedWorkspace);
        }
    }

    private void markAllTestsImpacted(
            List<JavaClassInfo> allClasses,
            Map<String, Integer> impactedClasses,
            Set<String> fallbackOnlyTests
    ) {
        for (JavaClassInfo cls : allClasses) {
            if (cls.testClass()) {
                String identityKey = cls.identityKey();
                if (impactedClasses.putIfAbsent(identityKey, 0) == null) {
                    fallbackOnlyTests.add(identityKey);
                }
            }
        }
    }

    private boolean isJavaFile(String path) {
        return path != null && path.endsWith(".java");
    }

    private boolean isBuildOrResourceFile(String path) {
        if (path == null) {
            return false;
        }
        String normalized = path.replace('\\', '/').toLowerCase();
        String fileName = normalized.contains("/")
                ? normalized.substring(normalized.lastIndexOf('/') + 1)
                : normalized;
        return fileName.equals("pom.xml")
                || fileName.equals("build.gradle")
                || fileName.equals("build.gradle.kts")
                || fileName.equals("settings.gradle")
                || fileName.equals("settings.gradle.kts")
                || fileName.equals("gradle.properties")
                || fileName.equals("module.bazel")
                || fileName.equals(".bazelversion")
                || fileName.equals("mvnw")
                || fileName.equals("mvnw.cmd")
                || fileName.equals("gradlew")
                || fileName.equals("gradlew.bat")
                || normalized.startsWith(".mvn/")
                || normalized.contains("/.mvn/")
                || normalized.contains("src/main/resources/")
                || normalized.contains("src/test/resources/")
                || normalized.contains("src/main/webapp/")
                || normalized.contains("meta-inf/")
                || normalized.startsWith("config/")
                || normalized.contains("/config/")
                || normalized.endsWith(".properties")
                || normalized.endsWith(".yml")
                || normalized.endsWith(".yaml")
                || normalized.endsWith(".xml")
                || normalized.endsWith(".sql")
                || normalized.endsWith(".conf")
                || normalized.endsWith(".cfg")
                || normalized.endsWith(".ini")
                || normalized.endsWith(".toml")
                || normalized.endsWith(".env");
    }

    private void linkRemovedOrRenamedClasses(
            Graph<String, DefaultEdge> graph,
            Map<EdgeKey, RelationshipType> edgeTypes,
            List<JavaClassInfo> allClasses,
            Set<String> oldIdentities
    ) {
        Map<String, Map<String, List<JavaClassInfo>>> byModuleAndSimpleName = new HashMap<>();
        for (JavaClassInfo cls : allClasses) {
            byModuleAndSimpleName
                    .computeIfAbsent(cls.moduleRoot(), k -> new HashMap<>())
                    .computeIfAbsent(cls.simpleName(), k -> new ArrayList<>())
                    .add(cls);
        }

        for (String oldIdentity : oldIdentities) {
            graph.addVertex(oldIdentity);
            String oldModule = JavaClassInfo.extractModuleRoot(oldIdentity);
            String oldFullName = JavaClassInfo.stripModulePrefix(oldIdentity);
            int lastDot = oldFullName.lastIndexOf('.');
            String oldPkg = (lastDot > 0) ? oldFullName.substring(0, lastDot) : "";
            String oldSimpleName = (lastDot >= 0) ? oldFullName.substring(lastDot + 1) : oldFullName;
            boolean duplicateExistsInModule = byModuleAndSimpleName
                    .getOrDefault(oldModule, Map.of())
                    .containsKey(oldSimpleName);

            for (JavaClassInfo cls : allClasses) {
                if (!cls.moduleRoot().equals(oldModule) || cls.identityKey().equals(oldIdentity)) {
                    continue;
                }
                if (referencesRemovedClass(cls, oldFullName, oldPkg, oldSimpleName, duplicateExistsInModule)) {
                    graph.addVertex(cls.identityKey());
                    graphBuilder.addTypedEdge(
                            graph, edgeTypes, cls.identityKey(), oldIdentity, RelationshipType.REMOVED_OR_RENAMED);
                }
            }
        }
    }

    private boolean referencesRemovedClass(
            JavaClassInfo cls,
            String oldFullName,
            String oldPkg,
            String oldSimpleName,
            boolean duplicateExistsInModule
    ) {
        if (cls.imports().contains(oldFullName) || cls.referencedTypes().contains(oldFullName)) {
            return true;
        }
        if (!cls.referencedTypes().contains(oldSimpleName)) {
            return false;
        }
        boolean hasConflictingExplicitImport = cls.imports().stream()
                .anyMatch(imp -> !imp.endsWith(".*")
                        && !imp.equals(oldFullName)
                        && imp.endsWith("." + oldSimpleName));
        if (hasConflictingExplicitImport) {
            return false;
        }
        String clsPkg = packageOf(cls.fullName());
        boolean sameOrNestedPackage = clsPkg.equals(oldPkg)
                || (!oldPkg.isEmpty() && cls.fullName().startsWith(oldPkg + "."));
        boolean wildcardImportsOldPkg = !oldPkg.isEmpty() && cls.imports().contains(oldPkg + ".*");

        return sameOrNestedPackage || wildcardImportsOldPkg || !duplicateExistsInModule;
    }

    private String packageOf(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return (lastDot > 0) ? fullName.substring(0, lastDot) : "";
    }

    private String deriveClassNameFromPath(String filePath) {
        if (filePath == null || !filePath.endsWith(".java")) {
            return null;
        }
        String normalized = filePath.replace('\\', '/');
        String[] roots = { "src/main/java/", "src/test/java/" };
        for (String root : roots) {
            int idx = normalized.indexOf(root);
            if (idx >= 0) {
                String rel = normalized.substring(idx + root.length());
                return rel.substring(0, rel.length() - 5).replace('/', '.');
            }
        }
        return normalized.substring(0, normalized.length() - 5).replace('/', '.');
    }
}
