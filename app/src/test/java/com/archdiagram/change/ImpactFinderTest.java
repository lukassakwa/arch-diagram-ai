package com.archdiagram.change;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.change.ChangeImpact.AffectedFlow;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Skutki zmian zgadzaja sie z recznie spisanymi wzorcami. */
class ImpactFinderTest {

    private record Expected(String id, String repository, ChangeSet change, List<String> certain, List<String> possible,
        boolean technical) {
    }

    @TestFactory
    Stream<DynamicTest> impactsMatchTheHandWrittenList(@TempDir Path dir) throws IOException {
        Expected[] expected = new ObjectMapper().readValue(
            Path.of("src/test/resources/expected-impacts.json").toFile(), Expected[].class);
        Map<String, AnalysisResult> analyzed = new HashMap<>();
        for (Expected e : expected) {
            analyzed.computeIfAbsent(e.repository(), r -> analyze(r, dir.resolve(r)));
        }
        return Stream.of(expected).map(e -> DynamicTest.dynamicTest(e.id(), () -> {
            ChangeService changes = analyzed.get(e.repository()).changes();
            List<ChangeImpact> impacts = changes.impacts(changes.draw(e.change()).planned());

            assertEquals(1, impacts.size());
            assertEquals(e.certain().stream().sorted().toList(), flows(impacts.getFirst(), true), "pewne");
            assertEquals(e.possible().stream().sorted().toList(), flows(impacts.getFirst(), false), "mozliwe");
            assertEquals(e.technical(), impacts.getFirst().technical());
        }));
    }

    private static List<String> flows(ChangeImpact impact, boolean certain) {
        return impact.flows().stream().filter(f -> f.certain() == certain).map(AffectedFlow::start)
            .map(s -> s.id()).sorted().toList();
    }

    private static AnalysisResult analyze(String repository, Path dir) {
        return new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(Path.of("src/test/resources/fixtures", repository),
            repository, dir, false, (step, status, detail) -> { });
    }
}
