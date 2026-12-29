package com.archdiagram.diagram;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Zapisuje kazdy {@link NamedSequenceDiagram} do osobnego pliku {@code <key>-sequence.mmd}. */
public final class MermaidDiagramWriter {

    public List<Path> write(List<NamedSequenceDiagram> diagrams, Path outDir) {
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<Path> written = new ArrayList<>();
        for (NamedSequenceDiagram diagram : diagrams) {
            Path file = outDir.resolve(diagram.key() + "-sequence.mmd");
            try {
                Files.writeString(file, diagram.mermaidText(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            written.add(file);
        }
        return written;
    }
}
