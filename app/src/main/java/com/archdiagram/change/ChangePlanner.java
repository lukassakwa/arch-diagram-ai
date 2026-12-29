package com.archdiagram.change;

import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.diagram.PlainText;
import com.archdiagram.linker.EvidenceValidator;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Sprawdza liste zmian z modelem i nanosi ja na niego. */
public final class ChangePlanner {

    private static final Pattern ID = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]{0,59}");

    private final ArchitectureModel model;
    private final EvidenceValidator evidence;
    private final Map<String, String> roles = new LinkedHashMap<>();

    public ChangePlanner(ArchitectureModel model, EvidenceValidator evidence) {
        this.model = model;
        this.evidence = evidence;
        model.services().forEach(s -> roles.put(s.serviceId(), Objects.requireNonNullElse(s.role(), "")));
        model.infra().forEach(n -> roles.put(n.id(), Objects.requireNonNullElse(n.role(), "")));
    }

    public PlannedArchitecture plan(ChangeSet change) {
        List<String> problems = new ArrayList<>();
        if (blank(change.title())) {
            problems.add("Zmiana nie ma tytułu.");
        }
        if (change.elements().isEmpty() && change.relations().isEmpty()) {
            problems.add("Lista zmian jest pusta.");
        }
        Map<String, ElementChange> elements = checkElements(change, problems);
        List<PlannedRelation> relations = checkRelations(change, elements, problems);
        if (!problems.isEmpty()) {
            throw new InvalidChangeException(problems);
        }
        relations.addAll(removedWithTheirElement(elements, relations));
        ArchitectureModel planned = merge(elements, relations);
        return new PlannedArchitecture(change, planned, elements, List.copyOf(relations),
            warnings(elements, relations, planned));
    }

    private Map<String, ElementChange> checkElements(ChangeSet change, List<String> problems) {
        Map<String, ElementChange> elements = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        roles.keySet().forEach(id -> names.put(simplified(id), id));
        for (ElementChange e : change.elements()) {
            String name = "Element \"" + e.id() + "\"";
            if (e.kind() == null || blank(e.id())) {
                problems.add(name + ": brakuje rodzaju zmiany albo nazwy.");
                continue;
            }
            checkReason(name, e.reason(), e.basedOn(), problems);
            if (elements.containsKey(e.id())) {
                problems.add(name + " jest na liście więcej niż raz.");
                continue;
            }
            if (e.kind() == ChangeKind.ADDED) {
                String taken = names.putIfAbsent(simplified(e.id()), e.id());
                if (!ID.matcher(e.id()).matches()) {
                    problems.add(name + ": nazwa może mieć do 60 znaków: litery, cyfry, spacje, kropki i myślniki.");
                } else if (taken != null) {
                    problems.add(name + " nie może być dodany, bo jest już element \"" + taken + "\".");
                }
                if (!blank(e.role()) && !Roles.isKnown(e.role())) {
                    problems.add(name + ": nieznana rola \"" + e.role() + "\". Są: " + String.join(", ", Roles.all())
                        + "; mikroserwis nie ma roli.");
                }
            } else if (!roles.containsKey(e.id())) {
                problems.add(name + " nie istnieje w modelu. Są: " + String.join(", ", roles.keySet()) + ".");
                continue;
            } else if (e.kind() == ChangeKind.CHANGED && blank(e.description())) {
                problems.add(name + ": brakuje opisu, co się zmienia.");
            }
            elements.put(e.id(), e);
        }
        return elements;
    }

    private List<PlannedRelation> checkRelations(ChangeSet change, Map<String, ElementChange> elements, List<String> problems) {
        List<PlannedRelation> relations = new ArrayList<>();
        Set<Relation> used = new LinkedHashSet<>();
        for (RelationChange r : change.relations()) {
            String name = "Połączenie " + r.from() + " → " + r.to() + (r.label() == null ? "" : " (" + r.label() + ")");
            if (r.kind() == null) {
                problems.add(name + ": brakuje rodzaju zmiany.");
                continue;
            }
            checkReason(name, r.reason(), r.basedOn(), problems);
            if (r.kind() == ChangeKind.ADDED) {
                add(r, name, elements, relations, problems);
                continue;
            }
            Relation before = existing(r, name, problems);
            if (before == null) {
                continue;
            }
            if (!used.add(before)) {
                problems.add(name + " jest na liście więcej niż raz.");
            } else if (r.kind() == ChangeKind.REMOVED) {
                relations.add(new PlannedRelation(ChangeKind.REMOVED, before, null, r.reason(), r.basedOn()));
            } else {
                change(r, before, name, elements, relations, problems);
            }
        }
        Set<List<String>> known = model.relations().stream().map(ChangePlanner::key).collect(Collectors.toCollection(HashSet::new));
        for (PlannedRelation r : relations) {
            boolean sameLabel = r.before() != null && r.after() != null && key(r.before()).equals(key(r.after()));
            if (r.after() != null && !sameLabel && !known.add(key(r.after()))) {
                problems.add("Połączenie " + r.after().from() + " → " + r.after().to() + " (" + r.after().label() + ") już istnieje.");
            }
        }
        return relations;
    }

    private void add(RelationChange r, String name, Map<String, ElementChange> elements, List<PlannedRelation> relations,
                     List<String> problems) {
        boolean endsExist = endExists(r.from(), name, elements, problems) & endExists(r.to(), name, elements, problems);
        if (blank(r.protocol()) || blank(r.label())) {
            problems.add(name + ": brakuje " + (blank(r.protocol()) ? "protokołu (protocol), np. HTTP, Kafka albo JDBC" : "")
                + (blank(r.protocol()) && blank(r.label()) ? " i " : "")
                + (blank(r.label()) ? "podpisu (label), np. \"GET /oceny\" albo \"baza ocen\"" : "") + ".");
        } else if (r.from() != null && r.from().equals(r.to())) {
            problems.add(name + ": element nie może łączyć się sam ze sobą.");
        } else if (endsExist && isActor(r.to(), elements)) {
            problems.add(name + ": połączenie nie może prowadzić do osoby.");
        } else if (endsExist) {
            relations.add(new PlannedRelation(ChangeKind.ADDED, null,
                new Relation(r.from(), r.to(), PlainText.of(r.protocol()), PlainText.of(r.label()), null), r.reason(), r.basedOn()));
        }
    }

    private void change(RelationChange r, Relation before, String name, Map<String, ElementChange> elements,
                        List<PlannedRelation> relations, List<String> problems) {
        String protocol = blank(r.newProtocol()) ? before.protocol() : PlainText.of(r.newProtocol());
        String label = blank(r.newLabel()) ? before.label() : PlainText.of(r.newLabel());
        if (protocol.equals(before.protocol()) && label.equals(before.label())) {
            problems.add(name + ": nie podano nowego protokołu ani podpisu.");
        } else if (endExists(r.from(), name, elements, problems) & endExists(r.to(), name, elements, problems)) {
            relations.add(new PlannedRelation(ChangeKind.CHANGED, before,
                new Relation(before.from(), before.to(), protocol, label, before.evidence()), r.reason(), r.basedOn()));
        }
    }

    private Relation existing(RelationChange r, String name, List<String> problems) {
        List<Relation> between = model.relations().stream()
            .filter(m -> m.from().equals(r.from()) && m.to().equals(r.to())).toList();
        List<Relation> found = blank(r.label()) ? between : between.stream().filter(m -> m.label().equals(r.label())).toList();
        if (found.size() == 1) {
            return found.getFirst();
        }
        problems.add(name + (between.isEmpty() ? " nie istnieje w modelu."
            : between.size() == 1 ? ": to jedno połączenie o podpisie \"" + between.getFirst().label() + "\". Podaj cały ten podpis; "
                + "gdy znika albo zmienia się tylko jego część, użyj jednej pozycji CHANGED z nowym podpisem."
            : ": podaj dokładny podpis jednego z istniejących: "
                + between.stream().map(b -> "\"" + b.label() + "\"").collect(Collectors.joining(", ")) + "."));
        return null;
    }

    private boolean endExists(String id, String name, Map<String, ElementChange> elements, List<String> problems) {
        ElementChange change = elements.get(id);
        if (change != null && change.kind() == ChangeKind.REMOVED) {
            problems.add(name + ": element \"" + id + "\" jest usuwany.");
            return false;
        }
        if (change == null && !roles.containsKey(id)) {
            problems.add(name + ": nie ma elementu \"" + id + "\".");
            return false;
        }
        return true;
    }

    private void checkReason(String name, String reason, List<Evidence> basedOn, List<String> problems) {
        if (blank(reason)) {
            problems.add(name + ": brakuje uzasadnienia.");
        }
        basedOn.stream().filter(e -> blank(e.snippet()) || !evidence.isValid(e)).forEach(e -> problems.add(
            name + ": wskazany kod nie istnieje (" + (e.file() == null ? "brak pliku" : e.file() + ":" + e.line()) + ")."));
    }

    private List<PlannedRelation> removedWithTheirElement(Map<String, ElementChange> elements, List<PlannedRelation> listed) {
        Set<Relation> known = listed.stream().map(PlannedRelation::before).filter(Objects::nonNull).collect(Collectors.toSet());
        return model.relations().stream()
            .filter(r -> !known.contains(r))
            .filter(r -> isRemoved(r.from(), elements) || isRemoved(r.to(), elements))
            .map(r -> new PlannedRelation(ChangeKind.REMOVED, r, null,
                "Usunięto element " + (isRemoved(r.from(), elements) ? r.from() : r.to()) + ".", List.of()))
            .toList();
    }

    private ArchitectureModel merge(Map<String, ElementChange> elements, List<PlannedRelation> relations) {
        List<ServiceContract> services = new ArrayList<>(model.services());
        List<InfraNode> infra = new ArrayList<>(model.infra());
        elements.values().stream().filter(e -> e.kind() == ChangeKind.ADDED).forEach(e -> {
            if (blank(e.role())) {
                services.add(new ServiceContract(e.id(), PlainText.of(e.description()), List.of(), List.of(), List.of(), List.of(),
                    List.of(), List.of(), List.of()));
            } else {
                infra.add(new InfraNode(e.id(), e.role(), PlainText.of(e.technology()), null));
            }
        });
        Map<Relation, Relation> replaced = new HashMap<>();
        relations.stream().filter(r -> r.before() != null).forEach(r -> replaced.put(r.before(), r.shown()));
        List<Relation> all = Stream.concat(
            model.relations().stream().map(r -> replaced.getOrDefault(r, r)),
            relations.stream().filter(r -> r.before() == null).map(PlannedRelation::shown)).toList();
        return new ArchitectureModel(model.system(), services, infra, all, model.warnings());
    }

    private List<String> warnings(Map<String, ElementChange> elements, List<PlannedRelation> relations, ArchitectureModel planned) {
        List<String> warnings = new ArrayList<>();
        Set<String> removedIds = elements.values().stream().filter(e -> e.kind() == ChangeKind.REMOVED)
            .map(ElementChange::id).collect(Collectors.toCollection(LinkedHashSet::new));
        for (String id : removedIds) {
            relations.stream()
                .filter(r -> r.kind() == ChangeKind.REMOVED && r.before().to().equals(id) && !removedIds.contains(r.before().from()))
                .filter(r -> !isActor(r.before().from(), elements))
                .forEach(r -> warnings.add(r.before().from() + " korzysta dziś z usuwanego elementu " + id
                    + " (" + r.before().label() + ")."));
        }

        List<Relation> after = after(relations);
        for (ElementChange e : elements.values()) {
            if (e.kind() == ChangeKind.ADDED && after.stream().noneMatch(r -> r.from().equals(e.id()) || r.to().equals(e.id()))) {
                warnings.add("Nowy element " + e.id() + " nie ma żadnego połączenia.");
            }
        }
        planned.infra().stream().filter(n -> Roles.BROKER.equalsIgnoreCase(n.role())).map(InfraNode::id)
            .filter(id -> !removedIds.contains(id)).forEach(broker -> {
                Map<Boolean, Set<String>> before = topics(broker, model.relations());
                Map<Boolean, Set<String>> now = topics(broker, after);
                now.get(true).stream().filter(t -> !now.get(false).contains(t))
                    .filter(t -> !before.get(true).contains(t) || before.get(false).contains(t))
                    .forEach(t -> warnings.add(broker + ", " + t + ": po zmianie jest nadawca, ale nie ma odbiorcy."));
                now.get(false).stream().filter(t -> !now.get(true).contains(t))
                    .filter(t -> !before.get(false).contains(t) || before.get(true).contains(t))
                    .forEach(t -> warnings.add(broker + ", " + t + ": po zmianie jest odbiorca, ale nie ma nadawcy."));
            });
        return warnings;
    }

    private List<Relation> after(List<PlannedRelation> relations) {
        Set<Relation> touched = relations.stream().map(PlannedRelation::before).collect(Collectors.toSet());
        return Stream.concat(model.relations().stream().filter(r -> !touched.contains(r)),
            relations.stream().map(PlannedRelation::after).filter(Objects::nonNull)).toList();
    }

    private Map<Boolean, Set<String>> topics(String broker, List<Relation> relations) {
        Map<Boolean, Set<String>> topics = Map.of(true, new LinkedHashSet<>(), false, new LinkedHashSet<>());
        for (Relation r : relations) {
            if (r.to().equals(broker) && !Roles.isBehindTheScenes(roles.get(r.from()))) {
                topics.get(true).add(r.label());
            } else if (r.from().equals(broker) && !Roles.isBehindTheScenes(roles.get(r.to()))) {
                topics.get(false).add(r.label());
            }
        }
        return topics;
    }

    private boolean isActor(String id, Map<String, ElementChange> elements) {
        ElementChange change = elements.get(id);
        return Roles.ACTOR.equalsIgnoreCase(change != null && change.kind() == ChangeKind.ADDED ? change.role() : roles.get(id));
    }

    private static boolean isRemoved(String id, Map<String, ElementChange> elements) {
        return elements.containsKey(id) && elements.get(id).kind() == ChangeKind.REMOVED;
    }

    private static List<String> key(Relation r) {
        return List.of(r.from(), r.to(), r.label());
    }

    private static String simplified(String id) {
        return id.replaceAll("[^\\p{L}\\p{N}]", "").toLowerCase(Locale.ROOT);
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }
}
