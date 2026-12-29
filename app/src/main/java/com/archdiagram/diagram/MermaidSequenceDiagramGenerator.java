package com.archdiagram.diagram;

import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Flow;
import com.archdiagram.model.FlowStep;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.ServiceContract;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Diagram sekwencji w formacie Mermaid, tworzony z modelu bez udzialu LLM. */
public final class MermaidSequenceDiagramGenerator {

    private static final String ACTOR_ROLE = "actor";
    private static final String BROKER_ROLE = "broker";
    private static final String KAFKA_PROTOCOL = "Kafka";
    private static final Pattern HTTP_TRIGGER = Pattern.compile("^(GET|POST|PUT|PATCH|DELETE)\\s+(/\\S*)");

    public List<NamedSequenceDiagram> generate(ArchitectureModel model) {
        Map<String, InfraNode> infraById = new LinkedHashMap<>();
        model.infra().forEach(n -> infraById.put(n.id(), n));
        Map<String, ServiceContract> servicesById = new LinkedHashMap<>();
        model.services().forEach(s -> servicesById.put(s.serviceId(), s));
        Set<String> actorIds = model.infra().stream()
            .filter(n -> ACTOR_ROLE.equalsIgnoreCase(n.role()))
            .map(InfraNode::id)
            .collect(Collectors.toCollection(LinkedHashSet::new));

        List<NamedSequenceDiagram> diagrams = new ArrayList<>();
        for (ServiceContract service : model.services()) {
            if (hasIncomingKafkaRelation(service.serviceId(), model)) {
                continue;
            }
            for (int i = 0; i < service.flows().size(); i++) {
                String key = i == 0 ? service.serviceId() : service.serviceId() + "-" + (i + 1);
                diagrams.add(render(key, service.serviceId(), service.flows().get(i), model, infraById, servicesById, actorIds));
            }
        }
        return diagrams;
    }

    private static final class Lines {
        private final List<String> text = new ArrayList<>();
        private final List<SequenceMessage> messages = new ArrayList<>();

        void message(String from, String arrow, String to, String label, Evidence evidence) {
            text.add(from + arrow + to + ": " + escape(label));
            messages.add(new SequenceMessage(from, to, label, evidence));
        }
    }

    private boolean hasIncomingKafkaRelation(String serviceId, ArchitectureModel model) {
        return model.relations().stream()
            .anyMatch(r -> r.to().equals(serviceId) && KAFKA_PROTOCOL.equalsIgnoreCase(r.protocol()));
    }

    private NamedSequenceDiagram render(String key, String ownerId, Flow flow, ArchitectureModel model,
                                         Map<String, InfraNode> infraById, Map<String, ServiceContract> servicesById,
                                         Set<String> actorIds) {
        LinkedHashSet<String> participants = new LinkedHashSet<>();
        Lines lines = new Lines();

        findPathFromActor(ownerId, model, actorIds).ifPresent(path -> {
            for (Relation edge : path) {
                participants.add(edge.from());
                participants.add(edge.to());
                lines.message(edge.from(), "->>", edge.to(), edge.label(), edge.evidence());
            }
        });
        participants.add(ownerId);

        renderSteps(ownerId, flow.steps(), model, infraById, servicesById, participants, lines,
            new HashSet<>(List.of(ownerId)));

        StringBuilder text = new StringBuilder("sequenceDiagram\n")
            .append("  title ").append(escape(flow.trigger())).append('\n');
        for (String participant : participants) {
            text.append(actorIds.contains(participant) ? "  actor " : "  participant ")
                .append(participant).append('\n');
        }
        for (String line : lines.text) {
            text.append("  ").append(line).append('\n');
        }
        return new NamedSequenceDiagram(key, flow.trigger(), text.toString(), List.copyOf(lines.messages));
    }

    private void renderSteps(String ownerId, List<FlowStep> steps, ArchitectureModel model,
                              Map<String, InfraNode> infraById, Map<String, ServiceContract> servicesById,
                              LinkedHashSet<String> participants, Lines lines, Set<String> renderedOwners) {
        for (FlowStep step : steps) {
            String target = step.target();
            InfraNode targetNode = infraById.get(target);
            boolean isBroker = targetNode != null && BROKER_ROLE.equalsIgnoreCase(targetNode.role());
            List<Relation> confirmed = model.relations().stream()
                .filter(r -> r.from().equals(ownerId) && r.to().equals(target))
                .filter(r -> !isBroker || KAFKA_PROTOCOL.equalsIgnoreCase(r.protocol()))
                .toList();
            if (confirmed.isEmpty()) {
                lines.message(ownerId, "->>", ownerId, step.action(), step.evidence());
                continue;
            }
            participants.add(target);
            if (!isBroker) {
                lines.message(ownerId, "->>", target, step.action(), step.evidence());
                ServiceContract called = servicesById.get(target);
                if (called != null) {
                    calledFlow(servicesById.get(ownerId), called, step).filter(f -> renderedOwners.add(target))
                        .ifPresent(f -> renderSteps(target, f.steps(), model, infraById, servicesById, participants,
                            lines, renderedOwners));
                }
                continue;
            }
            lines.message(ownerId, "-)", target, step.action(), step.evidence());
            Set<String> publishedTopics = topicLabels(confirmed, step);
            List<Relation> consumerEdges = model.relations().stream()
                .filter(r -> r.from().equals(target) && KAFKA_PROTOCOL.equalsIgnoreCase(r.protocol()))
                .filter(r -> publishedTopics.contains(r.label()))
                .toList();
            if (consumerEdges.size() > 1) {
                lines.text.add("par");
                for (int i = 0; i < consumerEdges.size(); i++) {
                    if (i > 0) {
                        lines.text.add("and");
                    }
                    renderConsumerBranch(target, consumerEdges.get(i), model, infraById, servicesById,
                        participants, lines, renderedOwners);
                }
                lines.text.add("end");
            } else if (consumerEdges.size() == 1) {
                renderConsumerBranch(target, consumerEdges.get(0), model, infraById, servicesById,
                    participants, lines, renderedOwners);
            }
        }
    }

    private static Optional<Flow> calledFlow(ServiceContract caller, ServiceContract called, FlowStep step) {
        if (caller == null) {
            return Optional.empty();
        }
        List<HttpCall> calls = caller.calls().stream()
            .filter(c -> called.exposes().stream().anyMatch(e -> EndpointMatcher.matches(c, e))).toList();
        List<HttpCall> sameLine = calls.stream().filter(c -> c.evidence().file().equals(step.evidence().file())
            && c.evidence().line() == step.evidence().line()).toList();
        List<HttpCall> candidates = sameLine.isEmpty() ? calls : sameLine;
        List<Flow> matching = called.flows().stream()
            .filter(f -> candidates.stream().anyMatch(c -> isTriggeredBy(f, c))).toList();
        return matching.size() == 1 ? Optional.of(matching.get(0)) : Optional.empty();
    }

    private static boolean isTriggeredBy(Flow flow, HttpCall call) {
        Matcher trigger = HTTP_TRIGGER.matcher(flow.trigger());
        return trigger.find() && EndpointMatcher.matches(call.method(), call.path(), trigger.group(1), trigger.group(2));
    }

    private Set<String> topicLabels(List<Relation> published, FlowStep step) {
        Set<String> sameLine = published.stream()
            .filter(r -> r.evidence().file().equals(step.evidence().file())
                && r.evidence().line() == step.evidence().line())
            .map(Relation::label)
            .collect(Collectors.toSet());
        return sameLine.isEmpty()
            ? published.stream().map(Relation::label).collect(Collectors.toSet())
            : sameLine;
    }

    private void renderConsumerBranch(String brokerId, Relation consumerEdge, ArchitectureModel model,
                                       Map<String, InfraNode> infraById, Map<String, ServiceContract> servicesById,
                                       LinkedHashSet<String> participants, Lines lines,
                                       Set<String> renderedOwners) {
        String consumerId = consumerEdge.to();
        participants.add(consumerId);
        lines.message(brokerId, "-)", consumerId, consumerEdge.label(), consumerEdge.evidence());
        ServiceContract consumer = servicesById.get(consumerId);
        if (!renderedOwners.add(consumerId) || consumer == null || consumer.flows().isEmpty()) {
            return;
        }
        renderSteps(consumerId, reactionFlow(consumer, consumerEdge).steps(), model, infraById, servicesById,
            participants, lines, renderedOwners);
    }

    private Flow reactionFlow(ServiceContract consumer, Relation consumerEdge) {
        return consumer.flows().stream()
            .filter(f -> f.steps().stream()
                .anyMatch(s -> s.evidence().file().equals(consumerEdge.evidence().file())))
            .findFirst()
            .orElse(consumer.flows().get(0));
    }

    private static String escape(String text) {
        return text.replace("#", "#35;").replaceAll("(?<!#35);", "#59;").replaceAll("\\s+", " ").strip();
    }

    private Optional<List<Relation>> findPathFromActor(String targetId, ArchitectureModel model, Set<String> actorIds) {
        Map<String, List<Relation>> outgoing = new LinkedHashMap<>();
        for (Relation r : model.relations()) {
            outgoing.computeIfAbsent(r.from(), k -> new ArrayList<>()).add(r);
        }
        for (String actorId : actorIds) {
            Map<String, Relation> cameFrom = new LinkedHashMap<>();
            Set<String> visited = new HashSet<>();
            Deque<String> queue = new ArrayDeque<>();
            queue.add(actorId);
            visited.add(actorId);
            while (!queue.isEmpty()) {
                String current = queue.poll();
                if (current.equals(targetId)) {
                    return Optional.of(reconstructPath(actorId, targetId, cameFrom));
                }
                for (Relation edge : outgoing.getOrDefault(current, List.of())) {
                    if (visited.add(edge.to())) {
                        cameFrom.put(edge.to(), edge);
                        queue.add(edge.to());
                    }
                }
            }
        }
        return Optional.empty();
    }

    private List<Relation> reconstructPath(String actorId, String targetId, Map<String, Relation> cameFrom) {
        LinkedList<Relation> path = new LinkedList<>();
        String node = targetId;
        while (!node.equals(actorId)) {
            Relation edge = cameFrom.get(node);
            path.addFirst(edge);
            node = edge.from();
        }
        return path;
    }
}
