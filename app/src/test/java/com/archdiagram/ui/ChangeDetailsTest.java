package com.archdiagram.ui;

import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ChangeService;
import com.archdiagram.change.ChangeSet;
import com.archdiagram.change.SequenceAfter;
import com.archdiagram.change.SequenceAfter.NotShown;
import com.archdiagram.change.SequenceAfter.StepChange;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.diagram.NamedSequenceDiagram;
import com.archdiagram.diagram.SequenceMessage;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import com.archdiagram.ui.ChangeDetails.Detail;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChangeDetailsTest {

    private final DrawnChange drawn = new ChangeService(
        ArchitectureModelJson.read(Path.of("src/test/resources/expected/microservice-kafka.json")),
        Path.of("src/test/resources/fixtures/microservice-kafka"), List.of(), null, null)
        .draw(ChangeSet.read(Path.of("src/test/resources/changes/microservice-kafka.json")));

    private Detail arrow(String from, String to) {
        return ChangeDetails.forArrow(drawn.planned(), drawn.diagram().links().stream()
            .filter(l -> l.from().equals(from) && l.to().equals(to)).findFirst().orElseThrow());
    }

    @Test
    void newArrowShowsTheReasonAndHasNoCode() {
        assertEquals(new Detail("Dodane: kafka → notification: topik order", "Zdarzenie o zamówieniu już istnieje.", List.of()),
            arrow("kafka", "notification"));
    }

    @Test
    void changedRemovedAndUnchangedArrowsShowTodaysCode() {
        Detail changed = arrow("order", "postgres");
        assertTrue(changed.title().startsWith("Zmienione: ") && changed.code().getLast().title().startsWith("Dotyczy: "), changed.toString());
        assertEquals("Usunięto element zookeeper.", arrow("kafka", "zookeeper").explanation());
        assertFalse(arrow("kafka", "zookeeper").code().isEmpty());
        assertEquals("Bez zmian.", arrow("apache", "order").explanation());
    }

    @Test
    void everyArrowHasAnExplanation() {
        drawn.diagram().links().forEach(l -> assertFalse(ChangeDetails.forArrow(drawn.planned(), l).explanation().isBlank(), l.toString()));
        assertEquals(5 + drawn.planned().relations().size(), ChangeDetails.lines(drawn.planned()).size());
    }

    @Test
    void elementsShowWhatChanges() {
        assertEquals("Dostawca poczty.\nArchitekt nie chce utrzymywać własnego serwera poczty.",
            ChangeDetails.forElement(drawn.planned(), "poczta", List.of()).explanation());
        assertEquals("Bez zmian.", ChangeDetails.forElement(drawn.planned(), "shipping", List.of()).explanation());
    }

    @Test
    void stepsOfTheNewSequenceSayWhereTheyComeFrom() {
        Evidence proof = new Evidence("A.java", 1, "call();");
        SequenceAfter sequence = new SequenceAfter(null, new NamedSequenceDiagram("k", "t", "", List.of(
            new SequenceMessage("a", "b", "nowe: GET /x", null, "z1"), new SequenceMessage("a", "c", "usunięte: GET /y", proof, "1"),
            new SequenceMessage("c", "c", "zapis", proof, "1.1"), new SequenceMessage("a", "a", "sprawdzenie", proof, "2"))),
            Map.of("z1", new StepChange(ChangeKind.ADDED, "bo tak", List.of()), "1", new StepChange(ChangeKind.REMOVED, "zbędne", List.of())),
            Set.of("1.1"), List.of("a"), List.of(new NotShown(ChangeKind.CHANGED, "d")));

        assertEquals(new Detail("a → b: nowe: GET /x", "bo tak", List.of()), ChangeDetails.forStep(sequence, 0));
        assertEquals("zbędne", ChangeDetails.forStep(sequence, 1).explanation());
        assertTrue(ChangeDetails.forStep(sequence, 2).explanation().startsWith("Tego kroku nie będzie"));
        assertEquals(proof, ChangeDetails.forStep(sequence, 3).code().getFirst().evidence());
        assertTrue(ChangeDetails.warnings(sequence).getLast().contains("zmienione d"));
    }
}
