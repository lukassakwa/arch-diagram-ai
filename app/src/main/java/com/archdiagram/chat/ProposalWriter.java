package com.archdiagram.chat;

import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ChangeService;
import com.archdiagram.change.ChangeSet;
import com.archdiagram.change.ElementChange;
import com.archdiagram.change.InvalidChangeException;
import com.archdiagram.change.PlannedArchitecture;
import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.change.RelationChange;
import com.archdiagram.chat.ProposalAgent.Draft;
import com.archdiagram.chat.ProposalAgent.ElementDraft;
import com.archdiagram.chat.ProposalAgent.RelationDraft;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Ustalenia -> sprawdzona lista zmian. */
final class ProposalWriter {

    static final int MAX_ATTEMPTS = 3;
    private static final Pattern NOTE = Pattern.compile("\\bU\\d+\\b");

    private final ArchitectureModel model;
    private final ChangeService changes;
    private final FactBook facts;
    private final ProposalAgent agent;

    ProposalWriter(ArchitectureModel model, ChangeService changes, FactBook facts, ProposalAgent agent) {
        this.model = model;
        this.changes = changes;
        this.facts = facts;
        this.agent = agent;
    }

    Proposal write(String system, String known, Map<String, Finding> notes, String findings, String recommendation) {
        List<Finding> risks = notes.values().stream().filter(n -> !n.risk().isEmpty()).toList();
        List<String> problems = List.of();
        String corrections = "";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Draft draft = agent.propose(system, known, findings, recommendation, corrections);
            if (draft == null) {
                throw new IllegalStateException("pusta odpowiedź modelu");
            }
            boolean empty = orEmpty(draft.elements()).isEmpty() && orEmpty(draft.relations()).isEmpty();
            String noChange = facts.withPlaces(text(draft.noChange()));
            if (empty && !noChange.isEmpty()) {
                return new Proposal(null, List.of(), noChange, risks);
            }
            problems = new ArrayList<>();
            if (!noChange.isEmpty()) {
                problems.add("Jest i lista zmian, i noChange. Zostaw tylko jedno z nich.");
            }
            ChangeSet change = changeSet(draft, notes, problems);
            try {
                PlannedArchitecture planned = changes.plan(change);
                problems.addAll(unchangedOwners(planned));
                if (problems.isEmpty()) {
                    return new Proposal(planned, changes.impacts(planned), "", risks);
                }
            } catch (InvalidChangeException e) {
                problems.addAll(e.problems());
            }
            corrections = "TWOJA POPRZEDNIA LISTA ZOSTALA ODRZUCONA:\n" + draft
                + "\nPopraw te problemy i zwroc cala liste jeszcze raz:\n- " + String.join("\n- ", problems);
        }
        throw new InvalidChangeException(problems);
    }

    private ChangeSet changeSet(Draft draft, Map<String, Finding> notes, List<String> problems) {
        List<ElementChange> elements = new ArrayList<>();
        for (ElementDraft e : orEmpty(draft.elements())) {
            Basis basis = basis("Element \"" + e.id() + "\"", e.basis(), notes, problems);
            elements.add(new ElementChange(e.kind(), text(e.id()), orNull(e.role()), orNull(e.technology()),
                orNull(facts.withPlaces(text(e.description()))), basis.explain(facts.withPlaces(text(e.reason()))), basis.evidence()));
        }
        Set<String> brokers = Stream.concat(
            model.infra().stream().filter(n -> Roles.BROKER.equalsIgnoreCase(n.role())).map(n -> n.id()),
            elements.stream().filter(e -> Roles.BROKER.equalsIgnoreCase(e.role())).map(ElementChange::id)).collect(Collectors.toSet());
        Set<String> databases = Stream.concat(
            model.infra().stream().filter(n -> Roles.DATABASE.equalsIgnoreCase(n.role())).map(n -> n.id()),
            elements.stream().filter(e -> Roles.DATABASE.equalsIgnoreCase(e.role())).map(ElementChange::id)).collect(Collectors.toSet());
        List<RelationChange> relations = new ArrayList<>();
        for (RelationDraft r : orEmpty(draft.relations())) {
            Basis basis = basis("Połączenie " + r.from() + " → " + r.to(), r.basis(), notes, problems);
            String label = text(r.label());
            if (r.kind() == ChangeKind.ADDED && !label.isEmpty() && (brokers.contains(text(r.from())) || brokers.contains(text(r.to())))) {
                label = topic(label);
            }
            if (r.kind() == ChangeKind.ADDED && label.isEmpty() && databases.contains(text(r.to()))) {
                label = "baza " + text(r.to());
            }
            relations.add(new RelationChange(r.kind(), text(r.from()), text(r.to()), orNull(r.protocol()), orNull(label),
                orNull(r.newProtocol()), orNull(r.newLabel()), basis.explain(facts.withPlaces(text(r.reason()))), basis.evidence()));
        }
        return new ChangeSet(text(draft.title()), elements, relations);
    }

    private record Basis(List<Finding> notes, List<Evidence> evidence) {

        String explain(String reason) {
            return reason.isEmpty() ? reason : Stream.concat(Stream.of(reason), notes.stream().map(n -> switch (n.kind()) {
                case REQUIREMENT -> "Wymaganie: ";
                case DECISION -> "Decyzja architekta: ";
                case ASSUMPTION -> "Założenie systemu: ";
                case GENERAL_KNOWLEDGE -> "Wiedza ogólna, nie z kodu: ";
                case FACT, QUESTION -> "";
            } + n.text() + (n.risk().isEmpty() ? "" : " Ryzyko: " + n.risk()))).collect(Collectors.joining(" "));
        }
    }

    private Basis basis(String name, List<String> ids, Map<String, Finding> notes, List<String> problems) {
        String all = String.join(" ", orEmpty(ids));
        List<String> noteIds = NOTE.matcher(all).results().map(MatchResult::group).distinct().toList();
        List<String> factIds = FactBook.references(all);
        Stream.concat(noteIds.stream().filter(id -> !notes.containsKey(id)), factIds.stream().filter(id -> facts.get(id) == null))
            .forEach(id -> problems.add(name + ": nie ma ustalenia ani faktu " + id + "."));
        List<Finding> found = noteIds.stream().map(notes::get).filter(Objects::nonNull).toList();
        List<Evidence> evidence = FactBook.withoutRepeats(Stream.concat(found.stream().map(Finding::evidence),
            factIds.stream().map(facts::get).filter(Objects::nonNull).map(FactBook.Fact::evidence))
            .flatMap(List::stream));
        if (noteIds.isEmpty() && factIds.isEmpty()) {
            problems.add(name + ": puste basis; podaj numery ustaleń (U) albo faktów (F), z których to wynika.");
        }
        return new Basis(found, evidence);
    }

    private List<String> unchangedOwners(PlannedArchitecture planned) {
        Set<String> services = model.services().stream().filter(s -> !Roles.isSupport(s.role()))
            .map(ServiceContract::serviceId).collect(Collectors.toSet());
        Set<String> brokers = planned.model().infra().stream().filter(n -> Roles.BROKER.equalsIgnoreCase(n.role()))
            .map(n -> n.id()).collect(Collectors.toSet());
        Set<String> problems = new LinkedHashSet<>();
        for (PlannedRelation r : planned.relations()) {
            Relation shown = r.shown();
            String owner = brokers.contains(shown.from()) ? shown.to() : shown.from();
            if (services.contains(owner) && !planned.elements().containsKey(owner)) {
                problems.add("Połączenie " + shown.from() + " → " + shown.to() + " (" + shown.label() + ") jest "
                    + (r.kind() == ChangeKind.ADDED ? "dodawane" : r.kind() == ChangeKind.REMOVED ? "usuwane" : "zmieniane")
                    + ", więc zmienia się też serwis \"" + owner + "\". Dodaj go jako CHANGED z opisem, co się w nim zmienia, "
                    + "albo popraw połączenie.");
            }
        }
        return List.copyOf(problems);
    }

    private static String topic(String label) {
        return "topik " + label.replaceFirst("(?i)^(topik|topic)\\s+", "");
    }

    private static String text(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static String orNull(String text) {
        String clean = text(text);
        return clean.isEmpty() ? null : clean;
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
    }
}
