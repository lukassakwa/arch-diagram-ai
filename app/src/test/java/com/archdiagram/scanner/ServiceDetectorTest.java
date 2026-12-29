package com.archdiagram.scanner;

import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.DockerComposeParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wykrywanie serwisow po pom.xml ze Spring Boot i sekcji build w docker-compose. */
class ServiceDetectorTest {

    private static final Path REPO_ROOT = Path.of("src/test/resources/fixtures/microservice-kafka");
    private static final Path COMPOSE_FILE = REPO_ROOT.resolve("docker/docker-compose.yml");

    private final ServiceDetector detector = new ServiceDetector();

    @Test
    void detectsExactlyTheThreeSpringBootModules() {
        ComposeFile compose = new DockerComposeParser().parse(COMPOSE_FILE);

        List<DetectedService> services = detector.detect(REPO_ROOT, COMPOSE_FILE, compose);

        List<String> ids = services.stream().map(DetectedService::serviceId).sorted().toList();
        assertEquals(List.of("invoicing", "order", "shipping"), ids);
    }

    @Test
    void apacheAndPostgresAreNotDetectedAsServices() {
        ComposeFile compose = new DockerComposeParser().parse(COMPOSE_FILE);

        List<DetectedService> services = detector.detect(REPO_ROOT, COMPOSE_FILE, compose);

        assertTrue(services.stream().noneMatch(s -> s.serviceId().equals("apache")));
        assertTrue(services.stream().noneMatch(s -> s.serviceId().equals("postgres")));
    }

    @Test
    void detectedServiceCarriesEvidenceFromBothComposeAndPom() {
        ComposeFile compose = new DockerComposeParser().parse(COMPOSE_FILE);

        DetectedService order = detector.detect(REPO_ROOT, COMPOSE_FILE, compose).stream()
            .filter(s -> s.serviceId().equals("order"))
            .findFirst()
            .orElseThrow();

        assertTrue(order.composeEvidence().file().endsWith("docker/docker-compose.yml"));
        assertTrue(order.pomEvidence().file().endsWith("microservice-kafka-order/pom.xml"));
        assertTrue(order.pomEvidence().snippet().contains("spring-boot-starter"));
    }
}
