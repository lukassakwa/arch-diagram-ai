package com.archdiagram.change;

import com.archdiagram.diagram.ChangeDiagramGenerator;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.linker.EvidenceValidator;
import com.archdiagram.model.ArchitectureModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;

/** Wspolne wejscie do zmiany architektury dla CLI i okna: sprawdzenie listy zmian, diagram i zapis. */
public final class ChangeService {

    private final ChangePlanner planner;
    private final ImpactFinder impacts;
    private final SequencePlanner sequences;

    public ChangeService(ArchitectureModel model, Path repoDir, List<FlowStart> starts, FlowTracer tracer,
                         Function<FlowStart, TracedFlow> today) {
        this.planner = new ChangePlanner(model, new EvidenceValidator(repoDir));
        this.impacts = new ImpactFinder(model, starts, tracer);
        this.sequences = new SequencePlanner(model, starts, tracer, today);
    }

    public DrawnChange draw(ChangeSet change) {
        return draw(plan(change));
    }

    public DrawnChange draw(PlannedArchitecture planned) {
        return new ChangeDiagramGenerator().draw(planned);
    }

    public PlannedArchitecture plan(ChangeSet change) {
        return planner.plan(change);
    }

    public List<ChangeImpact> impacts(PlannedArchitecture planned) {
        return impacts.find(planned);
    }

    public ChangeImpact usersOf(String element) {
        return impacts.usersOf(element);
    }

    public List<SequenceAfter> sequences(PlannedArchitecture planned) {
        return sequences.plan(planned);
    }

    public Path write(PlannedArchitecture planned, SequenceAfter sequence, Path dir) {
        Path file = dir.resolve(fileName(planned.change()) + "-sekwencja.mmd");
        try {
            Files.createDirectories(dir);
            Files.writeString(file, sequence.diagram().mermaidText(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return file;
    }

    public List<Path> write(DrawnChange drawn, Path dir) {
        ChangeSet change = drawn.planned().change();
        String name = fileName(change);
        Path json = dir.resolve(name + ".json");
        Path plantUml = dir.resolve(name + ".puml");
        Path svg = dir.resolve(name + ".svg");
        change.write(json);
        try {
            Files.writeString(plantUml, drawn.plantUml(), StandardCharsets.UTF_8);
            Files.writeString(svg, drawn.diagram().svg(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.of(json, plantUml, svg);
    }

    private static String fileName(ChangeSet change) {
        String name = change.title().replaceAll("[^\\p{L}\\p{N}_]+", "-").replaceAll("^-+|-+$", "");
        return name.isEmpty() ? "zmiana" : name.substring(0, Math.min(60, name.length()));
    }
}
