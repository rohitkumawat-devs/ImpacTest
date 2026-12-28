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
        // Map package-qualified class names (package + simpleName) of impacted non-test classes
        // to their minimum distance to prevent cross-package collisions and distance overwrites.
        Map<String, Integer> impactedByPackageAndSimple = new HashMap<>();
        for (JavaClassInfo cls : allClasses) {
            if (!cls.testClass() && impactedClasses.containsKey(cls.fullName())) {
                String pkg = packageOf(cls.fullName());
                String key = pkg.isEmpty() ? cls.simpleName() : pkg + "." + cls.simpleName();
                int dist = impactedClasses.get(cls.fullName());
                impactedByPackageAndSimple.merge(key, dist, Math::min);
            }
        }

        List<SelectedTest> selectedTests = new ArrayList<>();

        for (JavaClassInfo cls : allClasses) {
            if (!cls.testClass()) {
                continue;
            }

            // 1. Check if the test class was added solely by a conservative fallback
            if (fallbackOnlyTests != null && fallbackOnlyTests.contains(cls.fullName())) {
                int distance = impactedClasses.getOrDefault(cls.fullName(), 0);
                String reason = (fallbackReason != null && !fallbackReason.isBlank())
                        ? fallbackReason
                        : "Selected by conservative fallback due to incomplete analysis or configuration change";
                selectedTests.add(new SelectedTest(cls.fullName(), Priority.HIGH, distance, reason));
                continue;
            }

            // 2. Check if the test class itself is in the impacted dependency graph
            if (impactedClasses.containsKey(cls.fullName())) {
                int distance = impactedClasses.get(cls.fullName());
                Priority priority = determinePriority(distance);
                String reason = buildReason(distance);
                selectedTests.add(new SelectedTest(cls.fullName(), priority, distance, reason));
                continue;
            }

            // 3. Fallback: match by naming convention ONLY within the same package (e.g., com.demo.PaymentService -> com.demo.PaymentServiceTest)
            String testPkg = packageOf(cls.fullName());
            for (Map.Entry<String, Integer> entry : impactedByPackageAndSimple.entrySet()) {
                String sourceKey = entry.getKey();
                if (!packageOf(sourceKey).equals(testPkg)) {
                    continue;
                }
                String sourceSimpleName = simpleNameOf(sourceKey);
                if (matchesNamingConvention(cls.simpleName(), sourceSimpleName)) {
                    int distance = entry.getValue() + 1;
                    Priority priority = determinePriority(distance);
                    String reason = "Matched by naming convention to impacted class: " + sourceKey;
                    selectedTests.add(new SelectedTest(cls.fullName(), priority, distance, reason));
                    break;
                }
            }
        }

        // Sort by shortest dependency distance first, then alphabetically
        selectedTests.sort(Comparator
                .comparingInt(SelectedTest::dependencyDistance)
                .thenComparing(SelectedTest::testClass));

        return selectedTests;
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
