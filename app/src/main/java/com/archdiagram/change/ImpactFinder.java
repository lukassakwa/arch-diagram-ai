package com.archdiagram.change;

import com.archdiagram.change.ChangeImpact.AffectedFlow;
import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.flow.StartKind;
import com.archdiagram.flow.StepKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Szuka przeplywow, ktore dzis korzystaja ze zmienianych elementow i polaczen. */
final class ImpactFinder {

    private static final String TOPIC = "topik ";

    private final ArchitectureModel model;
    private final List<FlowStart> starts;
    private final FlowTracer tracer;
    private List<TracedFlow> traced;

    ImpactFinder(ArchitectureModel model, List<FlowStart> starts, FlowTracer tracer) {
        this.model = model;
        this.starts = starts;
        this.tracer = tracer;
    }

    List<ChangeImpact> find(PlannedArchitecture planned) {
        List<ChangeImpact> impacts = new ArrayList<>();
        for (ElementChange e : planned.elements().values()) {
            if (e.kind() != ChangeKind.ADDED) {
                impacts.add(ofElement(e.kind(), e.id()));
            }
        }
        for (PlannedRelation r : planned.relations()) {
            Relation shown = r.shown();
            String subject = shown.from() + " → " + shown.to() + " (" + shown.label() + ")";
            if (r.kind() != ChangeKind.ADDED) {
                if (!isRemoved(planned, shown.from()) && !isRemoved(planned, shown.to())) {
                    impacts.add(new ChangeImpact(r.kind(), subject, affected(s -> uses(s, r.before()), null),
                        isTechnical(shown.from()) || isTechnical(shown.to())));
                }
            } else if (isBroker(shown.from())) {
                impacts.add(new ChangeImpact(r.kind(), subject, affected(s -> s.kind() == StepKind.PUBLISH
                    && s.to().equals(shown.from()) && s.label().equals(topic(shown.label())), null), false));
            }
        }
        return impacts;
    }

    ChangeImpact usersOf(String element) {
        if (Stream.concat(model.services().stream().map(ServiceContract::serviceId), model.infra().stream().map(InfraNode::id))
            .noneMatch(element::equals)) {
            throw new IllegalArgumentException("nie ma elementu \"" + element + "\"");
        }
        return ofElement(ChangeKind.CHANGED, element);
    }

    private ChangeImpact ofElement(ChangeKind kind, String id) {
        return new ChangeImpact(kind, id, affected(s -> s.from().equals(id) || s.to().equals(id), id), isTechnical(id));
    }

    private List<AffectedFlow> affected(Predicate<TracedStep> matches, String element) {
        List<TracedFlow> certain = new ArrayList<>();
        List<AffectedFlow> found = new ArrayList<>();
        for (TracedFlow flow : traced()) {
            TracedStep step = flatten(flow.steps()).filter(matches).findFirst().orElse(null);
            if (step != null || flow.start().serviceId().equals(element)) {
                certain.add(flow);
                found.add(new AffectedFlow(flow.start(), true, step));
            } else {
                flatten(flow.uncertain()).filter(matches).findFirst()
                    .ifPresent(s -> found.add(new AffectedFlow(flow.start(), false, s)));
            }
        }
        found.removeIf(f -> f.start().kind() == StartKind.TOPIC && certain.stream().anyMatch(flow -> sendsTo(flow, f.start())));
        return List.copyOf(found);
    }

    static boolean sendsTo(TracedFlow flow, FlowStart listener) {
        return flow.start().kind() != StartKind.TOPIC && flatten(flow.steps()).anyMatch(s -> s.kind() == StepKind.CONSUME
            && s.to().equals(listener.serviceId()) && s.evidence().equals(listener.evidence()));
    }

    private boolean uses(TracedStep step, Relation relation) {
        if (!step.from().equals(relation.from()) || !step.to().equals(relation.to())) {
            return false;
        }
        List<Relation> exact = exact(step, between(model, relation));
        return exact.isEmpty() || exact.contains(relation);
    }

    static boolean surely(ArchitectureModel model, TracedStep step, Relation relation) {
        if (!step.from().equals(relation.from()) || !step.to().equals(relation.to())) {
            return false;
        }
        List<Relation> between = between(model, relation);
        return between.size() == 1 || exact(step, between).contains(relation);
    }

    private static List<Relation> between(ArchitectureModel model, Relation relation) {
        return model.relations().stream().filter(r -> r.from().equals(relation.from()) && r.to().equals(relation.to())).toList();
    }

    private static List<Relation> exact(TracedStep step, List<Relation> between) {
        List<Relation> exact = between.stream()
            .filter(r -> r.evidence() != null && (r.evidence().equals(step.evidence()) || r.evidence().equals(step.callSite()))).toList();
        return !exact.isEmpty() ? exact : between.stream().filter(r -> sameLabel(step, r.label())).toList();
    }

    static boolean sameLabel(TracedStep step, String label) {
        if (step.kind() != StepKind.HTTP) {
            return step.label().equals(topic(label));
        }
        String[] call = step.label().split(" ", 2);
        return call.length == 2 && Stream.of(label.split(", ")).map(l -> l.split(" ", 2))
            .anyMatch(l -> l.length == 2 && EndpointMatcher.matches(call[0], call[1], l[0], l[1]));
    }

    static String topic(String label) {
        return label.startsWith(TOPIC) ? label.substring(TOPIC.length()) : label;
    }

    private synchronized List<TracedFlow> traced() {
        if (traced == null) {
            traced = starts.stream().map(tracer::trace).toList();
        }
        return traced;
    }

    private static Stream<TracedStep> flatten(List<TracedStep> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }

    private static boolean isRemoved(PlannedArchitecture planned, String id) {
        ElementChange change = planned.elements().get(id);
        return change != null && change.kind() == ChangeKind.REMOVED;
    }

    private boolean isBroker(String id) {
        return Roles.BROKER.equalsIgnoreCase(role(id));
    }

    private boolean isTechnical(String id) {
        String role = role(id);
        return Roles.isSupport(role) || Roles.COORDINATION.equals(role);
    }

    private String role(String id) {
        return Stream.concat(
            model.services().stream().filter(s -> s.serviceId().equals(id)).map(ServiceContract::role),
            model.infra().stream().filter(n -> n.id().equals(id)).map(InfraNode::role))
            .filter(r -> r != null).findFirst().orElse(null);
    }
}
