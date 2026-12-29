package com.archdiagram.change;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Relation;

import java.util.List;
import java.util.Map;

/** Architektura po zmianie, razem z tym, co znika, zeby jeden diagram pokazal cala zmiane. */
public record PlannedArchitecture(ChangeSet change, ArchitectureModel model, Map<String, ElementChange> elements,
    List<PlannedRelation> relations, List<String> warnings) {

    public record PlannedRelation(ChangeKind kind, Relation before, Relation after, String reason,
        List<Evidence> basedOn) {

        public Relation shown() {
            return switch (kind) {
                case ADDED -> after;
                case REMOVED -> before;
                case CHANGED -> new Relation(before.from(), before.to(), arrow(before.protocol(), after.protocol()),
                    arrow(before.label(), after.label()), before.evidence());
            };
        }

        private static String arrow(String before, String after) {
            return before.equals(after) ? before : before + " → " + after;
        }
    }
}
