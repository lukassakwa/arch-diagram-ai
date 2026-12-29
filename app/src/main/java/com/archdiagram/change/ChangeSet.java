package com.archdiagram.change;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Model zmiany: jedyne zrodlo diagramu po zmianie, zamiast calej historii czatu. */
public record ChangeSet(String title, List<ElementChange> elements, List<RelationChange> relations) {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    public ChangeSet {
        elements = elements == null ? List.of() : List.copyOf(elements);
        relations = relations == null ? List.of() : List.copyOf(relations);
    }

    public static ChangeSet read(Path file) {
        try {
            return JSON.readValue(Files.readString(file, StandardCharsets.UTF_8), ChangeSet.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void write(Path file) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, JSON.writeValueAsString(this), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
