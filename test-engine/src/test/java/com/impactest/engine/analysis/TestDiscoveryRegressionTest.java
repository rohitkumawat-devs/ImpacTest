package com.impactest.engine.analysis;

import com.impactest.engine.dependency.DependencyGraphBuilder;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.selection.TestImpactSelector;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TestDiscoveryRegressionTest {

    private final JavaSourceAnalyzer analyzer = new JavaSourceAnalyzer();
    private final DependencyGraphBuilder graphBuilder = new DependencyGraphBuilder();
    private final TestImpactSelector selector = new TestImpactSelector();

    // ==================== 1. Helper classes inside src/test/java ====================

    @Test
    void helperFixtureAndUtilityClassesInSrcTestAreNotClassifiedOrSelectedAsTests(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/example/PaymentService.java",
                "package com.example; public class PaymentService {}");
        writeFile(tempDir, "src/test/java/com/example/SharedTestHelper.java",
                "package com.example; public class SharedTestHelper { public PaymentService svc() { return new PaymentService(); } }");
        writeFile(tempDir, "src/test/java/com/example/PaymentFixtures.java",
                "package com.example; public class PaymentFixtures { public static PaymentService create() { return new PaymentService(); } }");
        writeFile(tempDir, "src/test/java/com/example/PaymentDataTest.java",
                "package com.example; public class PaymentDataTest { public String helperOnly() { return \"fixture\"; } }");
        writeFile(tempDir, "src/test/java/com/example/PaymentServiceTest.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                class PaymentServiceTest {
                    private final SharedTestHelper helper = new SharedTestHelper();
                    @Test void processesPayment() {}
                }
                """);
        writeFile(tempDir, "src/test/java/com/example/PaymentRefundTest.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                class PaymentRefundTest {
                    private final SharedTestHelper helper = new SharedTestHelper();
                    @Test void refundsPayment() {}
                }
                """);

        List<JavaClassInfo> classes = analyzer.analyzeRepository(tempDir);
        assertFalse(isTestClass(classes, "com.example.SharedTestHelper"));
        assertFalse(isTestClass(classes, "com.example.PaymentFixtures"));
        assertFalse(isTestClass(classes, "com.example.PaymentDataTest"));
        assertTrue(isTestClass(classes, "com.example.PaymentServiceTest"));
        assertTrue(isTestClass(classes, "com.example.PaymentRefundTest"));

        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(classes);
        Map<String, Integer> impacted = graphBuilder.findImpactedClasses(graph, Set.of("com.example.PaymentService"));
        List<String> selected = selector.selectImpactedTests(classes, impacted).stream()
                .map(SelectedTest::testClass)
                .toList();

        assertEquals(List.of("com.example.PaymentRefundTest", "com.example.PaymentServiceTest"), selected);
    }

    // ==================== 2. Production class named AbTest ====================

    @Test
    void productionClassNamedAbTestIsNotClassifiedAsTest(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/example/AbTest.java",
                "package com.example; public class AbTest { public String variant() { return \"A\"; } }");
        writeFile(tempDir, "src/main/java/com/example/Test.java",
                "package com.example; public @interface Test {}");
        writeFile(tempDir, "src/main/java/com/example/ProdWithCustomTest.java",
                "package com.example; public class ProdWithCustomTest { @Test public void check() {} }");

        List<JavaClassInfo> classes = analyzer.analyzeRepository(tempDir);
        assertFalse(isTestClass(classes, "com.example.AbTest"));
        assertFalse(isTestClass(classes, "com.example.ProdWithCustomTest"));
    }

    // ==================== 3. Inherited JUnit 5 & JUnit 4 tests ====================

    @Test
    void inheritedJUnit5AndJUnit4TestsAreDiscovered(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/test/java/com/example/AbstractBaseCheck.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                public abstract class AbstractBaseCheck {
                    @Test void inheritedCheck() {}
                }
                """);
        writeFile(tempDir, "src/test/java/com/example/ConcreteSubOnlyInherited.java",
                "package com.example; public class ConcreteSubOnlyInherited extends AbstractBaseCheck {}");
        writeFile(tempDir, "src/test/java/com/example/TestPaymentSub.java",
                "package com.example; public class TestPaymentSub extends AbstractBaseCheck {}");
        writeFile(tempDir, "src/test/java/com/example/SubWithOwnMethod.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                public class SubWithOwnMethod extends AbstractBaseCheck {
                    @Test void ownCheck() {}
                }
                """);
        writeFile(tempDir, "src/test/java/com/example/Level2Mid.java",
                "package com.example; public abstract class Level2Mid extends AbstractBaseCheck {}");
        writeFile(tempDir, "src/test/java/com/example/Level3Leaf.java",
                "package com.example; public class Level3Leaf extends Level2Mid {}");
        writeFile(tempDir, "src/test/java/com/example/ContractInterface.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                public interface ContractInterface {
                    @Test default void defaultContractTest() {}
                }
                """);
        writeFile(tempDir, "src/test/java/com/example/ContractImplCheck.java",
                "package com.example; public class ContractImplCheck implements ContractInterface {}");
        writeFile(tempDir, "src/test/java/com/example/JUnit4Base.java", """
                package com.example;
                import org.junit.Test;
                public abstract class JUnit4Base {
                    @Test public void legacyTest() {}
                }
                """);
        writeFile(tempDir, "src/test/java/com/example/JUnit4Sub.java",
                "package com.example; public class JUnit4Sub extends JUnit4Base {}");
        writeFile(tempDir, "src/test/java/com/example/JUnit4NonPublicMethod.java", """
                package com.example;
                import org.junit.Test;
                public class JUnit4NonPublicMethod {
                    @Test void packagePrivateNotRunnableInJUnit4() {}
                }
                """);

        List<JavaClassInfo> classes = analyzer.analyzeRepository(tempDir);
        assertFalse(isTestClass(classes, "com.example.AbstractBaseCheck"));
        assertFalse(isTestClass(classes, "com.example.Level2Mid"));
        assertFalse(isTestClass(classes, "com.example.ContractInterface"));
        assertFalse(isTestClass(classes, "com.example.JUnit4Base"));
        assertFalse(isTestClass(classes, "com.example.JUnit4NonPublicMethod"));

        assertTrue(isTestClass(classes, "com.example.ConcreteSubOnlyInherited"));
        assertTrue(isTestClass(classes, "com.example.TestPaymentSub"));
        assertTrue(isTestClass(classes, "com.example.SubWithOwnMethod"));
        assertTrue(isTestClass(classes, "com.example.Level3Leaf"));
        assertTrue(isTestClass(classes, "com.example.ContractImplCheck"));
        assertTrue(isTestClass(classes, "com.example.JUnit4Sub"));
    }

    // ==================== 4. Custom annotations vs genuine JUnit / composed annotations ====================

    @Test
    void customAnnotationsAreRejectedWhileValidJUnitAndComposedAnnotationsAreAccepted(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/test/java/com/example/Test.java",
                "package com.example; public @interface Test {}");
        writeFile(tempDir, "src/test/java/com/example/ParameterizedTest.java",
                "package com.example; public @interface ParameterizedTest {}");
        writeFile(tempDir, "src/test/java/com/example/RandomMarker.java",
                "package com.example; public @interface RandomMarker {}");
        writeFile(tempDir, "src/test/java/com/example/FastTest.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                @Test
                public @interface FastTest {}
                """);
        writeFile(tempDir, "src/test/java/com/example/SmokeAlias.java", """
                package com.example;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                @FastTest
                public @interface SmokeAlias {}
                """);
        writeFile(tempDir, "src/test/java/com/example/SourceOnlyMeta.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.SOURCE)
                @Target(ElementType.METHOD)
                @Test
                public @interface SourceOnlyMeta {}
                """);
        writeFile(tempDir, "src/test/java/com/example/JUnit4Meta.java", """
                package com.example;
                import org.junit.Test;
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME)
                @Target(ElementType.METHOD)
                @Test
                public @interface JUnit4Meta {}
                """);

        // Should NOT be classified as test classes
        writeFile(tempDir, "src/test/java/com/example/LocalCustomTestAnn.java",
                "package com.example; public class LocalCustomTestAnn { @Test void fake() {} }");
        writeFile(tempDir, "src/test/java/com/example/LocalCustomParamAnn.java",
                "package com.example; public class LocalCustomParamAnn { @ParameterizedTest void fake() {} }");
        writeFile(tempDir, "src/test/java/com/example/RandomMarkerUsage.java",
                "package com.example; public class RandomMarkerUsage { @RandomMarker void helper() {} }");
        writeFile(tempDir, "src/test/java/com/example/WildcardShadowedByLocal.java",
                "package com.example; import org.junit.jupiter.api.*; public class WildcardShadowedByLocal { @Test void fake() {} }");
        writeFile(tempDir, "src/test/java/com/example/ExplicitFakeImport.java",
                "package com.example; import com.other.Test; public class ExplicitFakeImport { @Test void fake() {} }");
        writeFile(tempDir, "src/test/java/com/example/SourceOnlyMetaUsage.java",
                "package com.example; public class SourceOnlyMetaUsage { @SourceOnlyMeta void notRuntime() {} }");
        writeFile(tempDir, "src/test/java/com/example/JUnit4MetaUsage.java",
                "package com.example; public class JUnit4MetaUsage { @JUnit4Meta public void unsupportedInJUnit4() {} }");
        writeFile(tempDir, "src/test/java/com/example/StaticNestedWithoutNestedAnn.java", """
                package com.example;
                import org.junit.jupiter.api.Test;
                public class StaticNestedWithoutNestedAnn {
                    public static class InnerHelper {
                        @Test void notExecutedAsNested() {}
                    }
                }
                """);

        // SHOULD be classified as test classes
        writeFile(tempDir, "src/test/java/com/example/ExplicitJUnit5ShadowsLocal.java",
                "package com.example; import org.junit.jupiter.api.Test; public class ExplicitJUnit5ShadowsLocal { @Test void real() {} }");
        writeFile(tempDir, "src/test/java/com/example/FqnJUnit5.java",
                "package com.example; public class FqnJUnit5 { @org.junit.jupiter.api.Test void real() {} }");
        writeFile(tempDir, "src/test/java/com/example/FqnJUnit4.java",
                "package com.example; public class FqnJUnit4 { @org.junit.Test public void real() {} }");
        writeFile(tempDir, "src/test/java/com/example/ComposedFastUsage.java",
                "package com.example; public class ComposedFastUsage { @FastTest void fast() {} }");
        writeFile(tempDir, "src/test/java/com/example/TwoLevelComposedUsage.java",
                "package com.example; public class TwoLevelComposedUsage { @SmokeAlias void smoke() {} }");
        writeFile(tempDir, "src/test/java/com/example/ValidNestedSuite.java", """
                package com.example;
                import org.junit.jupiter.api.Nested;
                import org.junit.jupiter.api.Test;
                public class ValidNestedSuite {
                    @Nested class Inner {
                        @Test void nestedCase() {}
                    }
                }
                """);

        List<JavaClassInfo> classes = analyzer.analyzeRepository(tempDir);

        // Negative assertions
        assertFalse(isTestClass(classes, "com.example.LocalCustomTestAnn"));
        assertFalse(isTestClass(classes, "com.example.LocalCustomParamAnn"));
        assertFalse(isTestClass(classes, "com.example.RandomMarkerUsage"));
        assertFalse(isTestClass(classes, "com.example.WildcardShadowedByLocal"));
        assertFalse(isTestClass(classes, "com.example.ExplicitFakeImport"));
        assertFalse(isTestClass(classes, "com.example.SourceOnlyMetaUsage"));
        assertFalse(isTestClass(classes, "com.example.JUnit4MetaUsage"));
        assertFalse(isTestClass(classes, "com.example.StaticNestedWithoutNestedAnn"));

        // Positive assertions
        assertTrue(isTestClass(classes, "com.example.ExplicitJUnit5ShadowsLocal"));
        assertTrue(isTestClass(classes, "com.example.FqnJUnit5"));
        assertTrue(isTestClass(classes, "com.example.FqnJUnit4"));
        assertTrue(isTestClass(classes, "com.example.ComposedFastUsage"));
        assertTrue(isTestClass(classes, "com.example.TwoLevelComposedUsage"));
        assertTrue(isTestClass(classes, "com.example.ValidNestedSuite"));
        assertFalse(isTestClass(classes, "com.example.ValidNestedSuite.Inner"));
    }

    @Test
    void cyclicMetaAnnotationsAndCyclicInheritanceTerminateSafely(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/test/java/com/example/CycleAnnA.java",
                "package com.example; @CycleAnnB public @interface CycleAnnA {}");
        writeFile(tempDir, "src/test/java/com/example/CycleAnnB.java",
                "package com.example; @CycleAnnA public @interface CycleAnnB {}");
        writeFile(tempDir, "src/test/java/com/example/CycleAnnUser.java",
                "package com.example; public class CycleAnnUser { @CycleAnnA void f() {} }");
        writeFile(tempDir, "src/test/java/com/example/CycleClassA.java",
                "package com.example; public class CycleClassA extends CycleClassB {}");
        writeFile(tempDir, "src/test/java/com/example/CycleClassB.java",
                "package com.example; public class CycleClassB extends CycleClassA {}");

        List<JavaClassInfo> classes = analyzer.analyzeRepository(tempDir);
        assertFalse(isTestClass(classes, "com.example.CycleAnnUser"));
        assertFalse(isTestClass(classes, "com.example.CycleClassA"));
        assertFalse(isTestClass(classes, "com.example.CycleClassB"));
    }

    private boolean isTestClass(List<JavaClassInfo> classes, String fullName) {
        return classes.stream()
                .filter(c -> c.fullName().equals(fullName))
                .findFirst()
                .map(JavaClassInfo::testClass)
                .orElseThrow(() -> new AssertionError("Class not found: " + fullName));
    }

    private void writeFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
