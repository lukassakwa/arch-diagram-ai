package com.archdiagram.change;

import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.TracedStep;

import java.util.List;

/** Dzisiejsze przeplywy, ktorych dotyczy jedna pozycja z listy zmian. */
public record ChangeImpact(ChangeKind kind, String subject, List<AffectedFlow> flows, boolean technical) {

    public record AffectedFlow(FlowStart start, boolean certain, TracedStep step) {
    }
}
