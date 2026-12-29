package com.archdiagram.change;

import com.archdiagram.model.Evidence;

import java.util.List;

/** Zmiana jednego polaczenia. */
public record RelationChange(ChangeKind kind, String from, String to, String protocol, String label,
    String newProtocol, String newLabel, String reason, List<Evidence> basedOn) {

    public RelationChange {
        basedOn = basedOn == null ? List.of() : List.copyOf(basedOn);
    }
}
