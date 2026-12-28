package com.impactest.engine.selection;

import com.impactest.engine.analysis.JavaSourceAnalyzer;
import com.impactest.engine.dependency.DependencyGraphBuilder;
import com.impactest.engine.model.JavaClassInfo;
import com.impactest.engine.model.SelectedTest;
import com.impactest.engine.model.SelectedTest.Priority;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultEdge;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TestImpactSelectorTest {

    private final JavaSourceAnalyzer analyzer = new JavaSourceAnalyzer();
    private final DependencyGraphBuilder graphBuilder = new DependencyGraphBuilder();
    private final TestImpactSelector selector = new TestImpactSelector();

    @Test
    void selectsAndPrioritizesImpactedTestsOnly(@TempDir Path tempDir) throws Exception {
        Path mainDir = tempDir.resolve("src/main/java/com/demo");
        Path testDir = tempDir.resolve("src/test/java/com/demo");
        Files.createDirectories(mainDir);
        Files.createDirectories(testDir);

        // Source classes
        Files.writeString(mainDir.resolve("PaymentRepository.java"), """
                package com.demo;
                public class PaymentRepository {}
                """);

        Files.writeString(mainDir.resolve("PaymentService.java"), """
                package com.demo;
                public class PaymentService {
                    private PaymentRepository repo;
                }
                """);

        Files.writeString(mainDir.resolve("PaymentController.java"), """
                package com.demo;
                public class PaymentController {
                    private PaymentService service;
                }
                """);

        Files.writeString(mainDir.resolve("UserService.java"), """
                package com.demo;
                public class UserService {}
                """);

        // Test classes
        Files.writeString(testDir.resolve("PaymentRepositoryTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                public class PaymentRepositoryTest {
                    private PaymentRepository repo;
                    @Test void testRepo() {}
                }
                """);

        Files.writeString(testDir.resolve("PaymentServiceTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                public class PaymentServiceTest {
                    private PaymentService service;
                    @Test void testService() {}
                }
                """);

        Files.writeString(testDir.resolve("PaymentControllerTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                public class PaymentControllerTest {
                    private PaymentController controller;
                    @Test void testController() {}
                }
                """);

        Files.writeString(testDir.resolve("UserServiceTest.java"), """
                package com.demo;
                import org.junit.jupiter.api.Test;
                public class UserServiceTest {
                    private UserService userService;
                    @Test void testUser() {}
                }
                """);

        // 1. Parse all classes and build dependency graph
        List<JavaClassInfo> allClasses = analyzer.analyzeRepository(tempDir);
        Graph<String, DefaultEdge> graph = graphBuilder.buildGraph(allClasses);

        // 2. Simulate change in PaymentRepository
        Map<String, Integer> impacted = graphBuilder.findImpactedClasses(
                graph,
                Set.of("com.demo.PaymentRepository")
        );

        // 3. Select and prioritize impacted tests
        List<SelectedTest> selected = selector.selectImpactedTests(allClasses, impacted);

        assertEquals(3, selected.size());

        // Verify order and priority (HIGH -> MEDIUM -> LOW)
        assertEquals("com.demo.PaymentRepositoryTest", selected.get(0).testClass());
        assertEquals(Priority.HIGH, selected.get(0).priority());
        assertEquals(1, selected.get(0).dependencyDistance());

        assertEquals("com.demo.PaymentServiceTest", selected.get(1).testClass());
        assertEquals(Priority.MEDIUM, selected.get(1).priority());
        assertEquals(2, selected.get(1).dependencyDistance());

        assertEquals("com.demo.PaymentControllerTest", selected.get(2).testClass());
        assertEquals(Priority.LOW, selected.get(2).priority());
        assertEquals(3, selected.get(2).dependencyDistance());

        // Verify unrelated test is excluded
        assertTrue(selected.stream().noneMatch(t -> t.testClass().equals("com.demo.UserServiceTest")));
    }
}
