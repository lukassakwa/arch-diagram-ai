package com.archdiagram.agent;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Narzedzia agenta musza dzialac tylko wewnatrz przydzielonego katalogu i tylko do odczytu. */
class CodeReaderToolsTest {

    private static final Path ORDER_MODULE = Path.of(
        "src/test/resources/fixtures/microservice-kafka/microservice-kafka/microservice-kafka-order");

    private final CodeReaderTools tools = new CodeReaderTools(ORDER_MODULE);

    @Test
    void listFilesListsEntriesUnderTheGivenRelativeDirectory() {
        String listing = tools.listFiles(".");

        assertTrue(listing.contains("pom.xml"));
        assertTrue(listing.contains("src/"));
    }

    @Test
    void readFileReturnsRealFileContent() {
        String content = tools.readFile(
            "src/main/java/com/ewolff/microservice/order/logic/OrderService.java");

        assertTrue(content.contains("kafkaTemplate.send(\"order\""));
    }

    @Test
    void searchCodeFindsMatchingLineWithFileAndLineNumber() {
        String result = tools.searchCode("kafkaTemplate.send(\"order\"");

        assertTrue(result.contains("OrderService.java:34:"));
    }

    @Test
    void passwordsAreMaskedAndCannotBeFoundBySearching() {
        String content = tools.readFile("src/main/resources/application.properties");

        assertTrue(content.contains("11: spring.datasource.password=***"), content);
        assertTrue(tools.searchCode("dbpass").equals("(brak wynikow)"));
    }

    @Test
    void pathTraversalOutsideTheAssignedDirectoryIsRejected() {
        String result = tools.readFile("../microservice-kafka-shipping/pom.xml");

        assertTrue(result.startsWith("ERROR"));
    }

    @Test
    void readingAMissingFileReturnsAnErrorInsteadOfThrowing() {
        String result = tools.readFile("no-such-file.txt");

        assertTrue(result.startsWith("ERROR"));
    }

    @Test
    void scopeShowsOnlyAllowedPathsAndHidesServiceCode() {
        Path repo = Path.of("src/test/resources/fixtures/microservice-kafka");
        CodeReaderTools infra = new CodeReaderTools(new ReadScope(repo, List.of(repo.resolve("docker"),
            repo.resolve("microservice-kafka/pom.xml")), List.of(repo.resolve("docker/postgres"))));

        assertEquals("docker/\nmicroservice-kafka/", infra.listFiles("."));
        assertEquals("microservice-kafka/pom.xml", infra.listFiles("microservice-kafka"));
        assertTrue(infra.readFile("docker/apache/Dockerfile").startsWith("1: "));
        assertTrue(infra.readFile("docker/postgres/Dockerfile").startsWith("ERROR"));
        assertEquals("(brak wynikow)", infra.searchCode("kafkaTemplate"));
    }
}
