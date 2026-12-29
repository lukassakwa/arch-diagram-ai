package com.archdiagram.flow;

import java.util.ArrayList;
import java.util.List;

/** Wynik sledzenia: kroki na diagramie, wywolania niepewne i wywolania poza przeplywem. */
public record TracedFlow(FlowStart start, List<TracedStep> steps, List<TracedStep> uncertain, List<OutsideCall> outside,
    List<UnrecognizedCall> unrecognized, List<String> shortened) {

    public TracedFlow(FlowStart start, List<TracedStep> steps, List<TracedStep> uncertain, List<OutsideCall> outside) {
        this(start, steps, uncertain, outside, List.of(), List.of());
    }

    public TracedFlow {
        steps = steps == null ? List.of() : List.copyOf(steps);
        uncertain = uncertain == null ? List.of() : List.copyOf(uncertain);
        outside = outside == null ? List.of() : List.copyOf(outside);
        unrecognized = unrecognized == null ? List.of() : List.copyOf(unrecognized);
        shortened = shortened == null ? List.of() : List.copyOf(shortened);
    }

    private TracedFlow with(List<TracedStep> steps, List<TracedStep> uncertain, List<OutsideCall> outside) {
        return new TracedFlow(start, steps, uncertain, outside, unrecognized, shortened);
    }

    TracedFlow confirm(TracedStep step, Certainty by) {
        TracedStep confirmed = step.withCertainty(by);
        List<TracedStep> others = uncertain.stream().filter(s -> s != step).toList();
        if (steps.isEmpty() || steps.getFirst().from().equals(step.from())) {
            return with(append(steps, confirmed), others, outside);
        }
        List<TracedStep> placed = placeIn(steps, confirmed);
        if (placed != null) {
            return with(placed, others, outside);
        }
        List<TracedStep> insideUncertain = placeIn(others, confirmed);
        return insideUncertain != null ? with(steps, insideUncertain, outside)
            : with(append(steps, confirmed), others, outside);
    }

    TracedFlow reject(TracedStep step, String reason) {
        List<OutsideCall> rejected = new ArrayList<>(outside);
        rejected.add(new OutsideCall(step.from(), step.label(), null, step.evidence(), reason));
        return with(steps, uncertain.stream().filter(s -> s != step).toList(), rejected);
    }

    private static List<TracedStep> placeIn(List<TracedStep> steps, TracedStep added) {
        for (int i = 0; i < steps.size(); i++) {
            TracedStep step = steps.get(i);
            boolean enters = step.to().equals(added.from()) && !step.from().equals(step.to());
            List<TracedStep> nested = enters ? append(step.nested(), added) : placeIn(step.nested(), added);
            if (nested != null) {
                List<TracedStep> result = new ArrayList<>(steps);
                result.set(i, step.withNested(nested));
                return result;
            }
        }
        return null;
    }

    private static List<TracedStep> append(List<TracedStep> steps, TracedStep added) {
        List<TracedStep> result = new ArrayList<>(steps);
        result.add(added);
        return result;
    }
}
