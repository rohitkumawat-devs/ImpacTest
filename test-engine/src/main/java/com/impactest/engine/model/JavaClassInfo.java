package com.impactest.engine.model;

import java.util.Set;

public record JavaClassInfo(
        String fullName,
        String simpleName,
        String filePath,
        boolean testClass,
        Set<String> imports,
        Set<String> referencedTypes,
        Set<String> superTypes
) {
    private static final String[] JAVA_SOURCE_ROOTS = {
            "/src/main/java/",
            "/src/test/java/"
    };
    private static final String[] LEADING_JAVA_SOURCE_ROOTS = {
            "src/main/java/",
            "src/test/java/"
    };
    private static final String[] GENERIC_SOURCE_ROOTS = {
            "/src/main/",
            "/src/test/",
            "/src/"
    };
    private static final String[] LEADING_GENERIC_SOURCE_ROOTS = {
            "src/main/",
            "src/test/",
            "src/"
    };

    public JavaClassInfo {
        imports = (imports == null) ? Set.of() : imports;
        referencedTypes = (referencedTypes == null) ? Set.of() : referencedTypes;
        superTypes = (superTypes == null) ? Set.of() : superTypes;
    }

    public JavaClassInfo(
            String fullName,
            String simpleName,
            String filePath,
            boolean testClass,
            Set<String> imports,
            Set<String> referencedTypes
    ) {
        this(fullName, simpleName, filePath, testClass, imports, referencedTypes, Set.of());
    }

    public String moduleRoot() {
        return deriveModuleRoot(filePath);
    }

    public String identityKey() {
        return qualifiedIdentity(moduleRoot(), fullName);
    }

    /**
     * Derives the module/subproject root relative to the repository root from a source path.
     * Returns an empty string for root-level single-module repositories.
     */
    public static String deriveModuleRoot(String filePath) {
        if (filePath == null || filePath.isBlank()) {
            return "";
        }
        String normalized = filePath.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }

        for (String prefix : LEADING_JAVA_SOURCE_ROOTS) {
            if (normalized.startsWith(prefix)) {
                return "";
            }
        }
        for (String marker : JAVA_SOURCE_ROOTS) {
            int idx = normalized.indexOf(marker);
            if (idx > 0) {
                return normalized.substring(0, idx);
            }
        }
        for (String prefix : LEADING_GENERIC_SOURCE_ROOTS) {
            if (normalized.startsWith(prefix)) {
                return "";
            }
        }
        for (String marker : GENERIC_SOURCE_ROOTS) {
            int idx = normalized.indexOf(marker);
            if (idx > 0) {
                return normalized.substring(0, idx);
            }
        }

        int lastSlash = normalized.lastIndexOf('/');
        return (lastSlash > 0) ? normalized.substring(0, lastSlash) : "";
    }

    /**
     * Builds the module-scoped identity key for a class. Root-module classes keep their
     * plain FQN for backward compatibility with single-module repositories.
     */
    public static String qualifiedIdentity(String moduleRoot, String fullName) {
        if (moduleRoot == null || moduleRoot.isEmpty()) {
            return fullName;
        }
        return moduleRoot + ":" + fullName;
    }

    public static String extractModuleRoot(String identityKey) {
        if (identityKey == null) {
            return "";
        }
        int sep = identityKey.indexOf(':');
        return (sep > 0) ? identityKey.substring(0, sep) : "";
    }

    public static String stripModulePrefix(String identityKey) {
        if (identityKey == null) {
            return "";
        }
        int sep = identityKey.indexOf(':');
        return (sep >= 0) ? identityKey.substring(sep + 1) : identityKey;
    }
}
