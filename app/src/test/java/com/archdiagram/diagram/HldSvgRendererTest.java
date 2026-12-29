package com.archdiagram.diagram;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Klikniecie strzalki musi prowadzic do wlasciwego polaczenia. */
class HldSvgRendererTest {

    private final ArchitectureModel model =
        ArchitectureModelJson.read(Path.of("src/test/resources/expected/microservice-kafka.json"));
    private final Map<String, HldDiagram> diagrams = new HldSvgRenderer()
        .render(new StructurizrDiagramGenerator().build(model), model).stream()
        .collect(Collectors.toMap(HldDiagram::key, Function.identity()));

    @Test
    void everyContainerArrowIsClickableAndPointsToItsRelation() {
        HldDiagram containers = diagrams.get("containers");

        assertEquals(relations(r -> true), linksOf(containers));
        assertEquals(11, clickableArrows(containers));
        for (String id : List.of("uzytkownik", "apache", "order", "shipping", "invoicing", "kafka", "zookeeper", "postgres")) {
            assertTrue(containers.svg().contains("data-element=\"" + id + "\""), id);
        }
    }

    @Test
    void deploymentUsesModelIdsInsteadOfInstanceNames() {
        HldDiagram deployment = diagrams.get("deployment");

        assertEquals(relations(from -> !from.equals("uzytkownik")), linksOf(deployment));
        assertEquals(10, clickableArrows(deployment));
        assertTrue(deployment.svg().contains("data-element=\"order\""));
    }

    @Test
    void contextArrowLeadsFromTheUserToTheWholeSystem() {
        HldDiagram context = diagrams.get("context");

        assertEquals(List.of(new HldDiagram.Link("uzytkownik", null, "Korzysta z systemu.")), context.links());
        assertEquals(1, clickableArrows(context));
    }

    private Set<HldDiagram.Link> relations(java.util.function.Predicate<String> from) {
        return model.relations().stream().filter(r -> from.test(r.from()))
            .map(r -> new HldDiagram.Link(r.from(), r.to(), r.label())).collect(Collectors.toSet());
    }

    private static Set<HldDiagram.Link> linksOf(HldDiagram diagram) {
        return Set.copyOf(diagram.links());
    }

    private static long clickableArrows(HldDiagram diagram) {
        return Pattern.compile("<path data-rel=").matcher(diagram.svg()).results().count();
    }
}
