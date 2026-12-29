package com.archdiagram.change;

import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lista zmian -> sprawdzenie -> jeden diagram z zaznaczonymi zmianami, bez LLM. */
class ChangeServiceTest {

    private static final Path REPO = Path.of("src/test/resources/fixtures/microservice-kafka");

    private final ArchitectureModel model =
        ArchitectureModelJson.read(Path.of("src/test/resources/expected/microservice-kafka.json"));
    private final ChangeService changes = new ChangeService(model, REPO, List.of(), null, null);
    private final ChangeSet example = ChangeSet.read(Path.of("src/test/resources/changes/microservice-kafka.json"));

    @Test
    void oneDiagramShowsWhatIsAddedChangedAndRemoved() {
        DrawnChange drawn = changes.draw(example);

        assertEquals(13, drawn.diagram().links().size());
        assertEquals(13, Pattern.compile("<path data-rel=").matcher(drawn.diagram().svg()).results().count());
        for (String id : List.of("notification", "poczta", "order", "zookeeper")) {
            assertTrue(drawn.diagram().svg().contains("data-element=\"" + id + "\""), id);
        }
        assertArrow(drawn, "notification", "ADDED");
        assertArrow(drawn, "baza dborder → baza orders", "CHANGED");
        assertArrow(drawn, "trasa /invoicing", "REMOVED");
        assertArrow(drawn, "KAFKA_ZOOKEEPER_CONNECT", "REMOVED");
        assertArrow(drawn, "trasa /order", "Relationship");
        assertTrue(drawn.diagram().svg().contains("usunięte") || drawn.diagram().svg().contains("usuni&#281;te"));
        assertFalse(Pattern.compile("data-rel=\"\\d+\"[^>]*>(Zmiana|dodane|zmienione)<").matcher(drawn.diagram().svg()).find());
    }

    @Test
    void removedElementTakesItsConnectionsAndWarnsWhoUsesIt() {
        PlannedArchitecture planned = changes.draw(change(List.of(element(ChangeKind.REMOVED, "postgres")), List.of())).planned();

        assertEquals(3, planned.relations().size());
        assertEquals(3, planned.warnings().size());
        assertTrue(planned.warnings().getFirst().contains("order korzysta dziś z usuwanego elementu postgres"));
    }

    @Test
    void topicWithoutSenderIsReported() {
        PlannedArchitecture planned = changes.draw(change(List.of(),
            List.of(relation(ChangeKind.REMOVED, "order", "kafka", null)))).planned();

        assertEquals(List.of("kafka, topik order: po zmianie jest odbiorca, ale nie ma nadawcy."), planned.warnings());
    }

    @Test
    void changeThatDoesNotFitTheModelIsRejectedWithAllProblemsAtOnce() {
        ElementChange inventedCode = new ElementChange(ChangeKind.CHANGED, "order", null, null, "nowe pole", "powód",
            List.of(new Evidence("nie/ma.java", 1, "x")));
        InvalidChangeException e = assertThrows(InvalidChangeException.class, () -> changes.draw(change(
            List.of(element(ChangeKind.REMOVED, "redis"), element(ChangeKind.ADDED, "Or-der"), inventedCode,
                element(ChangeKind.REMOVED, "zookeeper")),
            List.of(relation(ChangeKind.REMOVED, "order", "shipping", null),
                relation(ChangeKind.ADDED, "order", "kafka", "topik order"),
                relation(ChangeKind.ADDED, "order", "zookeeper", "nowe"),
                relation(ChangeKind.ADDED, "order", "nikt", "nowe")))));

        List<String> expected = List.of("\"redis\" nie istnieje", "jest już element \"order\"", "wskazany kod nie istnieje",
            "order → shipping nie istnieje", "\"zookeeper\" jest usuwany", "nie ma elementu \"nikt\"",
            "order → kafka (topik order) już istnieje");
        assertEquals(expected.size(), e.problems().size(), e.getMessage());
        for (String problem : expected) {
            assertTrue(e.getMessage().contains(problem), problem + "\n" + e.getMessage());
        }
    }

    @Test
    void wrongLabelOfTheOnlyConnectionShowsTheWholeLabel() {
        InvalidChangeException e = assertThrows(InvalidChangeException.class, () -> changes.plan(change(List.of(),
            List.of(relation(ChangeKind.REMOVED, "order", "postgres", "dborder")))));
        assertTrue(e.getMessage().contains("jedno połączenie o podpisie \"baza dborder\""), e.getMessage());
    }

    @Test
    void proposedTextCannotBreakTheDiagram() {
        for (String text : List.of("a \"b\"\n@enduml \\n", "x\" \n!include y", "<b>x</b> **y** __z__ [[http://x y]] ~ <size:30>q",
            "Map<String, List<Order>> --> //x//")) {
            ElementChange added = new ElementChange(ChangeKind.ADDED, "nowy", null, text, text, "powód", List.of());
            DrawnChange drawn = changes.draw(change(List.of(added), List.of(relation(ChangeKind.ADDED, "order", "nowy", text))));

            assertEquals(12, Pattern.compile("<path data-rel=").matcher(drawn.diagram().svg()).results().count(), text);
        }
    }

    @Test
    void savedChangeCanBeReadBack(@TempDir Path dir) {
        List<Path> files = changes.write(changes.draw(example), dir);

        assertEquals("Powiadomienia-o-zamówieniach.json", files.getFirst().getFileName().toString());
        assertEquals(example, ChangeSet.read(files.getFirst()));
        assertTrue(files.stream().allMatch(Files::isRegularFile));
    }

    private static void assertArrow(DrawnChange drawn, String text, String tag) {
        String tags = tag.equals("Relationship") ? tag : "Relationship," + tag;
        String style = Base64.getEncoder().encodeToString(tags.getBytes(StandardCharsets.UTF_8));
        assertTrue(drawn.plantUml().lines().anyMatch(l -> l.contains("-->") && l.contains(text) && l.contains("<<Relationship-" + style + ">>")),
            text + " " + tag + "\n" + drawn.plantUml());
    }

    private static ChangeSet change(List<ElementChange> elements, List<RelationChange> relations) {
        return new ChangeSet("Zmiana", elements, relations);
    }

    private static ElementChange element(ChangeKind kind, String id) {
        return new ElementChange(kind, id, null, null, null, "powód", List.of());
    }

    private static RelationChange relation(ChangeKind kind, String from, String to, String label) {
        return new RelationChange(kind, from, to, "HTTP", label, null, null, "powód", List.of());
    }
}
