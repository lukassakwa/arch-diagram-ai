package com.archdiagram.ui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GitHubUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://github.com/ewolff/microservice-kafka", " https://github.com/ewolff/microservice-kafka.git ",
        "github.com/ewolff/microservice-kafka/"})
    void acceptsUsualFormsOfTheRepositoryLink(String text) {
        assertEquals(Optional.of(new GitHubUrl("ewolff", "microservice-kafka", null)), GitHubUrl.parse(text));
    }

    @Test
    void takesCommitFromTheLink() {
        assertEquals("6fd9cc6", GitHubUrl.parse("https://github.com/ewolff/microservice-kafka/tree/6fd9cc6").orElseThrow().commit());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "https://gitlab.com/a/b", "https://github.com/ewolff", "file:///c:/x", "https://github.com/a/b/issues"})
    void rejectsOtherText(String text) {
        assertEquals(Optional.empty(), GitHubUrl.parse(text));
    }
}
