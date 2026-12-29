package com.archdiagram.chat;

import com.archdiagram.change.ChangeImpact;
import com.archdiagram.change.PlannedArchitecture;

import java.util.List;

/** Sprawdzona lista zmian, ktora czeka na zatwierdzenie. */
public record Proposal(PlannedArchitecture planned, List<ChangeImpact> impacts, String noChange, List<Finding> risks) {

    public boolean changesAnything() {
        return planned != null;
    }
}
