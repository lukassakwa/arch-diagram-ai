package com.archdiagram.diagram;

import com.archdiagram.model.Evidence;

/** Jedna strzalka diagramu sekwencji razem z dowodem, z ktorego wynika. */
public record SequenceMessage(String from, String to, String label, Evidence evidence, String stepId) {

    public SequenceMessage(String from, String to, String label, Evidence evidence) {
        this(from, to, label, evidence, null);
    }
}
