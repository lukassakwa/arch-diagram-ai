package com.archdiagram.analysis;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.diagram.HldDiagram;
import com.archdiagram.diagram.HldSvgRenderer;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.ModelDiff;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Te same reguly musza dzialac na systemach o roznej architekturze (broker, Zuul z Eureka, Spring Cloud Gateway z
 * gotowymi obrazami).
 */
class ReferenceRepositoriesTest {

    @ParameterizedTest
    @ValueSource(strings = {"microservice-kafka", "ewolff-microservice", "spring-petclinic-microservices"})
    void parserFactsAloneGiveTheExpectedArchitecture(String repository, @TempDir Path tempDir) {
        AnalysisResult result = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(tempDir.resolve("cache"))).analyzeRepository(
            Path.of("src/test/resources/fixtures", repository), repository, tempDir, false, (step, status, detail) -> { });

        ModelDiff diff = ModelDiff.compare(result.model(),
            ArchitectureModelJson.read(Path.of("src/test/resources/expected", repository + ".json")));
        assertTrue(diff.isEmpty(), diff.format() + "\nOstrzezenia: " + String.join("\n", result.model().warnings()));

        HldDiagram containers = new HldSvgRenderer().render(result.workspace(), result.model()).stream()
            .filter(d -> d.key().equals("containers")).findFirst().orElseThrow();
        assertEquals(result.model().relations().size(), containers.links().size());
        assertEquals(containers.links().size(),
            Pattern.compile("<path data-rel=").matcher(containers.svg()).results().count());
    }
}
