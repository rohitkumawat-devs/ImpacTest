package com.impactest.engine.service;

import com.impactest.engine.analysis.JavaSourceAnalyzer;
import com.impactest.engine.analysis.JavaSourceAnalyzer.RepositoryAnalysisResult;
import com.impactest.engine.dependency.DependencyGraphBuilder;
import com.impactest.engine.execution.MavenTestExecutor;
import com.impactest.engine.git.GitChangeDetector;
import com.impactest.engine.model.*;
import com.impactest.engine.model.AnalysisResponse.Summary;
import com.impactest.engine.model.ChangedFile.ChangeType;
import com.impactest.engine.model.TestExecutionResult.Status;
import com.impactest.engine.selection.TestImpactSelector;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

public class ImpactAnalysisOrchestrator {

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

            // 3. Parse all Java files in the isolated workspace and capture any parse errors
            RepositoryAnalysisResult analysisResult = sourceAnalyzer.analyzeRepositoryWithReport(isolatedWorkspace);
            List<JavaClassInfo> allClasses = analysisResult.classes();
            List<String> warnings = new ArrayList<>(analysisResult.parseErrors());

            // 4. Map changed Java file paths (and old paths for deleted/renamed files) to full class names
            Set<String> changedFilePaths = changedJavaFiles.stream()
                    .map(ChangedFile::filePath)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            Set<String> changedClassNames = allClasses.stream()
                    .filter(cls -> changedFilePaths.contains(cls.filePath()))
                    .map(JavaClassInfo::fullName)
                    .collect(Collectors.toCollection(LinkedHashSet::new));

            Set<String> removedOrRenamedOldClasses = new LinkedHashSet<>();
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
                        changedClassNames.add(oldClassName);
                        removedOrRenamedOldClasses.add(oldClassName);
                    } else {
                        unmappedRemovedOrRenamed = true;
                        warnings.add("Could not map deleted/renamed Java file to a class name: " + pathToDerive);
                    }
                }
            }

            // 5. Build dependency graph & link any classes still referencing deleted/renamed classes
            Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(allClasses);
            linkRemovedOrRenamedClasses(graph, allClasses, removedOrRenamedOldClasses);

            // 6. Find impacted classes (Reverse BFS)
            Map<String, Integer> impactedClasses = new LinkedHashMap<>(
                    graphBuilder.findImpactedClasses(graph, changedClassNames)
            );

            // 7. Safe conservative fallback when diffs exist and impact cannot be determined reliably:
            //    build/resource/config changes, parse errors, unmapped changed Java files, or missing graph vertices.
            //    Never trigger fallback when there are zero changed files (main..main).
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
                if (!unmappedChangedJavaFiles.isEmpty()) {
                    warnings.add("Changed Java file(s) could not be mapped to parsed classes: " + unmappedChangedJavaFiles
                            + ". Falling back to selecting all tests for safety.");
                    fallbackReasons.add("changed Java file could not be mapped to a parsed class");
                }
                if (unmappedRemovedOrRenamed) {
                    fallbackReasons.add("deleted or renamed Java file could not be mapped to a class name");
                }
                List<String> missingFromGraph = changedClassNames.stream()
                        .filter(name -> !graph.containsVertex(name))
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

            // 8. Select and prioritize impacted tests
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

            // 10. Build summary metrics
            int totalTestClasses = (int) allClasses.stream().filter(JavaClassInfo::testClass).count();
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

            return new AnalysisResponse(
                    "SUCCESS",
                    null,
                    warnings,
                    allChangedFiles,
                    impactedClasses,
                    selectedTests,
                    executionResults,
                    summary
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
                    new Summary(0, 0, 0, 0, 0, 0)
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
            if (cls.testClass() && impactedClasses.putIfAbsent(cls.fullName(), 0) == null) {
                fallbackOnlyTests.add(cls.fullName());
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
            List<JavaClassInfo> allClasses,
            Set<String> oldClassNames
    ) {
        Map<String, List<JavaClassInfo>> bySimpleName = new HashMap<>();
        for (JavaClassInfo cls : allClasses) {
            bySimpleName.computeIfAbsent(cls.simpleName(), k -> new ArrayList<>()).add(cls);
        }

        for (String oldFullName : oldClassNames) {
            graph.addVertex(oldFullName);
            int lastDot = oldFullName.lastIndexOf('.');
            String oldPkg = (lastDot > 0) ? oldFullName.substring(0, lastDot) : "";
            String oldSimpleName = (lastDot >= 0) ? oldFullName.substring(lastDot + 1) : oldFullName;
            boolean duplicateExistsInRepo = bySimpleName.containsKey(oldSimpleName);

            for (JavaClassInfo cls : allClasses) {
                if (cls.fullName().equals(oldFullName)) {
                    continue;
                }
                if (referencesRemovedClass(cls, oldFullName, oldPkg, oldSimpleName, duplicateExistsInRepo)) {
                    graph.addVertex(cls.fullName());
                    graph.addEdge(cls.fullName(), oldFullName);
                }
            }
        }
    }

    private boolean referencesRemovedClass(
            JavaClassInfo cls,
            String oldFullName,
            String oldPkg,
            String oldSimpleName,
            boolean duplicateExistsInRepo
    ) {
        // 1. Explicit FQN import or qualified reference
        if (cls.imports().contains(oldFullName) || cls.referencedTypes().contains(oldFullName)) {
            return true;
        }
        // 2. Simple-name match scoped to package/wildcard imports (prevents cross-package collisions)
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

        return sameOrNestedPackage || wildcardImportsOldPkg || !duplicateExistsInRepo;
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
