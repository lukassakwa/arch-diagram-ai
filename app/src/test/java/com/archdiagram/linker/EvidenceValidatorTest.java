package com.archdiagram.linker;

import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Dowod jest poprawny, gdy plik istnieje, a wskazana linia zawiera podany fragment. */
class EvidenceValidatorTest {

    private static final Path REPO_ROOT = Path.of("src/test/resources/fixtures/microservice-kafka");

    private final EvidenceValidator validator = new EvidenceValidator(REPO_ROOT);

    @Test
    void acceptsRealFileAndLineContainingTheSnippet() {
        Evidence evidence = new Evidence("docker/docker-compose.yml", 6, "image: wurstmeister/kafka:2.12-2.5.0");

        assertTrue(validator.isValid(evidence));
    }

    @Test
    void rejectsWhenFileDoesNotExist() {
        Evidence evidence = new Evidence("docker/no-such-file.yml", 1, "cokolwiek");

        assertFalse(validator.isValid(evidence));
    }

    @Test
    void rejectsWhenLineNumberIsOutOfRange() {
        Evidence evidence = new Evidence("docker/docker-compose.yml", 9999, "cokolwiek");

        assertFalse(validator.isValid(evidence));
    }

    @Test
    void rejectsWhenLineDoesNotContainTheSnippet() {
        Evidence evidence = new Evidence("docker/docker-compose.yml", 6, "to nigdy nie bylo w tym pliku");

        assertFalse(validator.isValid(evidence));
    }
}
