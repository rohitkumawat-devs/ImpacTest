package com.impactest.engine.model;

/**
 * Verified directed relationship between two module-scoped class identities.
 *
 * <p>Direction semantics: {@code source} depends on {@code target} (matching the
 * internal dependency graph). Impact propagation flows in the reverse direction
 * ({@code target} changed -> {@code source} impacted).
 */
public record DependencyEdge(
        String source,
        String target,
        RelationshipType relationshipType
) {
    public enum RelationshipType {
        // Actual source-code dependencies
        IMPORT(5),
        REFERENCE(4),
        SUPERTYPE(6),

        // Synthetic impact-propagation relationships
        SUBTYPE_PROPAGATION(3),
        IMPL_CONVENTION(2),

        // Historical/change relationship for removed or renamed classes
        REMOVED_OR_RENAMED(1);

        private final int precedence;

        RelationshipType(int precedence) {
            this.precedence = precedence;
        }

        /**
         * Resolves precedence when multiple rules produce the same directed
         * {@code (source, target)} pair in the graph.
         */
        public int precedence() {
            return precedence;
        }
    }
}
