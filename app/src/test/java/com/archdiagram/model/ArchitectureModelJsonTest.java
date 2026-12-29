package com.archdiagram.model;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Model zapisuje sie i wczytuje z JSON bez utraty danych. */
class ArchitectureModelJsonTest {

    private static final Path EXPECTED = Path.of("src/test/resources/expected/microservice-kafka.json");

    @Test
    void roundTripPreservesAllFields() {
        Evidence evidence = new Evidence("Foo.java", 42, "someCode();");
        ArchitectureModel model = new ArchitectureModel(
            "demo-system",
            List.of(new ServiceContract("demo", "opis", List.of(new Endpoint("GET", "/", evidence)),
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of("nierozstrzygniete"))),
            List.of(new InfraNode("broker", "broker", "kafka", evidence)),
            List.of(new Relation("demo", "broker", "Kafka", "topik demo", evidence)),
            List.of("ostrzezenie"));

        String json = ArchitectureModelJson.toJson(model);
        ArchitectureModel roundTripped = ArchitectureModelJson.fromJson(json);

        assertEquals(model, roundTripped);
    }

    @Test
    void expectedFixtureHas8ElementsAnd11Relations() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        int elementCount = expected.services().size() + expected.infra().size();
        assertEquals(8, elementCount, "projekt testowy ma miec 8 elementow");
        assertEquals(11, expected.relations().size(), "projekt testowy ma miec 11 polaczen");

        expected.relations().forEach(r -> {
            assertTrue(r.evidence() != null && r.evidence().line() > 0,
                "Relacja " + r.from() + " -> " + r.to() + " musi miec dowod");
        });
    }
}
