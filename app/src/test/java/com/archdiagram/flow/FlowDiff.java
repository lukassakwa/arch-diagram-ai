package com.archdiagram.flow;

import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.archdiagram.flow.ExpectedFlows.Outside;
import com.archdiagram.flow.ExpectedFlows.Start;
import com.archdiagram.flow.ExpectedFlows.Step;
import com.archdiagram.model.Evidence;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Porownuje przeplyw z wzorcem. */
final class FlowDiff {

    private final List<String> differences = new ArrayList<>();

    private FlowDiff() {
    }

    static List<String> compare(TracedFlow actual, ExpectedFlow expected) {
        FlowDiff diff = new FlowDiff();
        diff.compareStart(actual.start(), expected.start());
        diff.compareSteps("kroki", actual.steps(), expected.steps(), true, Certainty.CERTAIN);
        diff.compareSteps("niepewne", actual.uncertain(), expected.uncertain(), false, Certainty.UNCERTAIN);
        diff.compareOutside(actual.outside(), expected.outside());
        return List.copyOf(diff.differences);
    }

    private void compareStart(FlowStart actual, Start expected) {
        if (!sameStart(actual, expected)) {
            differences.add("poczatek: jest " + actual + ", oczekiwany " + expected);
        }
    }

    static boolean sameStart(FlowStart actual, Start expected) {
        return actual != null && actual.serviceId().equals(expected.serviceId()) && actual.kind() == expected.kind()
            && Objects.equals(actual.method(), expected.method())
            && Objects.equals(normalize(actual.path()), normalize(expected.path()))
            && Objects.equals(normalize(actual.externalPath()), normalize(expected.externalPath()))
            && samePlace(actual.evidence(), expected.evidence());
    }

    private void compareSteps(String where, List<TracedStep> actual, List<Step> expected, boolean ordered,
        Certainty certainty) {
        List<Step> checked = expected.stream().filter(Step::checked).toList();
        boolean[] used = new boolean[actual.size()];
        int[] positions = new int[checked.size()];
        for (int i = 0; i < checked.size(); i++) {
            positions[i] = find(actual, used, checked.get(i), certainty);
            if (positions[i] < 0) {
                differences.add(where + ": brak " + describe(checked.get(i)));
            } else {
                used[positions[i]] = true;
            }
        }
        for (int i = 0; i < actual.size(); i++) {
            TracedStep step = actual.get(i);
            if (!used[i] && !(step.kind() == StepKind.INTERNAL && step.from().equals(step.to()) && step.nested().isEmpty())) {
                differences.add(where + ": nadmiarowe " + describe(step));
            }
        }
        if (ordered) {
            compareOrder(where, checked, positions);
        }
        for (int i = 0; i < checked.size(); i++) {
            if (positions[i] >= 0) {
                Step step = checked.get(i);
                compareSteps(where + " > " + step.from() + " -> " + step.to(), actual.get(positions[i]).nested(),
                    step.nested(), true, certainty == Certainty.CERTAIN ? certainty : null);
            }
        }
    }

    private void compareOrder(String where, List<Step> expected, int[] positions) {
        for (int i = 0; i < expected.size(); i++) {
            for (int j = i + 1; j < expected.size(); j++) {
                Step first = expected.get(i);
                Step second = expected.get(j);
                boolean anyOrder = first.anyOrder() != null && first.anyOrder().equals(second.anyOrder());
                if (!anyOrder && positions[i] >= 0 && positions[j] >= 0 && positions[i] > positions[j]) {
                    differences.add(where + ": zla kolejnosc, " + describe(first) + " powinno byc przed " + describe(second));
                }
            }
        }
    }

    private static int find(List<TracedStep> actual, boolean[] used, Step expected, Certainty certainty) {
        for (int i = 0; i < actual.size(); i++) {
            if (!used[i] && matches(actual.get(i), expected, certainty)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean matches(TracedStep actual, Step expected, Certainty certainty) {
        return actual.from().equals(expected.from()) && actual.to().equals(expected.to())
            && actual.kind() == expected.kind()
            && (certainty == null || actual.certainty() == certainty)
            && (expected.label() == null || Objects.equals(normalize(actual.label()), normalize(expected.label())))
            && (actual.condition() != null) == expected.conditional()
            && evidenceMatches(actual, expected.evidence());
    }

    private static boolean evidenceMatches(TracedStep actual, List<Evidence> expected) {
        return expected.stream().anyMatch(e -> samePlace(actual.evidence(), e))
            && expected.stream().allMatch(e -> samePlace(actual.evidence(), e) || samePlace(actual.callSite(), e));
    }

    private void compareOutside(List<OutsideCall> actual, List<Outside> expected) {
        List<OutsideCall> left = new ArrayList<>(actual);
        for (Outside call : expected) {
            OutsideCall found = left.stream().filter(a -> a.serviceId().equals(call.serviceId())
                && Objects.equals(normalize(a.label()), normalize(call.label()))
                && samePlace(a.evidence(), call.evidence())).findFirst().orElse(null);
            if (found == null) {
                differences.add("poza przeplywem: brak " + call.serviceId() + " " + call.label() + " " + place(call.evidence()));
            } else {
                left.remove(found);
            }
        }
        left.forEach(a -> differences.add(
            "poza przeplywem: nadmiarowe " + a.serviceId() + " " + a.label() + " " + place(a.evidence())));
    }

    private static String normalize(String text) {
        return text == null ? null : text.replaceAll("\\{[^{}]*}", "{}").replaceAll("(?<=/)\\*(?=/|$)", "{}");
    }

    private static boolean samePlace(Evidence a, Evidence b) {
        return a != null && b != null && a.line() == b.line() && Objects.equals(a.file(), b.file());
    }

    private static String describe(Step step) {
        return step.from() + " -> " + step.to() + " " + step.kind()
            + (step.label() == null ? "" : " " + step.label())
            + (step.note() == null ? "" : " (" + step.note() + ")")
            + (step.conditional() ? " [warunkowo]" : "")
            + " " + String.join(", ", step.evidence().stream().map(FlowDiff::place).toList());
    }

    private static String describe(TracedStep step) {
        return step.from() + " -> " + step.to() + " " + step.kind() + " " + step.label()
            + (step.condition() == null ? "" : " [" + step.condition() + "]")
            + " " + step.certainty() + " " + place(step.evidence())
            + (step.callSite() == null ? "" : ", z " + place(step.callSite()));
    }

    private static String place(Evidence evidence) {
        return evidence == null ? "(bez dowodu)"
            : evidence.file().substring(evidence.file().lastIndexOf('/') + 1) + ":" + evidence.line();
    }
}
