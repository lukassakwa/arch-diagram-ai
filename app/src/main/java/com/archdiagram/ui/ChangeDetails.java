package com.archdiagram.ui;

import com.archdiagram.change.ChangeImpact;
import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ElementChange;
import com.archdiagram.change.PlannedArchitecture;
import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.change.SequenceAfter;
import com.archdiagram.change.SequenceAfter.StepChange;
import com.archdiagram.diagram.HldDiagram;
import com.archdiagram.diagram.SequenceMessage;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Relation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Co pokazac po kliknieciu na diagramie zmiany i jak opisac propozycje. */
final class ChangeDetails {

    record Detail(String title, String explanation, List<EvidenceItem> code) {
    }

    private static final String UNCHANGED = "Bez zmian.";

    private ChangeDetails() {
    }

    static Detail forArrow(PlannedArchitecture planned, HldDiagram.Link link) {
        String name = link.from() + " → " + link.to() + ": " + link.label();
        PlannedRelation change = planned.relations().stream().filter(r -> matches(r.shown(), link)).findFirst().orElse(null);
        List<Evidence> today = planned.model().relations().stream().filter(r -> matches(r, link) && r.evidence() != null)
            .map(Relation::evidence).toList();
        return change == null ? new Detail(name, UNCHANGED, code("Dziś: " + name, today))
            : new Detail(kind(change.kind()) + ": " + name, change.reason(),
                Stream.concat(code("Dziś: " + name, today).stream(), related(change.basedOn()).stream()).toList());
    }

    static Detail forElement(PlannedArchitecture planned, String id, List<EvidenceItem> today) {
        ElementChange change = planned.elements().get(id);
        if (change == null) {
            return new Detail(id, UNCHANGED, today);
        }
        return new Detail(kind(change.kind()) + ": " + id,
            (change.description() == null ? "" : change.description() + "\n") + change.reason(),
            Stream.concat(related(change.basedOn()).stream(), today.stream()).toList());
    }

    static Detail forStep(SequenceAfter sequence, int index) {
        SequenceMessage message = sequence.diagram().messages().get(index);
        StepChange change = sequence.changes().get(message.stepId());
        String name = message.from() + " → " + message.to() + ": " + message.label();
        List<EvidenceItem> today = message.evidence() == null ? List.of() : code("Dziś: " + name, List.of(message.evidence()));
        return change == null ? new Detail(name, sequence.goneWith().contains(message.stepId())
                ? "Tego kroku nie będzie, bo znika wywołanie, które do niego prowadzi." : "Ten krok jest już dziś w kodzie.", today)
            : new Detail(name, change.reason(), Stream.concat(today.stream(), related(change.basedOn()).stream()).toList());
    }

    static List<String> warnings(SequenceAfter sequence) {
        List<String> lines = new ArrayList<>();
        sequence.unsureCallers().forEach(c -> lines.add("Z listy zmian nie wynika, czy nowe wywołanie z " + c
            + " należy właśnie do tego przepływu. Jeśli nie, wybierz inny z listy nad diagramem."));
        if (!sequence.notShown().isEmpty()) {
            lines.add("Tej części zmiany nie ma na tej sekwencji: " + sequence.notShown().stream()
                .map(n -> kind(n.kind()).toLowerCase(Locale.ROOT) + " " + n.subject()).collect(Collectors.joining("; ")) + ".");
        }
        return lines;
    }

    static List<String> lines(PlannedArchitecture planned) {
        List<String> lines = new ArrayList<>();
        planned.elements().values().forEach(e -> lines.add(kind(e.kind()) + ": " + e.id()
            + (e.role() == null ? "" : " (" + (e.role().equals("external") ? "system zewnętrzny" : e.role()) + ")")
            + (e.description() == null ? "" : " – " + e.description()) + "\n" + e.reason()));
        planned.relations().forEach(r -> lines.add(kind(r.kind()) + ": " + r.shown().from() + " → " + r.shown().to() + ": "
            + r.shown().label() + " [" + r.shown().protocol() + "]\n" + r.reason()));
        return lines;
    }

    static String text(ChangeImpact impact) {
        String flows = impact.flows().isEmpty()
            ? impact.technical() ? "nie jest krokiem żadnego przepływu, ale serwisy mogą tego potrzebować do działania" : "żaden znany przepływ"
            : impact.flows().stream().map(f -> f.start().id() + (f.certain() ? "" : " (możliwe)")).collect(Collectors.joining(", "));
        return kind(impact.kind()) + " " + impact.subject() + ": " + flows;
    }

    static String kind(ChangeKind kind) {
        return switch (kind) {
            case ADDED -> "Dodane";
            case CHANGED -> "Zmienione";
            case REMOVED -> "Usunięte";
        };
    }

    private static boolean matches(Relation r, HldDiagram.Link link) {
        return r.from().equals(link.from()) && r.to().equals(link.to()) && r.label().equals(link.label());
    }

    private static List<EvidenceItem> related(List<Evidence> evidence) {
        return evidence.stream().map(e -> new EvidenceItem("Dotyczy: " + e.snippet().strip(), e)).toList();
    }

    private static List<EvidenceItem> code(String title, List<Evidence> evidence) {
        return evidence.stream().map(e -> new EvidenceItem(title, e)).toList();
    }
}
