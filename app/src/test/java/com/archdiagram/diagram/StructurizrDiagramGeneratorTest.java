package com.archdiagram.diagram;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.structurizr.Workspace;
import com.structurizr.export.Diagram;
import com.structurizr.export.plantuml.StructurizrPlantUMLExporter;
import com.structurizr.model.DeploymentNode;
import com.structurizr.model.Model;
import com.structurizr.model.SoftwareSystem;
import net.sourceforge.plantuml.BlockUml;
import net.sourceforge.plantuml.SourceStringReader;
import net.sourceforge.plantuml.error.PSystemError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Diagramy Container i Deployment zawieraja oczekiwane elementy. */
class StructurizrDiagramGeneratorTest {

    private static final Path EXPECTED = Path.of("src/test/resources/expected/microservice-kafka.json");

    @Test
    void containerAndDeploymentDiagramsRenderWithoutErrors() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        Workspace workspace = new StructurizrDiagramGenerator().build(expected);
        Collection<Diagram> diagrams = new StructurizrPlantUMLExporter().export(workspace);

        Map<String, Diagram> byKey = diagrams.stream().collect(Collectors.toMap(Diagram::getKey, d -> d));
        assertEquals(3, diagrams.size(), "Oczekiwane trzy widoki: " + byKey.keySet());
        assertTrue(byKey.containsKey(StructurizrDiagramGenerator.CONTAINER_VIEW_KEY));
        assertTrue(byKey.containsKey(StructurizrDiagramGenerator.DEPLOYMENT_VIEW_KEY));
        assertTrue(byKey.containsKey(StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY));

        Diagram containerDiagram = byKey.get(StructurizrDiagramGenerator.CONTAINER_VIEW_KEY);
        List<String> elementIds = elementIds(expected);
        for (String id : elementIds) {
            assertTrue(containerDiagram.getDefinition().contains(id),
                "Diagram Container powinien zawierac element '" + id + "'");
        }

        renderWithoutErrors(containerDiagram);
        renderWithoutErrors(byKey.get(StructurizrDiagramGenerator.DEPLOYMENT_VIEW_KEY));
        renderWithoutErrors(byKey.get(StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY));
    }

    @Test
    void contextDiagramShowsOnlyThePersonAndTheSystemAsAWhole() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);
        Workspace workspace = new StructurizrDiagramGenerator().build(expected);
        Collection<Diagram> diagrams = new StructurizrPlantUMLExporter().export(workspace);
        Diagram contextDiagram = diagrams.stream()
            .filter(d -> d.getKey().equals(StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY))
            .findFirst().orElseThrow();

        assertTrue(contextDiagram.getDefinition().contains("uzytkownik"));
        for (String serviceId : List.of("order", "shipping", "invoicing", "postgres")) {
            assertFalse(contextDiagram.getDefinition().contains(serviceId),
                "Diagram Context nie powinien pokazywac wewnetrznego kontenera '" + serviceId + "'");
        }
    }

    @Test
    void actorInfraNodeBecomesPersonNotADeployedContainer() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);
        Workspace workspace = new StructurizrDiagramGenerator().build(expected);
        Model model = workspace.getModel();

        assertEquals(1, model.getPeople().size(), "uzytkownik powinien byc osoba (Person), nie kontenerem");
        assertEquals("uzytkownik", model.getPeople().iterator().next().getName());

        SoftwareSystem system = model.getSoftwareSystems().iterator().next();
        assertTrue(system.getContainers().stream().noneMatch(c -> "uzytkownik".equals(c.getName())),
            "uzytkownik nie powinien byc kontenerem w systemie");

        DeploymentNode host = model.getDeploymentNodeWithName("Docker Host");
        assertTrue(host.getContainerInstances().stream()
                .noneMatch(ci -> "uzytkownik".equals(ci.getContainer().getName())),
            "uzytkownik nie powinien byc 'wdrozony' w Docker Host na diagramie Deployment");
    }

    @Test
    void writerSavesOnePumlFilePerView(@TempDir Path tempDir) throws IOException {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);
        Workspace workspace = new StructurizrDiagramGenerator().build(expected);

        List<Path> written = new PlantUmlDiagramWriter().write(workspace, tempDir);

        assertEquals(3, written.size());
        Path containerFile = tempDir.resolve(StructurizrDiagramGenerator.CONTAINER_VIEW_KEY + ".puml");
        Path deploymentFile = tempDir.resolve(StructurizrDiagramGenerator.DEPLOYMENT_VIEW_KEY + ".puml");
        Path contextFile = tempDir.resolve(StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY + ".puml");
        assertTrue(Files.exists(containerFile));
        assertTrue(Files.exists(deploymentFile));
        assertTrue(Files.exists(contextFile));
        assertTrue(Files.readString(containerFile).contains("@startuml"));
    }

    private static List<String> elementIds(ArchitectureModel model) {
        return java.util.stream.Stream.concat(
                model.services().stream().map(com.archdiagram.model.ServiceContract::serviceId),
                model.infra().stream().map(com.archdiagram.model.InfraNode::id))
            .toList();
    }

    private static void renderWithoutErrors(Diagram diagram) {
        String definition = diagram.getDefinition();
        assertTrue(definition.strip().startsWith("@startuml"), "Brak naglowka @startuml: " + diagram.getKey());
        assertTrue(definition.strip().endsWith("@enduml"), "Brak stopki @enduml: " + diagram.getKey());

        try {
            SourceStringReader reader = new SourceStringReader(definition);
            for (BlockUml block : reader.getBlocks()) {
                assertFalse(block.getDiagram() instanceof PSystemError,
                    "Diagram '" + diagram.getKey() + "' nie otwiera sie bez bledow:\n" + definition);
            }

            ByteArrayOutputStream image = new ByteArrayOutputStream();
            reader.generateImage(image);
            assertTrue(image.size() > 0, "Wygenerowany obraz diagramu '" + diagram.getKey() + "' jest pusty");
        } catch (IOException e) {
            throw new RuntimeException("Renderowanie diagramu '" + diagram.getKey() + "' sie nie powiodlo", e);
        }
    }
}
