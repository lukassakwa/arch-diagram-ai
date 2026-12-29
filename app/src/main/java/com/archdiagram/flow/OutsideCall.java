package com.archdiagram.flow;

import com.archdiagram.model.Evidence;

/** Wywolanie albo odbior topiku w serwisie z diagramu, ktore nalezy do innego przeplywu. */
public record OutsideCall(String serviceId, String label, String startedBy, Evidence evidence, String reason) {

    public static final String BY_ARCHITECT = "podane przez architekta";

    public OutsideCall(String serviceId, String label, String startedBy, Evidence evidence) {
        this(serviceId, label, startedBy, evidence, null);
    }
}
