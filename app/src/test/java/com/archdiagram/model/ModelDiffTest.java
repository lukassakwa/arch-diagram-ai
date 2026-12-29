package com.archdiagram.model;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Porownanie modelu z oczekiwanym wynikiem. */
class ModelDiffTest {

    private static final Path EXPECTED = Path.of("src/test/resources/expected/microservice-kafka.json");

    @Test
    void identicalModelHasNoDifferences() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        ModelDiff diff = ModelDiff.compare(expected, expected);

        assertTrue(diff.isEmpty(), diff.format());
    }

    @Test
    void reportsMissingAndExtraRelationsAndElements() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        List<InfraNode> actualInfra = new ArrayList<>(expected.infra());
        actualInfra.removeIf(n -> n.id().equals("zookeeper"));

        List<Relation> actualRelations = new ArrayList<>(expected.relations());
        actualRelations.removeIf(r -> r.from().equals("kafka") && r.to().equals("zookeeper"));
        actualRelations.add(new Relation("order", "invoicing", "HTTP", "zmyslone polaczenie",
            new Evidence("brak.java", 1, "brak")));

        ArchitectureModel actual = new ArchitectureModel(expected.system(), expected.services(),
            actualInfra, actualRelations, List.of());

        ModelDiff diff = ModelDiff.compare(actual, expected);

        assertEquals(List.of("zookeeper"), diff.missingElements());
        assertEquals(List.of(), diff.extraElements());
        assertEquals(List.of(new ModelDiff.Pair("kafka", "zookeeper")), diff.missingRelations());
        assertEquals(List.of(new ModelDiff.Pair("order", "invoicing")), diff.extraRelations());

        String report = diff.format();
        assertTrue(report.contains("zookeeper"));
        assertTrue(report.contains("kafka -> zookeeper"));
        assertTrue(report.contains("order -> invoicing"));
    }
}
