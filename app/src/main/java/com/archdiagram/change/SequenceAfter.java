package com.archdiagram.change;

import com.archdiagram.diagram.NamedSequenceDiagram;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.model.Evidence;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Jeden przeplyw po zmianie: dzisiejsze kroki razem z nowymi, zmienionymi i usunietymi. */
public record SequenceAfter(FlowStart start, NamedSequenceDiagram diagram, Map<String, StepChange> changes,
    Set<String> goneWith, List<String> unsureCallers, List<NotShown> notShown) {

    public record StepChange(ChangeKind kind, String reason, List<Evidence> basedOn) {
    }

    public record NotShown(ChangeKind kind, String subject) {
    }
}
