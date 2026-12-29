package com.archdiagram.chat;

import com.archdiagram.model.Evidence;

import java.util.List;

/** Jedna pozycja listy "Ustalenia". */
public record Finding(String id, Kind kind, String text, List<Evidence> evidence, String risk) {

    public enum Kind {
        FACT,
        REQUIREMENT,
        DECISION,
        ASSUMPTION,
        QUESTION,
        GENERAL_KNOWLEDGE
    }

    public Finding {
        evidence = List.copyOf(evidence);
    }
}
