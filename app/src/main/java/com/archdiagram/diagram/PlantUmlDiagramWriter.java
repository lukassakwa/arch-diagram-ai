package com.archdiagram.diagram;

import com.structurizr.Workspace;
import com.structurizr.export.Diagram;
import com.structurizr.export.plantuml.StructurizrPlantUMLExporter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Eksportuje wszystkie widoki workspace'u Structurizr do plikow PlantUML ({@code .puml}), po jednym na widok (nazwa
 * pliku = klucz widoku, np. {@code containers.puml}, {@code deployment.puml}).
 */
public final class PlantUmlDiagramWriter {

    public List<Path> write(Workspace workspace, Path outDir) {
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        Collection<Diagram> diagrams = new StructurizrPlantUMLExporter().export(workspace);
        List<Path> written = new ArrayList<>();
        for (Diagram diagram : diagrams) {
            Path file = outDir.resolve(diagram.getKey() + "." + diagram.getFileExtension());
            try {
                Files.writeString(file, diagram.getDefinition(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            written.add(file);
        }
        return written;
    }
}
