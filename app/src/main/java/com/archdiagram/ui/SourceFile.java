package com.archdiagram.ui;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Czyta plik wskazany przez dowod, ale tylko z wnetrza sklonowanego repozytorium. */
final class SourceFile {

    private SourceFile() {
    }

    static List<String> read(Path repoDir, String relativePath) throws IOException {
        Path file = repoDir.resolve(relativePath).toRealPath();
        if (!file.startsWith(repoDir.toRealPath())) {
            throw new IOException("Plik spoza repozytorium: " + relativePath);
        }
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().toList();
    }
}
