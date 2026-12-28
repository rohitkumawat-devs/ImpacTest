package com.impactest.engine.dependency;

import com.impactest.engine.analysis.JavaSourceAnalyzer;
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

class DependencyMappingRegressionTest {

    private final JavaSourceAnalyzer analyzer = new JavaSourceAnalyzer();
    private final DependencyGraphBuilder graphBuilder = new DependencyGraphBuilder();
    private final TestImpactSelector selector = new TestImpactSelector();

    // ==================== Problem 1: Duplicate simple names + wildcard imports ====================

    @Test
    void duplicateSimpleNamesWithWildcardAndExplicitImports(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/a/Helper.java", "package com.a; public class Helper {}");
        writeFile(tempDir, "src/main/java/com/b/Helper.java", "package com.b; public class Helper {}");
        writeFile(tempDir, "src/main/java/com/app/WildOnly.java",
                "package com.app; import com.a.*; public class WildOnly { Helper h; }");
        writeFile(tempDir, "src/main/java/com/app/BothWild.java",
                "package com.app; import com.a.*; import com.b.*; public class BothWild { Helper h; }");
        writeFile(tempDir, "src/main/java/com/app/ExplicitWins.java",
                "package com.app; import com.a.*; import com.b.Helper; public class ExplicitWins { Helper h; }");

        Map<String, Integer> impA = impacted(tempDir, "com.a.Helper");
        assertTrue(impA.containsKey("com.app.WildOnly"));
        assertTrue(impA.containsKey("com.app.BothWild"));
        assertFalse(impA.containsKey("com.app.ExplicitWins"));

        Map<String, Integer> impB = impacted(tempDir, "com.b.Helper");
        assertFalse(impB.containsKey("com.app.WildOnly"));
        assertTrue(impB.containsKey("com.app.BothWild"));
        assertTrue(impB.containsKey("com.app.ExplicitWins"));
    }

    @Test
    void staticWildcardImportResolvesNestedTypeWithDuplicateName(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/a/Outer.java",
                "package com.a; public class Outer { public static class Inner {} }");
        writeFile(tempDir, "src/main/java/com/b/Inner.java",
                "package com.b; public class Inner {}");
        writeFile(tempDir, "src/main/java/com/app/Consumer.java",
                "package com.app; import static com.a.Outer.*; public class Consumer { Inner i; }");

        Map<String, Integer> impA = impacted(tempDir, "com.a.Outer.Inner");
        assertTrue(impA.containsKey("com.app.Consumer"), "Static wildcard import should link nested Inner");

        Map<String, Integer> impB = impacted(tempDir, "com.b.Inner");
        assertFalse(impB.containsKey("com.app.Consumer"), "Unrelated com.b.Inner should not leak");
    }

    @Test
    void nestedClassResolvesTrueEnclosingPackageBeforeWildcardImport() {
        JavaClassInfo outer = new JavaClassInfo(
                "com.app.Outer", "Outer", "src/main/java/com/app/Outer.java",
                false, Set.of("com.b.*"), Set.of());
        JavaClassInfo inner = new JavaClassInfo(
                "com.app.Outer.Inner", "Inner", "src/main/java/com/app/Outer.java",
                false, Set.of("com.b.*"), Set.of("Helper", "com.app.Outer"));
        JavaClassInfo deep = new JavaClassInfo(
                "com.app.Outer.Middle.Leaf", "Leaf", "src/main/java/com/app/Outer.java",
                false, Set.of(), Set.of("Helper"));
        JavaClassInfo appHelper = new JavaClassInfo(
                "com.app.Helper", "Helper", "src/main/java/com/app/Helper.java",
                false, Set.of(), Set.of());
        JavaClassInfo bHelper = new JavaClassInfo(
                "com.b.Helper", "Helper", "src/main/java/com/b/Helper.java",
                false, Set.of(), Set.of());

        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(List.of(outer, inner, deep, appHelper, bHelper));

        Map<String, Integer> impApp = graphBuilder.findImpactedClasses(graph, Set.of("com.app.Helper"));
        assertTrue(impApp.containsKey("com.app.Outer.Inner"));
        assertTrue(impApp.containsKey("com.app.Outer.Middle.Leaf"));

        Map<String, Integer> impB = graphBuilder.findImpactedClasses(graph, Set.of("com.b.Helper"));
        assertFalse(impB.containsKey("com.app.Outer.Inner"));
        assertFalse(impB.containsKey("com.app.Outer.Middle.Leaf"));
    }

    @Test
    void qualifiedReferencesDoNotLeakToUnrelatedDuplicateSimpleNames(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/a/Outer.java",
                "package com.a; public class Outer { public static class Inner {} }");
        writeFile(tempDir, "src/main/java/com/b/Inner.java",
                "package com.b; public class Inner {}");
        writeFile(tempDir, "src/main/java/com/api/Role.java",
                "package com.api; public @interface Role { String value() default \"A\"; }");
        writeFile(tempDir, "src/main/java/com/other/Role.java",
                "package com.other; public @interface Role { String value() default \"B\"; }");
        writeFile(tempDir, "src/main/java/com/app/Consumer.java",
                "package com.app; import com.b.*; import com.other.*; @com.api.Role public class Consumer { com.a.Outer.Inner x; }");

        Map<String, Integer> impInner = impacted(tempDir, "com.a.Outer.Inner");
        assertTrue(impInner.containsKey("com.app.Consumer"));
        assertFalse(impacted(tempDir, "com.b.Inner").containsKey("com.app.Consumer"));

        Map<String, Integer> impRole = impacted(tempDir, "com.api.Role");
        assertTrue(impRole.containsKey("com.app.Consumer"));
        assertFalse(impacted(tempDir, "com.other.Role").containsKey("com.app.Consumer"));
    }

    // ==================== Problem 2: Implementations accessed through interfaces ====================

    @Test
    void interfaceImplementationsPropagateAcrossHierarchyNestedInterfacesAndTypes(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/api/BaseGateway.java",
                "package com.api; public interface BaseGateway { void pay(); }");
        writeFile(tempDir, "src/main/java/com/api/RetryGateway.java",
                "package com.api; public interface RetryGateway extends BaseGateway { void retry(); }");
        writeFile(tempDir, "src/main/java/com/impl/AbstractGateway.java",
                "package com.impl; import com.api.BaseGateway; public abstract class AbstractGateway implements BaseGateway {}");
        writeFile(tempDir, "src/main/java/com/impl/StripeGateway.java",
                "package com.impl; public class StripeGateway extends AbstractGateway { public void pay(){} }");
        writeFile(tempDir, "src/main/java/com/impl/RetryStripe.java",
                "package com.impl; import com.api.RetryGateway; public class RetryStripe implements RetryGateway { public void pay(){} public void retry(){} }");
        writeFile(tempDir, "src/main/java/com/impl/CardRecord.java",
                "package com.impl; import com.api.BaseGateway; public record CardRecord() implements BaseGateway { public void pay(){} }");
        writeFile(tempDir, "src/main/java/com/impl/EnumGateway.java",
                "package com.impl; import com.api.BaseGateway; public enum EnumGateway implements BaseGateway { DEFAULT; public void pay(){} }");
        writeFile(tempDir, "src/main/java/com/app/Checkout.java",
                "package com.app; import com.api.BaseGateway; public class Checkout { BaseGateway gw; }");
        writeFile(tempDir, "src/test/java/com/app/CheckoutTest.java",
                "package com.app; import org.junit.jupiter.api.Test; class CheckoutTest { Checkout c; @Test void t(){} }");

        for (String impl : List.of(
                "com.impl.StripeGateway",
                "com.impl.RetryStripe",
                "com.impl.CardRecord",
                "com.impl.EnumGateway"
        )) {
            Map<String, Integer> imp = impacted(tempDir, impl);
            assertTrue(imp.containsKey("com.app.Checkout"), impl + " should impact Checkout");
            assertTrue(imp.containsKey("com.app.CheckoutTest"), impl + " should impact CheckoutTest");
        }
    }

    @Test
    void nestedInterfaceExplicitImportResolvesQualifiedSuperType(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/api/Outer.java",
                "package com.api; public class Outer { public interface Gateway { void pay(); } }");
        writeFile(tempDir, "src/main/java/com/impl/StripeGateway.java",
                "package com.impl; import com.api.Outer.Gateway; public class StripeGateway implements Outer.Gateway { public void pay(){} }");
        writeFile(tempDir, "src/main/java/com/app/Checkout.java",
                "package com.app; import com.api.Outer; public class Checkout { Outer.Gateway gw; }");

        assertTrue(impacted(tempDir, "com.impl.StripeGateway").containsKey("com.app.Checkout"));
    }

    @Test
    void wildcardImportedInterfaceWithDuplicateNameConnectsOnlyMatchingCaller(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/a/Svc.java", "package com.a; public interface Svc { void go(); }");
        writeFile(tempDir, "src/main/java/com/b/Svc.java", "package com.b; public interface Svc { void go(); }");
        writeFile(tempDir, "src/main/java/com/impl/ASvcImpl.java",
                "package com.impl; import com.a.*; public class ASvcImpl implements Svc { public void go(){} }");
        writeFile(tempDir, "src/main/java/com/app/CallerA.java",
                "package com.app; import com.a.*; public class CallerA { Svc s; }");
        writeFile(tempDir, "src/main/java/com/app/CallerB.java",
                "package com.app; import com.b.*; public class CallerB { Svc s; }");

        Map<String, Integer> imp = impacted(tempDir, "com.impl.ASvcImpl");
        assertTrue(imp.containsKey("com.app.CallerA"));
        assertFalse(imp.containsKey("com.app.CallerB"));
    }

    // ==================== Problem 3: Nested class references ====================

    @Test
    void nestedClassReferencesResolveStaticImportGenericScopeAndInnerCreation(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/demo/Outer.java", """
                package com.demo;
                public class Outer<T> {
                    public class Inner {}
                    public static class StaticInner {
                        public static final int CONST = 1;
                        public static void go() {}
                    }
                    public static class Middle {
                        public static class Leaf {}
                    }
                }
                """);
        writeFile(tempDir, "src/main/java/com/other/Inner.java", "package com.other; public class Inner {}");
        writeFile(tempDir, "src/main/java/com/other/StaticInner.java", "package com.other; public class StaticInner {}");
        writeFile(tempDir, "src/main/java/com/app/StaticImportConsumer.java",
                "package com.app; import static com.demo.Outer.StaticInner; public class StaticImportConsumer { StaticInner s; }");
        writeFile(tempDir, "src/main/java/com/app/GenericConsumer.java",
                "package com.app; import com.demo.Outer; public class GenericConsumer { Outer<String>.Inner i; }");
        writeFile(tempDir, "src/main/java/com/app/InnerCreationConsumer.java",
                "package com.app; import com.demo.Outer; public class InnerCreationConsumer { Object o = new Outer().new Inner(); }");
        writeFile(tempDir, "src/main/java/com/app/DeepWildcardConsumer.java",
                "package com.app; import com.demo.*; public class DeepWildcardConsumer { Outer.Middle.Leaf l; }");
        writeFile(tempDir, "src/main/java/com/app/StaticAccessConsumer.java",
                "package com.app; import com.demo.*; public class StaticAccessConsumer { int k = Outer.StaticInner.CONST; void f(){ Outer.StaticInner.go(); } }");

        Map<String, Integer> impStatic = impacted(tempDir, "com.demo.Outer.StaticInner");
        assertTrue(impStatic.containsKey("com.app.StaticImportConsumer"));
        assertTrue(impStatic.containsKey("com.app.StaticAccessConsumer"));
        assertFalse(impacted(tempDir, "com.other.StaticInner").containsKey("com.app.StaticImportConsumer"));

        Map<String, Integer> impInner = impacted(tempDir, "com.demo.Outer.Inner");
        assertTrue(impInner.containsKey("com.app.GenericConsumer"));
        assertTrue(impInner.containsKey("com.app.InnerCreationConsumer"));
        assertFalse(impacted(tempDir, "com.other.Inner").containsKey("com.app.GenericConsumer"));
        assertFalse(impacted(tempDir, "com.other.Inner").containsKey("com.app.InnerCreationConsumer"));

        assertTrue(impacted(tempDir, "com.demo.Outer.Middle.Leaf").containsKey("com.app.DeepWildcardConsumer"));
    }

    // ==================== Problem 4: Wildcard imports ====================

    @Test
    void wildcardImportsResolveTypesAnnotationsEnumsAndStaticWildcard(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/example/Util.java", "package com.example; public class Util {}");
        writeFile(tempDir, "src/main/java/com/example/MyTag.java", "package com.example; public @interface MyTag {}");
        writeFile(tempDir, "src/main/java/com/example/Mode.java", "package com.example; public enum Mode { FAST, SLOW }");
        writeFile(tempDir, "src/main/java/com/example/Helper.java", "package com.example; public class Helper { public static int x(){ return 1; } }");
        writeFile(tempDir, "src/main/java/com/other/Helper.java", "package com.other; public class Helper {}");
        writeFile(tempDir, "src/main/java/com/app/Svc.java", """
                package com.app;
                import com.example.*;
                import static com.example.Mode.*;
                import static com.example.Helper.*;
                @MyTag
                public class Svc {
                    Util u;
                    Object m = FAST;
                    int a = x();
                }
                """);

        assertTrue(impacted(tempDir, "com.example.Util").containsKey("com.app.Svc"));
        assertTrue(impacted(tempDir, "com.example.MyTag").containsKey("com.app.Svc"));
        assertTrue(impacted(tempDir, "com.example.Mode").containsKey("com.app.Svc"));
        assertTrue(impacted(tempDir, "com.example.Helper").containsKey("com.app.Svc"));
        assertFalse(impacted(tempDir, "com.other.Helper").containsKey("com.app.Svc"));
    }

    // ==================== Problem 5: Annotation default value changes ====================

    @Test
    void annotationDefaultsNestedStaticImportsAndPackageInfoPropagateToTests(@TempDir Path tempDir) throws Exception {
        writeFile(tempDir, "src/main/java/com/api/Mode.java", "package com.api; public enum Mode { FAST, SLOW }");
        writeFile(tempDir, "src/main/java/com/api/HandlerA.java", "package com.api; public class HandlerA {}");
        writeFile(tempDir, "src/main/java/com/api/InnerAnn.java", "package com.api; public @interface InnerAnn { int v() default 1; }");
        writeFile(tempDir, "src/main/java/com/api/Config.java", """
                package com.api;
                import static com.api.Mode.FAST;
                public @interface Config {
                    Mode mode() default FAST;
                    Class<?>[] handlers() default { HandlerA.class };
                    InnerAnn inner() default @InnerAnn;
                }
                """);
        writeFile(tempDir, "src/main/java/com/api/Outer.java",
                "package com.api; public class Outer { public @interface Role { String value() default \"USER\"; } }");
        writeFile(tempDir, "src/main/java/com/other/Role.java",
                "package com.other; public @interface Role { String value() default \"OTHER\"; }");
        writeFile(tempDir, "src/main/java/com/api/PkgAnn.java",
                "package com.api; public @interface PkgAnn { String value() default \"v1\"; }");

        writeFile(tempDir, "src/main/java/com/app/package-info.java", "@com.api.PkgAnn package com.app;");
        writeFile(tempDir, "src/main/java/com/app/CfgSvc.java",
                "package com.app; import com.api.Config; @Config public class CfgSvc {}");
        writeFile(tempDir, "src/test/java/com/app/CfgSvcTest.java",
                "package com.app; import org.junit.jupiter.api.Test; class CfgSvcTest { CfgSvc s; @Test void t(){} }");
        writeFile(tempDir, "src/main/java/com/app/RoleSvc1.java",
                "package com.app; import static com.api.Outer.Role; @Role public class RoleSvc1 {}");
        writeFile(tempDir, "src/main/java/com/app/RoleSvc2.java",
                "package com.app; import static com.api.Outer.*; @Role public class RoleSvc2 {}");
        writeFile(tempDir, "src/main/java/com/unrelated/OtherSvc.java",
                "package com.unrelated; public class OtherSvc {}");

        List<JavaClassInfo> allClasses = analyzer.analyzeRepository(tempDir);
        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(allClasses);

        for (String changed : List.of("com.api.Mode", "com.api.HandlerA", "com.api.InnerAnn", "com.api.Config")) {
            Map<String, Integer> imp = graphBuilder.findImpactedClasses(graph, Set.of(changed));
            List<SelectedTest> tests = selector.selectImpactedTests(allClasses, imp);
            assertTrue(tests.stream().anyMatch(t -> t.testClass().equals("com.app.CfgSvcTest")),
                    changed + " should select CfgSvcTest");
        }

        Map<String, Integer> impNestedRole = graphBuilder.findImpactedClasses(graph, Set.of("com.api.Outer.Role"));
        assertTrue(impNestedRole.containsKey("com.app.RoleSvc1"));
        assertTrue(impNestedRole.containsKey("com.app.RoleSvc2"));
        assertFalse(graphBuilder.findImpactedClasses(graph, Set.of("com.other.Role")).containsKey("com.app.RoleSvc1"));
        assertFalse(graphBuilder.findImpactedClasses(graph, Set.of("com.other.Role")).containsKey("com.app.RoleSvc2"));

        Map<String, Integer> impPkgAnn = graphBuilder.findImpactedClasses(graph, Set.of("com.api.PkgAnn"));
        assertTrue(impPkgAnn.containsKey("com.app.CfgSvc"));
        assertTrue(impPkgAnn.containsKey("com.app.CfgSvcTest"));
        assertFalse(impPkgAnn.containsKey("com.unrelated.OtherSvc"));
    }

    private Map<String, Integer> impacted(Path repoRoot, String changedClass) throws Exception {
        List<JavaClassInfo> classes = analyzer.analyzeRepository(repoRoot);
        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(classes);
        return graphBuilder.findImpactedClasses(graph, Set.of(changedClass));
    }

    private void writeFile(Path root, String relativePath, String content) throws IOException {
        Path file = root.resolve(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
