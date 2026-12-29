package com.archdiagram.ui;

import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.diagram.SequenceMessage;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.flow.OutsideCall;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.flow.UnrecognizedCall;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** Dowody i podpisy dla zakladki z przeplywem. */
final class FlowEvidence {

    private FlowEvidence() {
    }

    static List<EvidenceItem> forArrow(DrawnFlow drawn, int index) {
        SequenceMessage message = drawn.diagram().messages().get(index);
        TracedStep step = Stream.of(drawn.flow().steps(), drawn.flow().uncertain()).flatMap(FlowEvidence::flatten)
            .filter(s -> s.id().equals(message.stepId())).findFirst().orElseThrow();
        return forStep(drawn, step, message.from() + " → " + message.to() + ": " + message.label());
    }

    static int arrowOf(DrawnFlow drawn, String stepId) {
        return drawn.diagram().messages().stream().map(SequenceMessage::stepId).toList().indexOf(stepId);
    }

    static List<EvidenceItem> forUncertain(DrawnFlow drawn, TracedStep step) {
        return forStep(drawn, step, title(drawn, step));
    }

    static List<EvidenceItem> forOutside(OutsideCall call) {
        return List.of(new EvidenceItem(title(call), call.evidence()));
    }

    static String title(DrawnFlow drawn, TracedStep step) {
        String description = drawn.descriptions().get(step.id());
        return step.from() + " → " + step.to() + ": " + (description == null ? step.label() : description + " (" + step.label() + ")")
            + (step.condition() == null ? "" : ", gdy: " + step.condition())
            + (step.note() == null ? "" : " – " + step.note());
    }

    static String title(OutsideCall call) {
        return call.serviceId() + ": " + call.label() + " – " + (OutsideCall.BY_ARCHITECT.equals(call.reason()) ? "podane przez architekta: nie należy do przepływu"
            : call.reason() != null ? "odrzucone przez agenta: " + call.reason()
            : call.startedBy() == null ? "nieużywana metoda klienta" : "należy do: " + call.startedBy());
    }

    static String title(UnrecognizedCall call) {
        return call.serviceId() + ": " + call.label() + (call.condition() == null ? "" : ", gdy: " + call.condition());
    }

    static List<EvidenceItem> forUnrecognized(UnrecognizedCall call) {
        return List.of(new EvidenceItem(title(call), call.evidence()));
    }

    private static List<EvidenceItem> forStep(DrawnFlow drawn, TracedStep step, String title) {
        List<EvidenceItem> items = new ArrayList<>(List.of(new EvidenceItem(title, step.evidence())));
        if (step.callSite() != null && !step.callSite().equals(step.evidence())) {
            items.add(new EvidenceItem("Skąd: " + step.callSite().snippet().strip(), step.callSite()));
        }
        CheckAnswer check = drawn.checks().get(step.id());
        if (check != null) {
            check.evidence().forEach(e -> items.add(new EvidenceItem("Dowód agenta: " + e.snippet().strip(), e)));
        }
        return items;
    }

    private static Stream<TracedStep> flatten(List<TracedStep> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }
}
