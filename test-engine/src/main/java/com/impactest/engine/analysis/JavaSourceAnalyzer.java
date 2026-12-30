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

    private static final Set<String> JUNIT_TEST_SIMPLE_NAMES = Set.of(
            "Test",
            "ParameterizedTest",
            "RepeatedTest",
            "TestFactory",
            "TestTemplate"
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
            String identityKey,
            String moduleRoot,
            String fullName,
            String packageName,
            boolean topLevel,
            boolean concreteClass,
            boolean compactSource,
            boolean staticMember,
            boolean annotationDeclaration,
            Set<String> imports,
            Set<String> superTypes,
            List<String> typeAnnotationNames,
            List<MethodMeta> methods,
            List<String> nestedMemberKeys,
            boolean explicitNonRuntimeRetention
    ) {
    }

    public record RepositoryAnalysisResult(
            List<JavaClassInfo> classes,
            List<String> parseErrors,
            List<String> analysisLimitations
    ) {
        public RepositoryAnalysisResult(List<JavaClassInfo> classes, List<String> parseErrors) {
            this(classes, parseErrors, List.of());
        }
    }

    private final ParserConfiguration parserConfig;

    public JavaSourceAnalyzer() {
        this.parserConfig = new ParserConfiguration()
                .setLanguageLevel(LanguageLevel.JAVA_25);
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
        List<TypeMeta> classMetas = new ArrayList<>();
        List<String> parseErrors = new ArrayList<>();
        List<String> analysisLimitations = new ArrayList<>();
        Map<String, PackageAnnotations> packageAnnotations = new HashMap<>();
        Map<String, TypeMeta> typeMetasByKey = new LinkedHashMap<>();
        Map<String, Set<String>> knownFullNamesByModule = new HashMap<>();

        try (Stream<Path> paths = Files.walk(repoRoot)) {
            List<Path> javaFiles = paths
                    .filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !isIgnoredPath(repoRoot.relativize(p)))
                    .sorted()
                    .toList();

            for (Path javaFile : javaFiles) {
                parseFile(
                        javaParser,
                        repoRoot,
                        javaFile,
                        classes,
                        classPackages,
                        classMetas,
                        parseErrors,
                        analysisLimitations,
                        packageAnnotations,
                        typeMetasByKey,
                        knownFullNamesByModule
                );
            }
        }

        // Resolve testClass semantically within each module boundary so subprojects with
        // identical FQNs never overwrite or pollute each other's metadata or custom annotations.
        for (int i = 0; i < classes.size(); i++) {
            JavaClassInfo cls = classes.get(i);
            TypeMeta meta = classMetas.get(i);
            Set<String> moduleKnownNames = knownFullNamesByModule.getOrDefault(meta.moduleRoot(), Set.of());
            boolean isTestClass = !meta.compactSource()
                    && meta.topLevel()
                    && meta.concreteClass()
                    && hasOrInheritsJUnitTestMethod(meta, typeMetasByKey, moduleKnownNames, new HashSet<>());

            String pkgKey = meta.moduleRoot() + ":" + classPackages.get(i);
            PackageAnnotations pkgMeta = packageAnnotations.get(pkgKey);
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

        return new RepositoryAnalysisResult(classes, parseErrors, analysisLimitations);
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
            List<TypeMeta> classMetas,
            List<String> parseErrors,
            List<String> analysisLimitations,
            Map<String, PackageAnnotations> packageAnnotations,
            Map<String, TypeMeta> typeMetasByKey,
            Map<String, Set<String>> knownFullNamesByModule
    ) {
        String relativePath = repoRoot.relativize(javaFile).toString().replace('\\', '/');
        String moduleRoot = JavaClassInfo.deriveModuleRoot(relativePath);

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

            // 1. Collect normal, wildcard, static, and module imports (JEP 511)
            Set<String> imports = new LinkedHashSet<>();
            Set<String> referencedTypes = new LinkedHashSet<>();
            List<String> moduleImports = new ArrayList<>();

            for (ImportDeclaration imp : cu.getImports()) {
                String importName = imp.getNameAsString();
                if (imp.isModule()) {
                    // Track module imports separately; never misinterpret them as class/package imports.
                    moduleImports.add(importName);
                    continue;
                }
                if (imp.isStatic()) {
                    if (imp.isAsterisk()) {
                        imports.add(importName + ".*");
                        imports.add(importName);
                        referencedTypes.add(importName);
                    } else {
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

            boolean hasModuleImports = !moduleImports.isEmpty();

            // Capture package-level annotations from package-info.java scoped to this module
            if (relativePath.equals("package-info.java") || relativePath.endsWith("/package-info.java")) {
                Set<String> pkgAnnRefs = new LinkedHashSet<>();
                cu.getPackageDeclaration().ifPresent(pd ->
                        pd.getAnnotations().forEach(ann -> pkgAnnRefs.add(ann.getNameAsString()))
                );
                if (!pkgAnnRefs.isEmpty()) {
                    String pkgKey = moduleRoot + ":" + packageName;
                    packageAnnotations.compute(pkgKey, (k, existing) -> {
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

            if (hasModuleImports) {
                analysisLimitations.add(
                        "Module import(s) " + moduleImports + " in " + relativePath
                                + " cannot be fully resolved without module-path metadata."
                );
            }

            // 2. Collect standard type references (preserving qualified names and stripping type args)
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

            // 7. Extract top-level and nested types (including Java 25 compact source files)
            for (TypeDeclaration<?> topLevelType : cu.getTypes()) {
                extractTypesRecursively(
                        topLevelType,
                        moduleRoot,
                        packageName,
                        null,
                        relativePath,
                        imports,
                        referencedTypes,
                        hasModuleImports,
                        classes,
                        classPackages,
                        classMetas,
                        analysisLimitations,
                        typeMetasByKey,
                        knownFullNamesByModule
                );
            }

        } catch (IOException e) {
            parseErrors.add("I/O error reading " + relativePath + ": " + e.getMessage());
        }
    }

    private void extractTypesRecursively(
            TypeDeclaration<?> type,
            String moduleRoot,
            String packageName,
            String enclosingFullName,
            String relativePath,
            Set<String> imports,
            Set<String> fileReferencedTypes,
            boolean hasModuleImports,
            List<JavaClassInfo> classes,
            List<String> classPackages,
            List<TypeMeta> classMetas,
            List<String> analysisLimitations,
            Map<String, TypeMeta> typeMetasByKey,
            Map<String, Set<String>> knownFullNamesByModule
    ) {
        if (!(type instanceof ClassOrInterfaceDeclaration
                || type instanceof RecordDeclaration
                || type instanceof EnumDeclaration
                || type instanceof AnnotationDeclaration)) {
            return;
        }

        boolean isCompact = (type instanceof ClassOrInterfaceDeclaration cid) && cid.isCompact();
        String simpleName = isCompact
                ? deriveSimpleNameFromFile(relativePath)
                : type.getNameAsString();
        String fullName;
        if (enclosingFullName != null) {
            fullName = enclosingFullName + "." + simpleName;
        } else {
            fullName = packageName.isEmpty() ? simpleName : packageName + "." + simpleName;
        }
        String identityKey = JavaClassInfo.qualifiedIdentity(moduleRoot, fullName);

        boolean isTopLevel = (enclosingFullName == null);
        boolean isConcreteClass = (type instanceof ClassOrInterfaceDeclaration cid)
                && !cid.isInterface()
                && !cid.isAbstract();
        boolean isStaticMember = type.isStatic();
        boolean isAnnotationDecl = (type instanceof AnnotationDeclaration);

        Set<String> classRefs = new LinkedHashSet<>(fileReferencedTypes);
        classRefs.remove(simpleName);
        classRefs.remove(fullName);

        if (enclosingFullName != null) {
            classRefs.add(enclosingFullName);
        }

        Set<String> superTypes = extractSuperTypes(type);

        List<String> typeAnnotationNames = type.getAnnotations().stream()
                .map(AnnotationExpr::getNameAsString)
                .toList();
        List<MethodMeta> methods = type.getMethods().stream()
                .map(this::extractMethodMeta)
                .toList();

        if (isCompact && containsPotentialTestMethod(methods, packageName, imports, hasModuleImports)) {
            analysisLimitations.add(
                    "Compact source file containing test method(s) is not fully supported for deterministic impact analysis: "
                            + relativePath
            );
        }

        List<String> nestedMemberKeys = new ArrayList<>();
        for (var member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType
                    && (nestedType instanceof ClassOrInterfaceDeclaration
                    || nestedType instanceof RecordDeclaration
                    || nestedType instanceof EnumDeclaration
                    || nestedType instanceof AnnotationDeclaration)) {
                String nestedSimple = (nestedType instanceof ClassOrInterfaceDeclaration ncid && ncid.isCompact())
                        ? deriveSimpleNameFromFile(relativePath)
                        : nestedType.getNameAsString();
                nestedMemberKeys.add(JavaClassInfo.qualifiedIdentity(moduleRoot, fullName + "." + nestedSimple));
            }
        }
        boolean explicitNonRuntimeRetention = isAnnotationDecl
                && hasExplicitNonRuntimeRetention(type, packageName, imports);

        Set<String> importsCopy = new LinkedHashSet<>(imports);
        TypeMeta meta = new TypeMeta(
                identityKey,
                moduleRoot,
                fullName,
                packageName,
                isTopLevel,
                isConcreteClass,
                isCompact,
                isStaticMember,
                isAnnotationDecl,
                importsCopy,
                new LinkedHashSet<>(superTypes),
                typeAnnotationNames,
                methods,
                nestedMemberKeys,
                explicitNonRuntimeRetention
        );

        TypeMeta existing = typeMetasByKey.putIfAbsent(identityKey, meta);
        if (existing != null) {
            analysisLimitations.add(
                    "Duplicate class identity '" + identityKey + "' declared in multiple files within the same module ("
                            + relativePath + ")."
            );
        }
        knownFullNamesByModule
                .computeIfAbsent(moduleRoot, k -> new HashSet<>())
                .add(fullName);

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
        classMetas.add(meta);

        // Recurse into nested types
        for (var member : type.getMembers()) {
            if (member instanceof TypeDeclaration<?> nestedType) {
                extractTypesRecursively(
                        nestedType,
                        moduleRoot,
                        packageName,
                        fullName,
                        relativePath,
                        imports,
                        fileReferencedTypes,
                        hasModuleImports,
                        classes,
                        classPackages,
                        classMetas,
                        analysisLimitations,
                        typeMetasByKey,
                        knownFullNamesByModule
                );
            }
        }
    }

    private boolean containsPotentialTestMethod(
            List<MethodMeta> methods,
            String packageName,
            Set<String> imports,
            boolean hasModuleImports
    ) {
        Set<String> junitFqns = allKnownJUnitTestFqns();
        for (MethodMeta method : methods) {
            if (method.isStatic() || method.isPrivate()) {
                continue;
            }
            for (String annName : method.annotationNames()) {
                String resolved = resolveTypeForDiscovery(
                        annName, "", packageName, imports, Set.of(), junitFqns
                );
                if (resolved != null && junitFqns.contains(resolved)) {
                    return true;
                }
                if (hasModuleImports && JUNIT_TEST_SIMPLE_NAMES.contains(annName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String deriveSimpleNameFromFile(String relativePath) {
        String normalized = relativePath.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String fileName = (slash >= 0) ? normalized.substring(slash + 1) : normalized;
        return fileName.endsWith(".java")
                ? fileName.substring(0, fileName.length() - 5)
                : fileName;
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
            String resolved = resolveTypeForDiscovery(
                    ann.getNameAsString(), "", packageName, imports, Set.of(), RETENTION_ANNOTATION_FQNS
            );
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
            Map<String, TypeMeta> typeMetasByKey,
            Set<String> moduleKnownNames,
            Set<String> visitedKeys
    ) {
        if (!visitedKeys.add(meta.identityKey())) {
            return false;
        }

        // 1. Direct methods on this type
        for (MethodMeta method : meta.methods()) {
            if (method.isStatic() || method.isPrivate()) {
                continue;
            }
            for (String annName : method.annotationNames()) {
                if (isJUnitTestAnnotation(annName, meta, typeMetasByKey, moduleKnownNames, method.isPublic(), new HashSet<>())) {
                    return true;
                }
            }
        }

        // 2. JUnit 5 @Nested non-static inner classes
        for (String nestedKey : meta.nestedMemberKeys()) {
            TypeMeta nestedMeta = typeMetasByKey.get(nestedKey);
            if (nestedMeta != null && nestedMeta.concreteClass() && !nestedMeta.staticMember()
                    && isAnnotatedWithJUnit5Nested(nestedMeta, moduleKnownNames)
                    && hasOrInheritsJUnitTestMethod(nestedMeta, typeMetasByKey, moduleKnownNames, visitedKeys)) {
                return true;
            }
        }

        // 3. Inherited test methods from superclasses / superinterfaces within the same module
        for (String superRef : meta.superTypes()) {
            String resolvedSuper = resolveTypeForDiscovery(
                    superRef, meta.fullName(), meta.packageName(), meta.imports(), moduleKnownNames, Set.of()
            );
            if (resolvedSuper != null) {
                String superKey = JavaClassInfo.qualifiedIdentity(meta.moduleRoot(), resolvedSuper);
                TypeMeta superMeta = typeMetasByKey.get(superKey);
                if (superMeta != null
                        && hasOrInheritsJUnitTestMethod(superMeta, typeMetasByKey, moduleKnownNames, visitedKeys)) {
                    return true;
                }
            }
        }

        return false;
    }

    private boolean isAnnotatedWithJUnit5Nested(TypeMeta meta, Set<String> moduleKnownNames) {
        for (String annName : meta.typeAnnotationNames()) {
            String resolved = resolveTypeForDiscovery(
                    annName, meta.fullName(), meta.packageName(), meta.imports(), moduleKnownNames, JUNIT5_NESTED_ANNOTATION_FQNS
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
            Map<String, TypeMeta> typeMetasByKey,
            Set<String> moduleKnownNames,
            boolean methodIsPublic,
            Set<String> visitedAnnotations
    ) {
        String resolved = resolveTypeForDiscovery(
                annName,
                context.fullName(),
                context.packageName(),
                context.imports(),
                moduleKnownNames,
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
        String annKey = JavaClassInfo.qualifiedIdentity(context.moduleRoot(), resolved);
        TypeMeta annMeta = typeMetasByKey.get(annKey);
        if (annMeta != null && annMeta.annotationDeclaration() && !annMeta.explicitNonRuntimeRetention()) {
            return isMetaAnnotatedWithJUnit5Test(annMeta, typeMetasByKey, moduleKnownNames, visitedAnnotations);
        }
        return false;
    }

    private boolean isMetaAnnotatedWithJUnit5Test(
            TypeMeta annMeta,
            Map<String, TypeMeta> typeMetasByKey,
            Set<String> moduleKnownNames,
            Set<String> visitedAnnotations
    ) {
        if (!visitedAnnotations.add(annMeta.identityKey())) {
            return false;
        }
        for (String metaAnnName : annMeta.typeAnnotationNames()) {
            String resolved = resolveTypeForDiscovery(
                    metaAnnName,
                    annMeta.fullName(),
                    annMeta.packageName(),
                    annMeta.imports(),
                    moduleKnownNames,
                    JUNIT5_TEST_ANNOTATION_FQNS
            );
            if (resolved == null) {
                continue;
            }
            if (JUNIT5_TEST_ANNOTATION_FQNS.contains(resolved)) {
                return true;
            }
            String nextKey = JavaClassInfo.qualifiedIdentity(annMeta.moduleRoot(), resolved);
            TypeMeta nextMeta = typeMetasByKey.get(nextKey);
            if (nextMeta != null && nextMeta.annotationDeclaration() && !nextMeta.explicitNonRuntimeRetention()
                    && isMetaAnnotatedWithJUnit5Test(nextMeta, typeMetasByKey, moduleKnownNames, visitedAnnotations)) {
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
        if (externalTargetFqns.contains(ref) || knownTypeNames.contains(ref)) {
            return ref;
        }

        if (!sourceFullName.isEmpty()) {
            String ownNested = sourceFullName + "." + ref;
            if (knownTypeNames.contains(ownNested)) {
                return ownNested;
            }
        }

        String topSegment = ref.contains(".") ? ref.substring(0, ref.indexOf('.')) : ref;
        String suffix = ref.contains(".") ? ref.substring(ref.indexOf('.')) : "";
        for (String imp : imports) {
            if (!imp.endsWith(".*")) {
                if (imp.endsWith("." + ref)) {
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
