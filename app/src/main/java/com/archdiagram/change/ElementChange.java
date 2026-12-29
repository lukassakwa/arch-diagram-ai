package com.archdiagram.change;

import com.archdiagram.model.Evidence;

import java.util.List;

public record ElementChange(ChangeKind kind, String id, String role, String technology, String description,
    String reason, List<Evidence> basedOn) {

    public ElementChange {
        basedOn = basedOn == null ? List.of() : List.copyOf(basedOn);
    }
}
