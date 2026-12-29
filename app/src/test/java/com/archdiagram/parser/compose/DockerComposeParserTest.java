package com.archdiagram.parser.compose;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Parser docker-compose. */
class DockerComposeParserTest {

    private static final Path FIXTURE = Path.of(
        "src/test/resources/fixtures/microservice-kafka/docker/docker-compose.yml");

    private final DockerComposeParser parser = new DockerComposeParser();

    @Test
    void parsesAllSevenServices() {
        ComposeFile compose = parser.parse(FIXTURE);

        assertEquals(7, compose.services().size());
        List<String> names = compose.services().stream().map(ComposeService::name).toList();
        assertEquals(List.of("zookeeper", "kafka", "apache", "postgres", "order", "shipping", "invoicing"), names);
    }

    @Test
    void imageBasedServiceHasNoBuildContext() {
        ComposeService kafka = parser.parse(FIXTURE).service("kafka");

        assertEquals("wurstmeister/kafka:2.12-2.5.0", kafka.image());
        assertNull(kafka.buildContext());
        assertEquals(List.of("zookeeper"), kafka.links());
        assertEquals(5, kafka.evidence().line());
    }

    @Test
    void environmentVariablesHaveLineLevelEvidence() {
        ComposeService kafka = parser.parse(FIXTURE).service("kafka");

        Optional<EnvVar> zookeeperConnect = kafka.environment().stream()
            .filter(e -> e.key().equals("KAFKA_ZOOKEEPER_CONNECT"))
            .findFirst();
        assertTrue(zookeeperConnect.isPresent());
        assertEquals("zookeeper:2181", zookeeperConnect.get().value());
        assertEquals(12, zookeeperConnect.get().evidence().line());
    }

    @Test
    void buildBasedServiceHasRelativeContextAndNoImage() {
        ComposeService order = parser.parse(FIXTURE).service("order");

        assertNull(order.image());
        assertEquals("../microservice-kafka/microservice-kafka-order", order.buildContext());
        assertEquals(List.of("kafka", "postgres"), order.links());
    }

    @Test
    void apacheExposesPortWithEvidence() {
        ComposeService apache = parser.parse(FIXTURE).service("apache");

        assertEquals(1, apache.ports().size());
        PortMapping port = apache.ports().get(0);
        assertEquals("8080", port.hostPort());
        assertEquals("80", port.containerPort());
        assertEquals(21, port.evidence().line());
    }
}
