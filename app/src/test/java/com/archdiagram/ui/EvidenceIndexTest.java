package com.archdiagram.ui;

import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.diagram.HldDiagram;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidenceIndexTest {

    private static final Path REPO = Path.of("src/test/resources/fixtures/microservice-kafka");

    private final ArchitectureModel model =
        ArchitectureModelJson.read(Path.of("src/test/resources/expected/microservice-kafka.json"));
    private final EvidenceIndex index = new EvidenceIndex(new AnalysisResult(model, REPO, null,
        Map.of("order", new Evidence("docker/docker-compose.yml", 44, "order:")), List.of(), null, null, null, null, null, List.of()));

    @Test
    void clickedConnectionShowsTheLineItComesFrom() throws IOException {
        List<EvidenceItem> items = index.forLink(new HldDiagram.Link("order", "kafka", "topik order"));

        assertEquals(1, items.size());
        Evidence evidence = items.get(0).evidence();
        assertTrue(SourceFile.read(REPO, evidence.file()).get(evidence.line() - 1).contains("kafkaTemplate.send(\"order\""));
    }

    @Test
    void contextArrowShowsAllConnectionsOfTheUser() {
        List<EvidenceItem> items = index.forLink(new HldDiagram.Link("uzytkownik", null, "Korzysta z systemu."));

        assertEquals(1, items.size());
        assertTrue(items.get(0).title().startsWith("uzytkownik → apache"), items.toString());
    }

    @Test
    void clickedServiceShowsItsDefinitionFactsAndConnections() {
        List<String> titles = index.forElement("order").stream().map(EvidenceItem::title).toList();

        assertEquals("order: definicja w docker-compose", titles.get(0));
        assertTrue(titles.contains("Publikuje na topik order"), titles.toString());
        assertTrue(titles.stream().anyMatch(t -> t.startsWith("apache → order")), titles.toString());
    }

    @Test
    void doesNotReadFilesOutsideTheRepository() {
        assertThrows(IOException.class, () -> SourceFile.read(REPO, "../../expected/microservice-kafka.json"));
    }
}
