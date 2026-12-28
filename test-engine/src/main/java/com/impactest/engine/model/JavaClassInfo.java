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
}
