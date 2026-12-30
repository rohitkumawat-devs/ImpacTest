package com.impactest.engine.selection;

import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.model.SelectedTest.Priority;

import java.util.*;

public class TestImpactSelector {

    public List<SelectedTest> selectImpactedTests(
            List<JavaClassInfo> allClasses,
            Map<String, Integer> impactedClasses
    ) {
        return selectImpactedTests(allClasses, impactedClasses, Set.of(), null);
    }

    public List<SelectedTest> selectImpactedTests(
            List<JavaClassInfo> allClasses,
            Map<String, Integer> impactedClasses,
            Set<String> fallbackOnlyTests,
            String fallbackReason
    ) {
        // Track impacted non-test classes keyed by module + package + simpleName so neither
        // different packages nor different subprojects collide or overwrite distances.
        Map<String, Integer> impactedByModulePackageAndSimple = new HashMap<>();
        for (JavaClassInfo cls : allClasses) {
            if (!cls.testClass()) {
                String key = cls.identityKey();
                if (impactedClasses.containsKey(key)) {
                    String modulePkgSimple = JavaClassInfo.qualifiedIdentity(
                            cls.moduleRoot(),
                            packageAndSimple(cls.fullName(), cls.simpleName())
                    );
                    impactedByModulePackageAndSimple.merge(modulePkgSimple, impactedClasses.get(key), Math::min);
                }
            }
        }

        // Deduplicate ONLY when records share the exact same module-scoped identityKey
        // (moduleRoot + FQN). Identical FQNs in different modules stay distinct entries.
        Map<String, SelectedTest> selectedByIdentity = new LinkedHashMap<>();

        for (JavaClassInfo cls : allClasses) {
            if (!cls.testClass()) {
                continue;
            }

            String identityKey = cls.identityKey();
            SelectedTest candidate = null;

            // 1. Check if this test class identity was added solely by a conservative fallback
            if (fallbackOnlyTests != null && fallbackOnlyTests.contains(identityKey)) {
                int distance = impactedClasses.getOrDefault(identityKey, 0);
                String reason = (fallbackReason != null && !fallbackReason.isBlank())
                        ? fallbackReason
                        : "Selected by conservative fallback due to incomplete analysis or configuration change";
                candidate = new SelectedTest(identityKey, Priority.HIGH, distance, reason);
            }
            // 2. Check if this test class identity is directly in the impacted dependency graph
            else if (impactedClasses.containsKey(identityKey)) {
                int distance = impactedClasses.get(identityKey);
                Priority priority = determinePriority(distance);
                String reason = buildReason(distance);
                candidate = new SelectedTest(identityKey, priority, distance, reason);
            }
            // 3. Naming-convention fallback strictly within the SAME module and package
            else {
                String testModule = cls.moduleRoot();
                String testPkg = packageOf(cls.fullName());
                for (Map.Entry<String, Integer> entry : impactedByModulePackageAndSimple.entrySet()) {
                    String sourceKey = entry.getKey();
                    if (!JavaClassInfo.extractModuleRoot(sourceKey).equals(testModule)) {
                        continue;
                    }
                    String sourcePkgSimple = JavaClassInfo.stripModulePrefix(sourceKey);
                    if (!packageOf(sourcePkgSimple).equals(testPkg)) {
                        continue;
                    }
                    String sourceSimpleName = simpleNameOf(sourcePkgSimple);
                    if (matchesNamingConvention(cls.simpleName(), sourceSimpleName)) {
                        int distance = entry.getValue() + 1;
                        Priority priority = determinePriority(distance);
                        String reason = "Matched by naming convention to impacted class: " + sourceKey;
                        candidate = new SelectedTest(identityKey, priority, distance, reason);
                        break;
                    }
                }
            }

            if (candidate != null) {
                selectedByIdentity.merge(identityKey, candidate, this::mergeSameIdentity);
            }
        }

        List<SelectedTest> selectedTests = new ArrayList<>(selectedByIdentity.values());
        selectedTests.sort(Comparator
                .comparingInt(SelectedTest::dependencyDistance)
                .thenComparing(SelectedTest::testClass));

        return selectedTests;
    }

    private SelectedTest mergeSameIdentity(SelectedTest first, SelectedTest second) {
        int distance = Math.min(first.dependencyDistance(), second.dependencyDistance());
        Priority priority = (first.priority().ordinal() <= second.priority().ordinal())
                ? first.priority()
                : second.priority();
        String reason = mergeReasons(first.reason(), second.reason());
        return new SelectedTest(first.testClass(), priority, distance, reason);
    }

    private String mergeReasons(String first, String second) {
        if (Objects.equals(first, second)) {
            return first;
        }
        if (first == null || first.isBlank()) {
            return second;
        }
        if (second == null || second.isBlank()) {
            return first;
        }
        if (first.contains(second)) {
            return first;
        }
        if (second.contains(first)) {
            return second;
        }
        return first + "; " + second;
    }

    private String packageAndSimple(String fullName, String simpleName) {
        String pkg = packageOf(fullName);
        return pkg.isEmpty() ? simpleName : pkg + "." + simpleName;
    }

    private String packageOf(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return (lastDot > 0) ? fullName.substring(0, lastDot) : "";
    }

    private String simpleNameOf(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return (lastDot >= 0) ? fullName.substring(lastDot + 1) : fullName;
    }

    private Priority determinePriority(int distance) {
        if (distance <= 1) {
            return Priority.HIGH;
        } else if (distance == 2) {
            return Priority.MEDIUM;
        } else {
            return Priority.LOW;
        }
    }

    private String buildReason(int distance) {
        if (distance == 0) {
            return "Test class was directly modified";
        } else if (distance == 1) {
            return "Directly depends on a changed class";
        } else {
            return "Indirectly impacted (dependency distance: " + distance + ")";
        }
    }

    private boolean matchesNamingConvention(String testSimpleName, String sourceSimpleName) {
        return testSimpleName.equals(sourceSimpleName + "Test")
                || testSimpleName.equals(sourceSimpleName + "Tests")
                || testSimpleName.equals("Test" + sourceSimpleName);
    }
}
