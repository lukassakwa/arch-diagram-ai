package com.archdiagram.change;

import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.change.SequenceAfter.NotShown;
import com.archdiagram.change.SequenceAfter.StepChange;
import com.archdiagram.diagram.FlowDiagramGenerator;
import com.archdiagram.diagram.FlowDiagramGenerator.Highlights;
import com.archdiagram.diagram.NamedSequenceDiagram;
import com.archdiagram.flow.Certainty;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.flow.StartKind;
import com.archdiagram.flow.StepKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.TopicUse;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Nanosi liste zmian na dzisiejsze przeplywy, bez LLM. */
final class SequencePlanner {

    static final String NO_ORDER = "kolejność nieustalona";

    private final ArchitectureModel model;
    private final List<FlowStart> starts;
    private final FlowTracer tracer;
    private final Function<FlowStart, TracedFlow> today;

    SequencePlanner(ArchitectureModel model, List<FlowStart> starts, FlowTracer tracer, Function<FlowStart, TracedFlow> today) {
        this.model = model;
        this.starts = starts;
        this.tracer = tracer;
        this.today = today;
    }

    List<SequenceAfter> plan(PlannedArchitecture planned) {
        Change change = new Change(planned);
        List<Drawing> all = starts.stream().map(s -> new Drawing(change, today.apply(s))).toList();
        List<Drawing> withSteps = all.stream().filter(d -> !d.changes.isEmpty()).toList();
        List<Drawing> found = new ArrayList<>(withoutContinuations(
            withSteps.isEmpty() ? all.stream().filter(d -> !d.notes().isEmpty()).toList() : withSteps));
        Map<Drawing, Integer> missing = new HashMap<>();
        Map<Drawing, Integer> mentioned = new HashMap<>();
        found.forEach(d -> {
            missing.put(d, d.notShown(d.notes().keySet()).size());
            mentioned.put(d, change.mentionedIn(d.flow));
        });
        found.sort(Comparator.comparing((Drawing d) -> !d.certain).thenComparing(missing::get).thenComparing(d -> -mentioned.get(d))
            .thenComparing(d -> d.flow.start().kind() == StartKind.STARTUP)
            .thenComparing(d -> d.flow.start().javaMethod() == null));

        List<Addition> nowhere = change.additions.stream().filter(a -> all.stream().noneMatch(d -> d.placed.contains(a))).toList();
        if (!nowhere.isEmpty()) {
            found.add(withSteps.isEmpty() ? 0 : found.size(), new Drawing(change, nowhere));
        }
        Map<String, Long> flowsOfCaller = found.stream().flatMap(d -> d.callers.stream())
            .collect(Collectors.groupingBy(c -> c, Collectors.counting()));
        return found.stream().map(d -> d.result(d.callers.stream().filter(c -> flowsOfCaller.get(c) > 1).toList())).toList();
    }

    private static List<Drawing> withoutContinuations(List<Drawing> found) {
        return found.stream().filter(d -> d.flow.start().kind() != StartKind.TOPIC || found.stream()
            .noneMatch(o -> ImpactFinder.sendsTo(o.flow, d.flow.start()))).toList();
    }

    private record Addition(PlannedRelation relation, String from, String to, String label) {
    }

    private final class Change {

        private final PlannedArchitecture planned;
        private final List<Addition> additions = new ArrayList<>();
        private final Map<String, String> roles = new HashMap<>();
        private final Set<String> mentioned;

        Change(PlannedArchitecture planned) {
            this.planned = planned;
            planned.model().services().forEach(s -> roles.put(s.serviceId(), Objects.requireNonNullElse(s.role(), "")));
            planned.model().infra().forEach(n -> roles.put(n.id(), Objects.requireNonNullElse(n.role(), "")));
            for (PlannedRelation r : planned.relations()) {
                if (r.after() == null || isTechnical(r.after().from()) || isTechnical(r.after().to())) {
                    continue;
                }
                List<String> labels = r.before() == null ? List.of(r.after().label()) : isReplaced(r) ? List.of() : fresh(r);
                labels.forEach(l -> additions.add(new Addition(r, r.after().from(), r.after().to(), l)));
            }
            mentioned = Stream.concat(planned.change().elements().stream().map(ElementChange::basedOn),
                planned.change().relations().stream().map(RelationChange::basedOn)).flatMap(List::stream)
                .map(SequencePlanner::place).collect(Collectors.toSet());
        }

        int mentionedIn(TracedFlow flow) {
            return (int) Stream.of(Stream.of(flow.start().evidence()), tracer.insideStart(flow.start()).stream(),
                    flatten(flow.steps()).flatMap(s -> Stream.of(s.evidence(), s.callSite()).filter(Objects::nonNull)))
                .flatMap(s -> s).map(SequencePlanner::place).distinct().filter(mentioned::contains).count();
        }

        ChangeKind kind(String element) {
            ElementChange change = planned.elements().get(element);
            return change == null ? null : change.kind();
        }

        boolean isBroker(String element) {
            return Roles.BROKER.equalsIgnoreCase(roles.get(element));
        }

        private boolean isTechnical(String element) {
            return Roles.isSupport(roles.get(element)) || Roles.COORDINATION.equals(roles.get(element));
        }

        boolean startsFlow(Addition a) {
            return Roles.ACTOR.equalsIgnoreCase(roles.get(a.from())) || Roles.isEntry(roles.get(a.from()));
        }

        PlannedRelation of(TracedStep step) {
            return planned.relations().stream().filter(r -> r.before() != null && ImpactFinder.surely(model, step, r.before()))
                .filter(r -> r.kind() == ChangeKind.REMOVED || isReplaced(r) || !r.before().protocol().equals(r.after().protocol())
                    || gone(r).stream().anyMatch(l -> ImpactFinder.sameLabel(step, l)))
                .findFirst().orElse(null);
        }

        private boolean isReplaced(PlannedRelation r) {
            return calls(r.before()).size() == 1 && calls(r.after()).size() == 1;
        }

        boolean isRemoved(PlannedRelation r) {
            return r.kind() == ChangeKind.REMOVED || !isReplaced(r) && r.before().protocol().equals(r.after().protocol());
        }

        private static List<String> gone(PlannedRelation r) {
            return calls(r.before()).stream().filter(c -> !calls(r.after()).contains(c)).toList();
        }

        private static List<String> fresh(PlannedRelation r) {
            return calls(r.after()).stream().filter(c -> !calls(r.before()).contains(c)).toList();
        }

        private static List<String> calls(Relation r) {
            return List.of(r.label().split(", "));
        }
    }

    private final class Drawing {

        private final Change change;
        private final TracedFlow flow;
        private List<TracedStep> steps = List.of();
        private final Map<String, StepChange> changes = new LinkedHashMap<>();
        private final Set<String> goneWith = new HashSet<>();
        private final Set<PlannedRelation> drawn = new HashSet<>();
        private final Set<Addition> placed = new HashSet<>();
        private final Set<String> callers = new LinkedHashSet<>();
        private boolean certain;
        private int lastId;

        Drawing(Change change, TracedFlow flow) {
            this.change = change;
            this.flow = flow;
            this.steps = mark(flow.steps());
            certain = !changes.isEmpty();
            placeAll(change.additions.stream().filter(a -> !change.startsFlow(a)).toList());
        }

        Drawing(Change change, List<Addition> additions) {
            this.change = change;
            this.flow = null;
            List<Addition> left = new ArrayList<>(additions);
            while (!left.isEmpty()) {
                Addition first = left.stream().filter(a -> left.stream().noneMatch(o -> o != a && leadsTo(o, a)))
                    .findFirst().orElse(left.getFirst());
                steps = with(steps, create(first));
                placed.add(first);
                placeAll(left);
                left.removeAll(placed);
            }
        }

        private boolean leadsTo(Addition earlier, Addition later) {
            return earlier.to().equals(later.from())
                && (!change.isBroker(later.from()) || ImpactFinder.topic(earlier.label()).equals(ImpactFinder.topic(later.label())));
        }

        private List<TracedStep> mark(List<TracedStep> today) {
            return today.stream().map(this::mark).toList();
        }

        private TracedStep mark(TracedStep step) {
            PlannedRelation relation = change.of(step);
            String removed = Stream.of(step.from(), step.to()).filter(e -> change.kind(e) == ChangeKind.REMOVED).findFirst().orElse(null);
            if (relation != null) {
                drawn.add(relation);
            }
            if (removed != null || relation != null && change.isRemoved(relation)) {
                changes.put(step.id(), relation != null ? stepChange(ChangeKind.REMOVED, relation)
                    : new StepChange(ChangeKind.REMOVED, change.planned.elements().get(removed).reason(),
                        change.planned.elements().get(removed).basedOn()));
                flatten(step.nested()).forEach(s -> goneWith.add(s.id()));
                return step;
            }
            List<TracedStep> nested = mark(step.nested());
            if (relation == null) {
                return step.withNested(nested);
            }
            changes.put(step.id(), stepChange(ChangeKind.CHANGED, relation));
            Relation shown = relation.shown();
            String what = Stream.of(relation.before().label().equals(relation.after().label()) ? null : shown.label(),
                    relation.before().protocol().equals(relation.after().protocol()) ? null : shown.protocol())
                .filter(Objects::nonNull).collect(Collectors.joining(", "));
            return new TracedStep(step.id(), step.from(), step.to(), step.kind(), step.label(), step.condition(), step.certainty(),
                step.evidence(), step.callSite(), nested, step.note() == null ? what : step.note() + ", " + what);
        }

        private static StepChange stepChange(ChangeKind kind, PlannedRelation relation) {
            return new StepChange(kind, relation.reason(), relation.basedOn());
        }

        private boolean isRemoved(TracedStep step) {
            return changes.containsKey(step.id()) && changes.get(step.id()).kind() == ChangeKind.REMOVED;
        }

        private void placeAll(List<Addition> additions) {
            boolean progress = true;
            while (progress) {
                progress = false;
                for (Addition a : additions) {
                    if (!placed.contains(a) && place(a)) {
                        placed.add(a);
                        progress = true;
                    }
                }
            }
        }

        private boolean place(Addition a) {
            if (change.isBroker(a.from())) {
                int before = lastId;
                steps = addConsumer(steps, a);
                certain |= lastId > before && flow != null;
                return lastId > before;
            }
            boolean startsHere = flow != null && flow.start().serviceId().equals(a.from())
                && change.kind(a.from()) != ChangeKind.REMOVED && (steps.isEmpty() || steps.getFirst().from().equals(a.from()));
            boolean firstHere = flow == null && steps.stream().anyMatch(s -> s.from().equals(a.from()));
            List<TracedStep> result = startsHere || firstHere ? with(steps, create(a)) : addCall(steps, a);
            if (result == null) {
                return false;
            }
            steps = result;
            if (change.kind(a.from()) != ChangeKind.ADDED && flow != null) {
                callers.add(a.from());
            }
            return true;
        }

        private List<TracedStep> addConsumer(List<TracedStep> steps, Addition a) {
            List<TracedStep> result = new ArrayList<>();
            for (TracedStep step : steps) {
                if (isRemoved(step)) {
                    result.add(step);
                    continue;
                }
                List<TracedStep> nested = addConsumer(step.nested(), a);
                boolean sends = step.kind() == StepKind.PUBLISH && step.to().equals(a.from())
                    && step.label().equals(ImpactFinder.topic(a.label()));
                result.add(step.withNested(sends ? with(nested, create(a)) : nested));
            }
            return result;
        }

        private List<TracedStep> addCall(List<TracedStep> steps, Addition a) {
            for (int i = 0; i < steps.size(); i++) {
                TracedStep step = steps.get(i);
                if (isRemoved(step)) {
                    continue;
                }
                boolean enters = step.to().equals(a.from()) && !step.from().equals(step.to());
                List<TracedStep> nested = enters ? with(step.nested(), create(a)) : addCall(step.nested(), a);
                if (nested != null) {
                    List<TracedStep> result = new ArrayList<>(steps);
                    result.set(i, step.withNested(nested));
                    return result;
                }
            }
            return null;
        }

        private TracedStep create(Addition a) {
            drawn.add(a.relation());
            String id = "z" + ++lastId;
            changes.put(id, stepChange(ChangeKind.ADDED, a.relation()));
            StepKind kind = change.isBroker(a.from()) ? StepKind.CONSUME : change.isBroker(a.to()) ? StepKind.PUBLISH
                : Roles.DATABASE.equalsIgnoreCase(change.roles.get(a.to())) ? StepKind.DATABASE : StepKind.HTTP;
            boolean topic = kind == StepKind.CONSUME || kind == StepKind.PUBLISH;
            boolean only = change.kind(a.from()) == ChangeKind.ADDED
                && change.additions.stream().filter(o -> o.from().equals(a.from())).count() == 1;
            return new TracedStep(id, a.from(), a.to(), kind, topic ? ImpactFinder.topic(a.label()) : a.label(), null, Certainty.CERTAIN,
                null, null, mark(continuation(kind, a, id + ".")),
                kind == StepKind.CONSUME || only || change.startsFlow(a) ? null : NO_ORDER);
        }

        private List<TracedStep> continuation(StepKind kind, Addition a, String prefix) {
            if (kind == StepKind.PUBLISH) {
                String topic = ImpactFinder.topic(a.label());
                return starts.stream().filter(s -> s.kind() == StartKind.TOPIC && TopicUse.receives(s.path(), s.pattern(), topic))
                    .flatMap(s -> today.apply(s).steps().stream().filter(c -> c.from().equals(a.to()))
                        .map(c -> renamed(c, prefix + s.id() + " "))).toList();
            }
            String[] call = a.label().split(" ", 2);
            if (kind != StepKind.HTTP || call.length < 2) {
                return List.of();
            }
            List<FlowStart> matching = starts.stream().filter(s -> s.kind() == StartKind.HTTP && s.serviceId().equals(a.to())
                && EndpointMatcher.matches(call[0], call[1], s.method(), s.path())).toList();
            int best = matching.stream().mapToInt(s -> EndpointMatcher.specificity(call[1], s.path())).max().orElse(0);
            List<FlowStart> closest = matching.stream().filter(s -> EndpointMatcher.specificity(call[1], s.path()) == best).toList();
            return closest.size() != 1 ? List.of()
                : inside(closest.getFirst()).stream().map(s -> renamed(s, prefix)).toList();
        }

        private List<TracedStep> inside(FlowStart start) {
            List<TracedStep> all = today.apply(start).steps();
            return flatten(all).filter(s -> s.to().equals(start.serviceId()) && !s.from().equals(s.to())
                    && start.evidence().equals(s.evidence())).findFirst().map(TracedStep::nested)
                .orElseGet(() -> all.stream().filter(s -> s.from().equals(start.serviceId())).toList());
        }

        private Map<String, String> notes() {
            Set<String> present = present(steps);
            if (flow != null) {
                present.add(flow.start().serviceId());
            }
            Map<String, String> notes = new LinkedHashMap<>();
            change.planned.elements().values().stream().filter(e -> e.kind() == ChangeKind.CHANGED && present.contains(e.id()))
                .forEach(e -> notes.put(e.id(), e.description()));
            return notes;
        }

        private Set<String> present(List<TracedStep> steps) {
            Set<String> present = new HashSet<>();
            for (TracedStep step : steps) {
                present.add(step.from());
                if (!isRemoved(step)) {
                    present.add(step.to());
                    present.addAll(present(step.nested()));
                }
            }
            return present;
        }

        SequenceAfter result(List<String> unsureCallers) {
            Map<String, String> notes = notes();
            Map<String, ChangeKind> kinds = new HashMap<>();
            changes.forEach((id, c) -> kinds.put(id, c.kind()));
            FlowStart start = flow == null ? null : flow.start();
            NamedSequenceDiagram diagram = new FlowDiagramGenerator(change.planned.model()).generateChanged("sequence-after",
                start == null ? change.planned.change().title() : FlowDiagramGenerator.title(start) + " – po zmianie",
                start == null ? null : start.serviceId(), steps, flow == null ? List.of() : flow.uncertain(), new Highlights(kinds, notes));
            return new SequenceAfter(start, diagram, Map.copyOf(changes), Set.copyOf(goneWith), unsureCallers, notShown(notes.keySet()));
        }

        private List<NotShown> notShown(Set<String> noted) {
            Set<String> onDiagram = flatten(steps).flatMap(s -> Stream.of(s.from(), s.to())).collect(Collectors.toSet());
            List<NotShown> result = new ArrayList<>();
            for (ElementChange e : change.planned.elements().values()) {
                if (e.kind() == ChangeKind.CHANGED ? !noted.contains(e.id()) : !onDiagram.contains(e.id())) {
                    result.add(new NotShown(e.kind(), e.id()));
                }
            }
            for (PlannedRelation r : change.planned.relations()) {
                Relation shown = r.shown();
                if (!drawn.contains(r) && change.kind(shown.from()) != ChangeKind.REMOVED && change.kind(shown.to()) != ChangeKind.REMOVED) {
                    result.add(new NotShown(r.kind(), shown.from() + " → " + shown.to() + " (" + shown.label() + ")"));
                }
            }
            return List.copyOf(result);
        }
    }

    private static List<TracedStep> with(List<TracedStep> steps, TracedStep added) {
        return Stream.concat(steps.stream(), Stream.of(added)).toList();
    }

    private static TracedStep renamed(TracedStep s, String prefix) {
        return new TracedStep(prefix + s.id(), s.from(), s.to(), s.kind(), s.label(), s.condition(), s.certainty(), s.evidence(),
            s.callSite(), s.nested().stream().map(n -> renamed(n, prefix)).toList(), s.note());
    }

    private static String place(Evidence e) {
        return e.file() + ":" + e.line();
    }

    private static Stream<TracedStep> flatten(List<TracedStep> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }
}
