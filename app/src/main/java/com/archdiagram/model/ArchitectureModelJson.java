package com.archdiagram.model;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Zapis i odczyt {@link ArchitectureModel} w formie JSON. */
public final class ArchitectureModelJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
        .enable(com.fasterxml.jackson.databind.SerializationFeature.INDENT_OUTPUT)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private ArchitectureModelJson() {
    }

    public static String toJson(ArchitectureModel model) {
        try {
            return MAPPER.writeValueAsString(model);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void write(ArchitectureModel model, Path out) {
        try {
            Files.createDirectories(out.toAbsolutePath().getParent());
            Files.writeString(out, toJson(model), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ArchitectureModel fromJson(String json) {
        try {
            return MAPPER.readValue(json, ArchitectureModel.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ArchitectureModel read(Path path) {
        try {
            return MAPPER.readValue(Files.readString(path, StandardCharsets.UTF_8), ArchitectureModel.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
