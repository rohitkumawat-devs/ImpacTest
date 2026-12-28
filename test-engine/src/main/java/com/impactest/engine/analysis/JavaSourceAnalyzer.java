package com.impactest.engine.analysis;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.EnumDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.impactest.engine.model.JavaClassInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class JavaSourceAnalyzer {

    private static final Set<String> JUNIT5_TEST_ANNOTATION_FQNS = Set.of(
            "org.junit.jupiter.api.Test",
            "org.junit.jupiter.params.ParameterizedTest",
            "org.junit.jupiter.api.RepeatedTest",
            "org.junit.jupiter.api.TestFactory",
            "org.junit.jupiter.api.TestTemplate"
    );

    private static final Set<String> JUNIT4_TEST_ANNOTATION_FQNS = Set.of(
            "org.junit.Test"
    );

    private static final Set<String> JUNIT5_NESTED_ANNOTATION_FQNS = Set.of(
            "org.junit.jupiter.api.Nested"
    );

    private static final Set<String> RETENTION_ANNOTATION_FQNS = Set.of(
            "java.lang.annotation.Retention"
    );

    private record MethodMeta(boolean isPublic, boolean isStatic, boolean isPrivate, List<String> annotationNames) {
    }

    private record TypeMeta(
            String fullName,
            String packageName,
            boolean topLevel,
            boolean concreteClass,
            boolean staticMember,
            boolean annotationDeclaration,
            Set<String> imports,
            Set<String> superTypes,
            List<String> typeAnnotationNames,
            List<MethodMeta> methods,
            List<String> nestedMemberFullNames,
            boolean explicitNonRuntimeRetention
    ) {
    }

    public record RepositoryAnalysisResult(
            List<JavaClassInfo> classes,
            List<String> parseErrors
    ) {
    }

    private final ParserConfiguration parserConfig;

    public JavaSourceAnalyzer() {
        this.parserConfig = new ParserConfiguration()
                .setLanguageLevel(LanguageLevel.JAVA_21);
    }

    public List<JavaClassInfo> analyzeRepository(Path repoRoot) throws IOException {
        return analyzeRepositoryWithReport(repoRoot).classes();
    }

    private record PackageAnnotations(Set<String> imports, Set<String> annotationRefs) {
    }

    public RepositoryAnalysisResult analyzeRepositoryWithReport(Path repoRoot) throws IOException {
        JavaParser javaParser = new JavaParser(parserConfig);
        List<JavaClassInfo> classes = new ArrayList<>();
        List<String> classPackages = new ArrayList<>();
        List<String> parseErrors = new ArrayList<>();
        Map<String, PackageAnnotations> packageAnnotations = new HashMap<>();
        Map<String, TypeMeta> typeMetas = new HashMap<>();

        try (Stream<Path> paths = Files.walk(repoRoot)) {
            List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !isIgnoredPath(repoRoot.relativize(p)))
                    .toList();

            for (Path javaFile : javaFiles) {
                parseFile(javaParser, repoRoot, javaFile, classes, classPackages, parseErrors, packageAnnotations, typeMetas);
            }
        }

        // Resolve testClass semantically (JUnit 4/5 annotations, JUnit 5 composed meta-annotations,
        // @Nested inner classes, and inherited test methods) instead of unreliable filename shortcuts.
        Set<String> knownTypeNames = typeMetas.keySet();
        for (int i = 0; i < classes.size(); i++) {
            JavaClassInfo cls = classes.get(i);
            TypeMeta meta = typeMetas.get(cls.fullName());
            boolean isTestClass = meta != null
                    && meta.topLevel()
                    && meta.concreteClass()
                    && hasOrInheritsJUnitTestMethod(meta, typeMetas, knownTypeNames, new HashSet<>());

            PackageAnnotations pkgMeta = packageAnnotations.get(classPackages.get(i));
            if (pkgMeta != null || isTestClass != cls.testClass()) {
                Set<String> mergedImports = cls.imports();
                Set<String> mergedRefs = cls.referencedTypes();
                if (pkgMeta != null) {
                    mergedImports = new LinkedHashSet<>(cls.imports());
                    mergedImports.addAll(pkgMeta.imports());
                    mergedRefs = new LinkedHashSet<>(cls.referencedTypes());
                    mergedRefs.addAll(pkgMeta.annotationRefs());
                }
                classes.set(i, new JavaClassInfo(
                        cls.fullName(),
                        cls.simpleName(),
                        cls.filePath(),
                        isTestClass,
                        mergedImports,
                        mergedRefs,
                        cls.superTypes()
                ));
            }
        }

        return new RepositoryAnalysisResult(classes, parseErrors);
    }

    private boolean isIgnoredPath(Path relativePath) {
        String normalized = relativePath.toString().replace('\\', '/');
        return normalized.startsWith("target/")
                || normalized.contains("/target/")
                || normalized.startsWith("build/")
                || normalized.contains("/build/")
                || normalized.startsWith(".git/");
    }

    private void parseFile(
            JavaParser javaParser,
            Path repoRoot,
            Path javaFile,
            List<JavaClassInfo> classes,
            List<String> classPackages,
            List<String> parseErrors,
            Map<String, PackageAnnotations> packageAnnotations,
            Map<String, TypeMeta> typeMetas
    ) {
        String relativePath = repoRoot.relativize(javaFile).toString().replace('\\', '/');

        try {
            ParseResult<CompilationUnit> parseResult = javaParser.parse(javaFile);

            if (!parseResult.isSuccessful() || parseResult.getResult().isEmpty()) {
                String problems = parseResult.getProblems().stream()
                        .map(p -> p.getMessage())
                        .collect(Collectors.joining("; "));
                parseErrors.add("Failed to parse " + relativePath + ": " + problems);
                return;
            }

            CompilationUnit cu = parseResult.getResult().get();
            String packageName = cu.getPackageDeclaration()
                    .map(pd -> pd.getNameAsString())
                    .orElse("");

            // 1. Collect normal, wildcard, and static imports (preserving nested static type imports)
            Set<String> imports = new LinkedHashSet<>();
            Set<String> referencedTypes = new LinkedHashSet<>();

            for (ImportDeclaration imp : cu.getImports()) {
                String importName = imp.getNameAsString();
                if (imp.isStatic()) {
                    if (imp.isAsterisk()) {
                        // Preserve wildcard form so nested static types (import static com.a.Outer.*;) resolve
                        imports.add(importName + ".*");
                        imports.add(importName);
                        referencedTypes.add(importName);
                    } else {
                        // Preserve full import so nested static types (import static com.a.Outer.Inner;) resolve
                        imports.add(importName);
                        String ownerClass = stripLastSegment(importName);
                        if (!ownerClass.isEmpty()) {
                            imports.add(ownerClass);
                            referencedTypes.add(ownerClass);
                        }
                    }
                } else if (imp.isAsterisk()) {
                    imports.add(importName + ".*");
                } else {
                    imports.add(importName);
                }
            }

            // Capture package-level annotations from package-info.java
            if (relativePath.equals("package-info.java") || relativePath.endsWith("/package-info.java")) {
                Set<String> pkgAnnRefs = new LinkedHashSet<>();
                cu.getPackageDeclaration().ifPresent(pd ->
                        pd.getAnnotations().forEach(ann -> pkgAnnRefs.add(ann.getNameAsString()))
                );
                if (!pkgAnnRefs.isEmpty()) {
                    packageAnnotations.compute(packageName, (k, existing) -> {
                        if (existing == null) {
                            return new PackageAnnotations(new LinkedHashSet<>(imports), pkgAnnRefs);
                        }
                        existing.imports().addAll(imports);
                        existing.annotationRefs().addAll(pkgAnnRefs);
                        return existing;
                    });
                }
                return;
            }

            // 2. Collect standard type references (preserving qualified names and stripping type args;
            //    do NOT emit bare leaf simple names for qualified references to avoid cross-package leaks)
            cu.findAll(ClassOrInterfaceType.class).forEach(type -> {
                if (type.getScope().isPresent()) {
                    referencedTypes.add(qualifiedTypeName(type));
                } else {
                    referencedTypes.add(type.getNameAsString());
                }
            });

            // 3. Collect annotation references without stripping qualifiers to bare simple names
            cu.findAll(AnnotationExpr.class).forEach(annotation ->
                    referencedTypes.add(annotation.getNameAsString())
            );

            // 4. Collect static method call scopes (e.g., MathUtils.add(), Outer.Inner.go())
            cu.findAll(MethodCallExpr.class).forEach(call ->
                    call.getScope().ifPresent(scope -> extractStaticScope(scope, referencedTypes))
            );

            // 5. Collect static field access scopes (e.g., Constants.MAX_RETRY, Outer.Inner.CONST)
            cu.findAll(FieldAccessExpr.class).forEach(field ->
                    extractStaticScope(field.getScope(), referencedTypes)
            );

            // 6. Collect qualified non-static inner class creations (e.g., new Outer().new Inner())
            cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr.class).forEach(oce ->
                    oce.getScope().ifPresent(scope -> {
                        if (scope instanceof com.github.javaparser.ast.expr.ObjectCreationExpr scopeOce) {
                            referencedTypes.add(
                                    qualifiedTypeName(scopeOce.getType()) + "." + qualifiedTypeName(oce.getType())
                            );
                        }
                    })
            );

            // 7. Extract top-level and nested types
            for (TypeDeclaration<?> topLevelType : cu.getTypes()) {
                extractTypesRecursively(
                        topLevelType,
                        packageName,
                        null,
                        relativePath,
                        imports,
                        referencedTypes,
                        classes,
                        classPackages,
                        typeMetas
                );
            }

        } catch (IOException e) {
            parseErrors.add("I/O error reading " + relativePath + ": " + e.getMessage());
        }
    }

    private void extractTypesRecursively(
            TypeDeclaration<?> type,
            String packageName,
            String enclosingFullName,
            String relativePath,
            Set<String> imports,
            Set<String> fileReferencedTypes,
            List<JavaClassInfo> classes,
            List<String> classPackages,
            Map<String, TypeMeta> typeMetas
    ) {
        if (!(type instanceof ClassOrInterfaceDeclaration
                || type instanceof RecordDeclaration
                || type instanceof EnumDeclaration
                || type instanceof AnnotationDeclaration)) {
            return;
        }

        String simpleName = type.getNameAsString();
        String fullName;
        if (enclosingFullName != null) {
            fullName = enclosingFullName + "." + simpleName;
        } else {
            fullName = packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
        }

        // Only top-level, concrete classes are runnable Surefire test classes.
        // Actual testClass classification is resolved after all files are parsed.
        boolean isTopLevel = (enclosingFullName == null);
        boolean isConcreteClass = (type instanceof ClassOrInterfaceDeclaration cid)
                && !cid.isInterface()
                && !cid.isAbstract();
        boolean isStaticMember = type.isStatic();
        boolean isAnnotationDecl = (type instanceof AnnotationDeclaration);

        Set<String> classRefs = new LinkedHashSet<>(fileReferencedTypes);
        classRefs.remove(simpleName);
        classRefs.remove(fullName);

        // If this is a nested class, link it to its enclosing class
        if (enclosingFullName != null) {
            classRefs.add(enclosingFullName);
        }

        // Extract direct extends / implements super types for this declaration
        Set<String> superTypes = extractSuperTypes(type);

        // Collect semantic metadata for post-parse JUnit test discovery
        List<String> typeAnnotationNames = type.getAnnotations().stream()
                .map(AnnotationExpr::getNameAsString)
                .toList();
        List<MethodMeta> methods = type.getMethods().stream()
                .map(this::extractMethodMeta)
                .toList();
        List<String> nestedMemberFullNames = new ArrayList<>();
        for (var member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType
                    && (nestedType instanceof ClassOrInterfaceDeclaration
                    || nestedType instanceof RecordDeclaration
                    || nestedType instanceof EnumDeclaration
                    || nestedType instanceof AnnotationDeclaration)) {
                nestedMemberFullNames.add(fullName + "." + nestedType.getNameAsString());
            }
        }
        boolean explicitNonRuntimeRetention = isAnnotationDecl
                && hasExplicitNonRuntimeRetention(type, packageName, imports);

        Set<String> importsCopy = new LinkedHashSet<>(imports);
        typeMetas.put(fullName, new TypeMeta(
                fullName,
                packageName,
                isTopLevel,
                isConcreteClass,
                isStaticMember,
                isAnnotationDecl,
                importsCopy,
                new LinkedHashSet<>(superTypes),
                typeAnnotationNames,
                methods,
                nestedMemberFullNames,
                explicitNonRuntimeRetention
        ));

        classes.add(new JavaClassInfo(
                fullName,
                simpleName,
                relativePath,
                false,
                importsCopy,
                classRefs,
                superTypes
        ));
        classPackages.add(packageName);

        // Recurse into nested types
        for (var member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType) {
                extractTypesRecursively(
                        nestedType,
                        packageName,
                        fullName,
                        relativePath,
                        imports,
                        fileReferencedTypes,
                        classes,
                        classPackages,
                        typeMetas
                );
            }
        }
    }

    private MethodMeta extractMethodMeta(MethodDeclaration method) {
        List<String> annNames = method.getAnnotations().stream()
                .map(AnnotationExpr::getNameAsString)
                .toList();
        return new MethodMeta(method.isPublic(), method.isStatic(), method.isPrivate(), annNames);
    }

    private boolean hasExplicitNonRuntimeRetention(
            TypeDeclaration<?> type,
            String packageName,
            Set<String> imports
    ) {
        for (AnnotationExpr ann : type.getAnnotations()) {
            String resolved = resolveTypeForDiscovery(ann.getNameAsString(), "", packageName, imports, Set.of(), RETENTION_ANNOTATION_FQNS);
            if (resolved != null && RETENTION_ANNOTATION_FQNS.contains(resolved)) {
                Expression value = null;
                if (ann instanceof SingleMemberAnnotationExpr sm) {
                    value = sm.getMemberValue();
                } else if (ann instanceof NormalAnnotationExpr nm) {
                    value = nm.getPairs().stream()
                            .filter(p -> p.getNameAsString().equals("value"))
                            .map(p -> p.getValue())
                            .findFirst()
                            .orElse(null);
                }
                if (value != null) {
                    String text = value.toString();
                    if (text.endsWith("SOURCE") || text.endsWith("CLASS")) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean hasOrInheritsJUnitTestMethod(
            TypeMeta meta,
            Map<String, TypeMeta> typeMetas,
            Set<String> knownTypeNames,
            Set<String> visitedTypes
    ) {
        if (!visitedTypes.add(meta.fullName())) {
            return false;
        }

        // 1. Direct methods on this type
        for (MethodMeta method : meta.methods()) {
            if (method.isStatic() || method.isPrivate()) {
                continue;
            }
            for (String annName : method.annotationNames()) {
                if (isJUnitTestAnnotation(annName, meta, typeMetas, knownTypeNames, method.isPublic(), new HashSet<>())) {
                    return true;
                }
            }
        }

        // 2. JUnit 5 @Nested non-static inner classes
        for (String nestedFullName : meta.nestedMemberFullNames()) {
            TypeMeta nestedMeta = typeMetas.get(nestedFullName);
            if (nestedMeta != null && nestedMeta.concreteClass() && !nestedMeta.staticMember()
                    && isAnnotatedWithJUnit5Nested(nestedMeta, knownTypeNames)
                    && hasOrInheritsJUnitTestMethod(nestedMeta, typeMetas, knownTypeNames, visitedTypes)) {
                return true;
            }
        }

        // 3. Inherited test methods from superclasses / superinterfaces
        for (String superRef : meta.superTypes()) {
            String resolvedSuper = resolveTypeForDiscovery(
                    superRef, meta.fullName(), meta.packageName(), meta.imports(), knownTypeNames, Set.of()
            );
            if (resolvedSuper != null) {
                TypeMeta superMeta = typeMetas.get(resolvedSuper);
                if (superMeta != null
                        && hasOrInheritsJUnitTestMethod(superMeta, typeMetas, knownTypeNames, visitedTypes)) {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean isAnnotatedWithJUnit5Nested(TypeMeta meta, Set<String> knownTypeNames) {
        for (String annName : meta.typeAnnotationNames()) {
            String resolved = resolveTypeForDiscovery(
                    annName, meta.fullName(), meta.packageName(), meta.imports(), knownTypeNames, JUNIT5_NESTED_ANNOTATION_FQNS
            );
            if (resolved != null && JUNIT5_NESTED_ANNOTATION_FQNS.contains(resolved)) {
                return true;
            }
        }
        return false;
    }

    private boolean isJUnitTestAnnotation(
            String annName,
            TypeMeta context,
            Map<String, TypeMeta> typeMetas,
            Set<String> knownTypeNames,
            boolean methodIsPublic,
            Set<String> visitedAnnotations
    ) {
        String resolved = resolveTypeForDiscovery(
                annName,
                context.fullName(),
                context.packageName(),
                context.imports(),
                knownTypeNames,
                allKnownJUnitTestFqns()
        );
        if (resolved == null) {
            return false;
        }
        if (JUNIT5_TEST_ANNOTATION_FQNS.contains(resolved)) {
            return true;
        }
        if (JUNIT4_TEST_ANNOTATION_FQNS.contains(resolved)) {
            return methodIsPublic;
        }
        // Only JUnit 5 supports composed meta-annotations for test discovery.
        TypeMeta annMeta = typeMetas.get(resolved);
        if (annMeta != null && annMeta.annotationDeclaration() && !annMeta.explicitNonRuntimeRetention()) {
            return isMetaAnnotatedWithJUnit5Test(annMeta, typeMetas, knownTypeNames, visitedAnnotations);
        }
        return false;
    }

    private boolean isMetaAnnotatedWithJUnit5Test(
            TypeMeta annMeta,
            Map<String, TypeMeta> typeMetas,
            Set<String> knownTypeNames,
            Set<String> visitedAnnotations
    ) {
        if (!visitedAnnotations.add(annMeta.fullName())) {
            return false;
        }
        for (String metaAnnName : annMeta.typeAnnotationNames()) {
            String resolved = resolveTypeForDiscovery(
                    metaAnnName,
                    annMeta.fullName(),
                    annMeta.packageName(),
                    annMeta.imports(),
                    knownTypeNames,
                    JUNIT5_TEST_ANNOTATION_FQNS
            );
            if (resolved == null) {
                continue;
            }
            if (JUNIT5_TEST_ANNOTATION_FQNS.contains(resolved)) {
                return true;
            }
            TypeMeta nextMeta = typeMetas.get(resolved);
            if (nextMeta != null && nextMeta.annotationDeclaration() && !nextMeta.explicitNonRuntimeRetention()
                    && isMetaAnnotatedWithJUnit5Test(nextMeta, typeMetas, knownTypeNames, visitedAnnotations)) {
                return true;
            }
        }
        return false;
    }

    private Set<String> allKnownJUnitTestFqns() {
        Set<String> all = new HashSet<>(JUNIT5_TEST_ANNOTATION_FQNS);
        all.addAll(JUNIT4_TEST_ANNOTATION_FQNS);
        return all;
    }

    private String resolveTypeForDiscovery(
            String ref,
            String sourceFullName,
            String truePackage,
            Set<String> imports,
            Set<String> knownTypeNames,
            Set<String> externalTargetFqns
    ) {
        // 1. Exact FQN match (external JUnit/JDK annotation or in-repo type)
        if (externalTargetFqns.contains(ref) || knownTypeNames.contains(ref)) {
            return ref;
        }

        // 2. Own nested type match
        if (!sourceFullName.isEmpty()) {
            String ownNested = sourceFullName + "." + ref;
            if (knownTypeNames.contains(ownNested)) {
                return ownNested;
            }
        }

        // 3. Explicit single-type import (shadows same-package and wildcard imports per JLS)
        String topSegment = ref.contains(".") ? ref.substring(0, ref.indexOf('.')) : ref;
        String suffix = ref.contains(".") ? ref.substring(ref.indexOf('.')) : "";
        for (String imp : imports) {
            if (!imp.endsWith(".*")) {
                if (imp.endsWith("." + ref)) {
                    // Return even if external/unknown so e.g. `import com.fake.Test;` shadows wildcard JUnit!
                    return imp;
                }
                if (!suffix.isEmpty() && imp.endsWith("." + topSegment)) {
                    String candidate = imp + suffix;
                    if (externalTargetFqns.contains(candidate) || knownTypeNames.contains(candidate)) {
                        return candidate;
                    }
                }
            }
        }

        // 4. Enclosing types and true same-package scope (shadows wildcard imports per JLS)
        if (!sourceFullName.isEmpty()) {
            String scope = stripLastSegment(sourceFullName);
            while (true) {
                String candidate = scope.isEmpty() ? ref : scope + "." + ref;
                if (knownTypeNames.contains(candidate)) {
                    return candidate;
                }
                if (scope.equals(truePackage) || scope.isEmpty()) {
                    break;
                }
                scope = stripLastSegment(scope);
            }
        } else if (!truePackage.isEmpty()) {
            String samePkg = truePackage + "." + ref;
            if (knownTypeNames.contains(samePkg)) {
                return samePkg;
            }
        }

        // 5. Wildcard imports (package.* and static Outer.*)
        for (String imp : imports) {
            if (imp.endsWith(".*")) {
                String wildcardPkg = imp.substring(0, imp.length() - 2);
                String candidate = wildcardPkg + "." + ref;
                if (externalTargetFqns.contains(candidate) || knownTypeNames.contains(candidate)) {
                    return candidate;
                }
            }
        }

        return null;
    }

    private Set<String> extractSuperTypes(TypeDeclaration<?> type) {
        Set<String> superTypes = new LinkedHashSet<>();
        if (type instanceof ClassOrInterfaceDeclaration cid) {
            cid.getExtendedTypes().forEach(t -> addSuperTypeName(t, superTypes));
            cid.getImplementedTypes().forEach(t -> addSuperTypeName(t, superTypes));
        } else if (type instanceof RecordDeclaration rd) {
            rd.getImplementedTypes().forEach(t -> addSuperTypeName(t, superTypes));
        } else if (type instanceof EnumDeclaration ed) {
            ed.getImplementedTypes().forEach(t -> addSuperTypeName(t, superTypes));
        }
        return superTypes;
    }

    private void addSuperTypeName(ClassOrInterfaceType type, Set<String> target) {
        target.add(qualifiedTypeName(type));
    }

    private String qualifiedTypeName(ClassOrInterfaceType type) {
        if (type.getScope().isPresent()) {
            return qualifiedTypeName(type.getScope().get()) + "." + type.getNameAsString();
        }
        return type.getNameAsString();
    }

    private void extractStaticScope(Expression scope, Set<String> referencedTypes) {
        if (scope instanceof NameExpr nameExpr) {
            String name = nameExpr.getNameAsString();
            if (!name.isEmpty() && Character.isUpperCase(name.charAt(0))) {
                referencedTypes.add(name);
            }
        } else if (scope instanceof FieldAccessExpr fieldAccess) {
            String fullScope = fieldAccess.toString();
            String lastSegment = fieldAccess.getNameAsString();
            if (!lastSegment.isEmpty() && Character.isUpperCase(lastSegment.charAt(0))) {
                referencedTypes.add(fullScope);
            }
        }
    }

    private String stripLastSegment(String qualifiedName) {
        int lastDot = qualifiedName.lastIndexOf('.');
        return (lastDot > 0) ? qualifiedName.substring(0, lastDot) : "";
    }
}
