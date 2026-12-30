package com.impactest.engine.dependency;

import com.impactest.engine.model.DependencyEdge;
import com.impactest.engine.model.DependencyEdge.RelationshipType;
import com.impactest.engine.model.JavaClassInfo;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedGraph;
import org.jgrapht.graph.DefaultEdge;

import java.util.*;

public class DependencyGraphBuilder {

    public record EdgeKey(String source, String target) {
    }

    public record GraphBuildResult(
            Graph<String, DefaultEdge> graph,
            Map<EdgeKey, RelationshipType> edgeTypes
    ) {
    }

    public record SubgraphEdgesResult(
            List<DependencyEdge> edges,
            boolean truncated,
            int totalMatchingEdges
    ) {
    }

    public Graph<String, DefaultEdge> buildGraph(List<JavaClassInfo> classes) {
        return buildGraphWithMetadata(classes).graph();
    }

    public GraphBuildResult buildGraphWithMetadata(List<JavaClassInfo> classes) {
        Graph<String, DefaultEdge> graph = new DefaultDirectedGraph<>(DefaultEdge.class);
        Map<EdgeKey, RelationshipType> edgeTypes = new LinkedHashMap<>();

        Map<String, Map<String, String>> moduleFullNameToKey = new HashMap<>();
        Map<String, Map<String, List<String>>> moduleSimpleNameToKeys = new HashMap<>();

        for (JavaClassInfo cls : classes) {
            String module = cls.moduleRoot();
            String key = cls.identityKey();
            graph.addVertex(key);

            moduleFullNameToKey
                    .computeIfAbsent(module, k -> new HashMap<>())
                    .put(cls.fullName(), key);

            moduleSimpleNameToKeys
                    .computeIfAbsent(module, k -> new HashMap<>())
                    .computeIfAbsent(cls.simpleName(), k -> new ArrayList<>())
                    .add(key);
        }

        for (JavaClassInfo cls : classes) {
            String module = cls.moduleRoot();
            String sourceKey = cls.identityKey();
            Map<String, String> localFullNames = moduleFullNameToKey.getOrDefault(module, Map.of());
            Map<String, List<String>> localSimpleNames = moduleSimpleNameToKeys.getOrDefault(module, Map.of());

            // 1. Direct explicit imports resolved strictly within this module boundary
            for (String imp : cls.imports()) {
                if (!imp.endsWith(".*")) {
                    String targetKey = localFullNames.get(imp);
                    if (targetKey != null && !targetKey.equals(sourceKey)) {
                        addTypedEdge(graph, edgeTypes, sourceKey, targetKey, RelationshipType.IMPORT);
                    }
                }
            }

            // 2. Referenced types resolved strictly within this module boundary
            for (String ref : cls.referencedTypes()) {
                Set<String> resolvedTargets = resolveReference(
                        ref,
                        cls.fullName(),
                        cls.imports(),
                        localFullNames,
                        localSimpleNames
                );
                for (String targetKey : resolvedTargets) {
                    if (!targetKey.equals(sourceKey)) {
                        addTypedEdge(graph, edgeTypes, sourceKey, targetKey, RelationshipType.REFERENCE);
                    }
                }
            }

            // 3. AST-based Interface / Superclass <-> Implementation propagation within this module
            for (String superRef : cls.superTypes()) {
                Set<String> resolvedSupers = resolveReference(
                        superRef,
                        cls.fullName(),
                        cls.imports(),
                        localFullNames,
                        localSimpleNames
                );
                for (String superKey : resolvedSupers) {
                    if (!superKey.equals(sourceKey)) {
                        addTypedEdge(graph, edgeTypes, sourceKey, superKey, RelationshipType.SUPERTYPE);
                        addTypedEdge(graph, edgeTypes, superKey, sourceKey, RelationshipType.SUBTYPE_PROPAGATION);
                    }
                }
            }
        }

        // 4. Naming-convention fallback for manually constructed JavaClassInfo objects (*Impl)
        List<DefaultEdge> existingEdges = new ArrayList<>(graph.edgeSet());
        for (DefaultEdge edge : existingEdges) {
            String sourceKey = graph.getEdgeSource(edge);
            String targetKey = graph.getEdgeTarget(edge);
            if (!JavaClassInfo.extractModuleRoot(sourceKey).equals(JavaClassInfo.extractModuleRoot(targetKey))) {
                continue;
            }
            String sourceSimple = simpleNameOf(JavaClassInfo.stripModulePrefix(sourceKey));
            String targetSimple = simpleNameOf(JavaClassInfo.stripModulePrefix(targetKey));

            if (sourceSimple.endsWith("Impl") && sourceSimple.equals(targetSimple + "Impl")) {
                addTypedEdge(graph, edgeTypes, targetKey, sourceKey, RelationshipType.IMPL_CONVENTION);
            }
        }

        return new GraphBuildResult(graph, edgeTypes);
    }

    /**
     * Adds a directed edge to {@code graph} and records its relationship metadata
     * using deterministic precedence when the edge already exists.
     */
    public void addTypedEdge(
            Graph<String, DefaultEdge> graph,
            Map<EdgeKey, RelationshipType> edgeTypes,
            String sourceKey,
            String targetKey,
            RelationshipType relationshipType
    ) {
        if (sourceKey == null || targetKey == null || sourceKey.equals(targetKey) || relationshipType == null) {
            return;
        }
        graph.addEdge(sourceKey, targetKey);
        EdgeKey key = new EdgeKey(sourceKey, targetKey);
        edgeTypes.merge(key, relationshipType, (existing, candidate) ->
                candidate.precedence() > existing.precedence() ? candidate : existing);
    }

    /**
     * Extracts verified edges whose endpoints both belong to {@code includedNodes},
     * sorted deterministically by {@code (source, target)} and capped at {@code maxEdges}.
     */
    public SubgraphEdgesResult extractSubgraphEdges(
            Graph<String, DefaultEdge> graph,
            Map<EdgeKey, RelationshipType> edgeTypes,
            Set<String> includedNodes,
            int maxEdges
    ) {
        if (graph == null || includedNodes == null || includedNodes.isEmpty() || maxEdges <= 0) {
            return new SubgraphEdgesResult(List.of(), false, 0);
        }

        List<DependencyEdge> matching = new ArrayList<>();
        for (DefaultEdge edge : graph.edgeSet()) {
            String source = graph.getEdgeSource(edge);
            String target = graph.getEdgeTarget(edge);
            if (!includedNodes.contains(source) || !includedNodes.contains(target)) {
                continue;
            }
            RelationshipType type = edgeTypes.get(new EdgeKey(source, target));
            if (type == null) {
                continue;
            }
            matching.add(new DependencyEdge(source, target, type));
        }

        matching.sort(Comparator.comparing(DependencyEdge::source)
                .thenComparing(DependencyEdge::target));

        int totalMatching = matching.size();
        if (totalMatching > maxEdges) {
            return new SubgraphEdgesResult(
                    List.copyOf(matching.subList(0, maxEdges)),
                    true,
                    totalMatching);
        }
        return new SubgraphEdgesResult(List.copyOf(matching), false, totalMatching);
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
            Map<String, String> localFullNames,
            Map<String, List<String>> localSimpleNames
    ) {
        Set<String> matches = new LinkedHashSet<>();

        // Exact FQN match within the same module
        String exactKey = localFullNames.get(ref);
        if (exactKey != null) {
            matches.add(exactKey);
            return matches;
        }

        // Own nested type match (shadows imports and outer scopes)
        String ownNestedKey = localFullNames.get(sourceFullName + "." + ref);
        if (ownNestedKey != null) {
            matches.add(ownNestedKey);
            return matches;
        }

        // Explicit import match within the same module
        String topSegment = ref.contains(".") ? ref.substring(0, ref.indexOf('.')) : ref;
        String suffix = ref.contains(".") ? ref.substring(ref.indexOf('.')) : "";
        for (String imp : imports) {
            if (!imp.endsWith(".*")) {
                if (imp.endsWith("." + ref)) {
                    String importedKey = localFullNames.get(imp);
                    if (importedKey != null) {
                        matches.add(importedKey);
                        return matches;
                    }
                }
                if (imp.endsWith("." + topSegment)) {
                    String candidateKey = localFullNames.get(imp + suffix);
                    if (candidateKey != null) {
                        matches.add(candidateKey);
                        return matches;
                    }
                }
            }
        }

        // Enclosing-type and true same-package match within the same module
        String enclosingKey = resolveInEnclosingOrPackageScopes(ref, sourceFullName, localFullNames);
        if (enclosingKey != null) {
            matches.add(enclosingKey);
            return matches;
        }

        // Wildcard import match within the same module
        for (String imp : imports) {
            if (imp.endsWith(".*")) {
                String wildcardPkg = imp.substring(0, imp.length() - 2);
                String candidateKey = localFullNames.get(wildcardPkg + "." + ref);
                if (candidateKey != null) {
                    matches.add(candidateKey);
                }
            }
        }
        if (!matches.isEmpty()) {
            return matches;
        }

        // Fallback: unique simple name match within the same module
        List<String> bySimpleName = localSimpleNames.get(ref);
        if (bySimpleName != null && bySimpleName.stream().distinct().count() == 1) {
            matches.add(bySimpleName.get(0));
        }

        return matches;
    }

    private String resolveInEnclosingOrPackageScopes(
            String ref,
            String sourceFullName,
            Map<String, String> localFullNames
    ) {
        String outermostKnownType = sourceFullName;
        String cursor = packageOf(sourceFullName);
        while (!cursor.isEmpty()) {
            if (localFullNames.containsKey(cursor)) {
                outermostKnownType = cursor;
            }
            cursor = packageOf(cursor);
        }
        String truePackage = packageOf(outermostKnownType);

        String scope = packageOf(sourceFullName);
        while (true) {
            String candidate = scope.isEmpty() ? ref : scope + "." + ref;
            String key = localFullNames.get(candidate);
            if (key != null) {
                return key;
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
