package com.impactest.engine.dependency;

import com.impactest.engine.model.JavaClassInfo;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;

import java.util.*;

public class DependencyGraphBuilder {

    public Graph<String, DefaultEdge> buildGraph(List<JavaClassInfo> classes) {
        Graph<String, DefaultEdge> graph = new DefaultDirectedGraph<>(DefaultEdge.class);

        Set<String> allFullNames = new HashSet<>();
        Map<String, List<String>> simpleNameToFullNames = new HashMap<>();

        for (JavaClassInfo cls : classes) {
            graph.addVertex(cls.fullName());
            allFullNames.add(cls.fullName());
            simpleNameToFullNames
                    .computeIfAbsent(cls.simpleName(), k -> new ArrayList<>())
                    .add(cls.fullName());
        }

        for (JavaClassInfo cls : classes) {
            String source = cls.fullName();

            // 1. Direct explicit imports
            for (String imp : cls.imports()) {
                if (!imp.endsWith(".*") && allFullNames.contains(imp) && !imp.equals(source)) {
                    graph.addEdge(source, imp);
                }
            }

            // 2. Referenced types (exact FQN, explicit import, same package, wildcard import, nested class)
            for (String ref : cls.referencedTypes()) {
                Set<String> resolvedTargets = resolveReference(
                        ref,
                        source,
                        cls.imports(),
                        allFullNames,
                        simpleNameToFullNames
                );
                for (String target : resolvedTargets) {
                    if (!target.equals(source)) {
                        graph.addEdge(source, target);
                    }
                }
            }

            // 3. AST-based Interface / Superclass <-> Implementation propagation
            // If StripePaymentService implements PaymentService (or extends BaseService),
            // add PaymentService -> StripePaymentService so editing any implementation
            // propagates to callers injecting the interface/superclass.
            for (String superRef : cls.superTypes()) {
                Set<String> resolvedSupers = resolveReference(
                        superRef,
                        source,
                        cls.imports(),
                        allFullNames,
                        simpleNameToFullNames
                );
                for (String superTarget : resolvedSupers) {
                    if (!superTarget.equals(source)) {
                        graph.addEdge(source, superTarget);
                        graph.addEdge(superTarget, source);
                    }
                }
            }
        }

        // 4. Naming-convention fallback for manually constructed JavaClassInfo objects (*Impl)
        List<DefaultEdge> existingEdges = new ArrayList<>(graph.edgeSet());
        for (DefaultEdge edge : existingEdges) {
            String source = graph.getEdgeSource(edge);
            String target = graph.getEdgeTarget(edge);
            String sourceSimple = simpleNameOf(source);
            String targetSimple = simpleNameOf(target);

            if (sourceSimple.endsWith("Impl") && sourceSimple.equals(targetSimple + "Impl")) {
                graph.addEdge(target, source);
            }
        }

        return graph;
    }

    public Map<String, Integer> findImpactedClasses(
            Graph<String, DefaultEdge> graph,
            Set<String> changedClasses
    ) {
        Map<String, Integer> impacted = new LinkedHashMap<>();
        Queue<String> queue = new ArrayDeque<>();

        for (String changed : changedClasses) {
            if (graph.containsVertex(changed)) {
                impacted.put(changed, 0);
                queue.add(changed);
            }
        }

        while (!queue.isEmpty()) {
            String current = queue.poll();
            int currentDist = impacted.get(current);

            // Reverse BFS: if X -> current (X depends on current), then X is impacted
            for (DefaultEdge incoming : graph.incomingEdgesOf(current)) {
                String dependent = graph.getEdgeSource(incoming);
                if (!impacted.containsKey(dependent)) {
                    impacted.put(dependent, currentDist + 1);
                    queue.add(dependent);
                }
            }
        }

        return impacted;
    }

    private Set<String> resolveReference(
            String ref,
            String sourceFullName,
            Set<String> imports,
            Set<String> allFullNames,
            Map<String, List<String>> simpleNameToFullNames
    ) {
        Set<String> matches = new LinkedHashSet<>();

        // Exact FQN match (including nested classes like com.demo.Outer.Inner)
        if (allFullNames.contains(ref)) {
            matches.add(ref);
            return matches;
        }

        // Own nested type match (shadows imports and outer scopes)
        String ownNestedCandidate = sourceFullName + "." + ref;
        if (allFullNames.contains(ownNestedCandidate)) {
            matches.add(ownNestedCandidate);
            return matches;
        }

        // Explicit import match (e.g., import com.other.Foo; ref="Foo"|"Foo.Bar",
        // or import com.other.Outer.Inner; ref="Outer.Inner"|"Inner")
        String topSegment = ref.contains(".") ? ref.substring(0, ref.indexOf('.')) : ref;
        String suffix = ref.contains(".") ? ref.substring(ref.indexOf('.')) : "";
        for (String imp : imports) {
            if (!imp.endsWith(".*")) {
                if (imp.endsWith("." + ref) && allFullNames.contains(imp)) {
                    matches.add(imp);
                    return matches;
                }
                if (imp.endsWith("." + topSegment)) {
                    String candidate = imp + suffix;
                    if (allFullNames.contains(candidate)) {
                        matches.add(candidate);
                        return matches;
                    }
                }
            }
        }

        // Enclosing-type and true same-package match (handles nested classes like com.app.Outer.Inner
        // referencing top-level com.app.Helper without stopping at com.app.Outer)
        String enclosingMatch = resolveInEnclosingOrPackageScopes(ref, sourceFullName, allFullNames);
        if (enclosingMatch != null) {
            matches.add(enclosingMatch);
            return matches;
        }

        // Wildcard import match (e.g., import com.demo.*; or import static com.demo.Outer.*;)
        for (String imp : imports) {
            if (imp.endsWith(".*")) {
                String wildcardPkg = imp.substring(0, imp.length() - 2);
                String candidate = wildcardPkg + "." + ref;
                if (allFullNames.contains(candidate)) {
                    matches.add(candidate);
                }
            }
        }
        if (!matches.isEmpty()) {
            return matches;
        }

        // Fallback: unique simple name match in repo
        List<String> bySimpleName = simpleNameToFullNames.get(ref);
        if (bySimpleName != null && bySimpleName.size() == 1) {
            matches.add(bySimpleName.get(0));
        }

        return matches;
    }

    private String resolveInEnclosingOrPackageScopes(
            String ref,
            String sourceFullName,
            Set<String> allFullNames
    ) {
        String outermostKnownType = sourceFullName;
        String cursor = packageOf(sourceFullName);
        while (!cursor.isEmpty()) {
            if (allFullNames.contains(cursor)) {
                outermostKnownType = cursor;
            }
            cursor = packageOf(cursor);
        }
        String truePackage = packageOf(outermostKnownType);

        String scope = packageOf(sourceFullName);
        while (true) {
            String candidate = scope.isEmpty() ? ref : scope + "." + ref;
            if (allFullNames.contains(candidate)) {
                return candidate;
            }
            if (scope.equals(truePackage) || scope.isEmpty()) {
                break;
            }
            scope = packageOf(scope);
        }
        return null;
    }

    private String packageOf(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return (lastDot > 0) ? fullName.substring(0, lastDot) : "";
    }

    private String simpleNameOf(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return (lastDot >= 0) ? fullName.substring(lastDot + 1) : fullName;
    }
}
