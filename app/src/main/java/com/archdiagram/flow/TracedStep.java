package com.archdiagram.flow;

import com.archdiagram.model.Evidence;

import java.util.List;

/** Jeden krok przeplywu. */
public record TracedStep(String id, String from, String to, StepKind kind, String label,
    String condition, Certainty certainty, Evidence evidence, Evidence callSite,
    List<TracedStep> nested, String note) {

    public TracedStep(String id, String from, String to, StepKind kind, String label, String condition,
                      Certainty certainty, Evidence evidence, Evidence callSite, List<TracedStep> nested) {
        this(id, from, to, kind, label, condition, certainty, evidence, callSite, nested, null);
    }

    public TracedStep {
        nested = nested == null ? List.of() : List.copyOf(nested);
    }

    public TracedStep withNested(List<TracedStep> steps) {
        return new TracedStep(id, from, to, kind, label, condition, certainty, evidence, callSite, steps, note);
    }

    TracedStep withCertainty(Certainty changed) {
        return new TracedStep(id, from, to, kind, label, condition, changed, evidence, callSite,
            nested.stream().map(s -> s.withCertainty(changed)).toList(), note);
    }
}
