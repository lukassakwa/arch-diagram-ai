package com.archdiagram.flow;

import com.archdiagram.flow.EntryPaths.Hop;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.DataStore;
import com.archdiagram.model.Endpoint;
import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;
import com.archdiagram.model.TopicUse;
import com.archdiagram.parser.java.CodeAction;
import com.archdiagram.parser.java.CodeIndex;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Sledzi przeplyw od poczatku przez wywolywane metody, a potem przez wywolane serwisy i odbiorcow topikow, bez LLM. */
public final class FlowTracer {

    public static final String TOOL_CONDITION = "model wybierze narzędzie ";

    public static final String MODEL_QUESTION = "pytanie do modelu językowego";

    static final String NO_ENDPOINT = "nie znaleziono endpointu";

    private static final int MAX_ACTIONS = 500;

    private final ArchitectureModel model;
    private final List<FlowStart> starts;
    private final Map<String, CodeIndex> code;
    private final EntryPaths entryPaths;
    private final Map<String, String> aliases;

    public FlowTracer(ArchitectureModel model, List<FlowStart> starts, Map<String, CodeIndex> code, EntryPaths entryPaths,
                      Map<String, String> aliases) {
        this.model = model;
        this.starts = starts;
        this.code = code;
        this.entryPaths = entryPaths;
        this.aliases = aliases;
    }

    public TracedFlow trace(FlowStart start) {
        return new Trace().run(start);
    }

    public List<Evidence> insideStart(FlowStart start) {
        CodeIndex index = code.get(start.serviceId());
        return index == null || start.javaMethod() == null ? List.of()
            : index.startMethods(start.evidence().file(), start.javaMethod()).stream()
                .flatMap(m -> index.method(m).actions().stream()).map(CodeAction::evidence).distinct().toList();
    }

    private interface Continuation {

        Continuation NONE = (prefix, certainty) -> List.of();

        List<TracedStep> steps(String prefix, Certainty certainty);
    }

    private final class Trace {

        private final Set<String> active = new HashSet<>();
        private final Set<String> askedModels = new HashSet<>();
        private final List<TracedStep> uncertain = new ArrayList<>();
        private final Set<String> uncertainKeys = new HashSet<>();
        private final List<UnrecognizedCall> unrecognized = new ArrayList<>();
        private final Set<String> unrecognizedKeys = new HashSet<>();
        private final Set<String> expanded = new HashSet<>();
        private final Set<String> shortened = new LinkedHashSet<>();
        private int actionCount;
        private int uncertainCount;

        TracedFlow run(FlowStart start) {
            List<TracedStep> steps = switch (start.kind()) {
                case HTTP -> enter(start, entryPaths.find(start.serviceId(), start.path()), 0, "");
                case TOPIC -> List.of(consume(start, broker().orElse(start.serviceId()), "1", Certainty.CERTAIN));
                case STARTUP, SCHEDULED -> insideService(start, "", Certainty.CERTAIN);
            };
            Set<String> onDiagram = new LinkedHashSet<>(Set.of(start.serviceId()));
            flatten(steps, uncertain).forEach(s -> {
                onDiagram.add(s.from());
                onDiagram.add(s.to());
            });
            onDiagram.removeIf(service -> !code.containsKey(service));
            addUnreachable(onDiagram, keys(steps, uncertain));
            Set<String> known = keys(steps, uncertain);
            known.addAll(unrecognizedKeys);
            return new TracedFlow(start, steps, uncertain, outside(onDiagram, known), unrecognized, List.copyOf(shortened));
        }

        private List<TracedStep> enter(FlowStart start, List<Hop> way, int position, String prefix) {
            if (position == way.size()) {
                return insideService(start, prefix, Certainty.CERTAIN);
            }
            Hop hop = way.get(position);
            Optional<Relation> user = position > 0 ? Optional.empty() : userRelation(hop.element());
            String from = position > 0 ? way.get(position - 1).element() : user.map(Relation::from).orElse(hop.element());
            Evidence entrance = position > 0 ? hop.route() : user.map(Relation::evidence).orElse(null);
            boolean last = position == way.size() - 1;
            String id = prefix + "1";
            return List.of(new TracedStep(id, from, hop.element(), StepKind.HTTP, start.method() + " " + hop.path(), null,
                Certainty.CERTAIN, last ? start.evidence() : entrance, last ? entrance : null,
                enter(start, way, position + 1, id + ".")));
        }

        private List<TracedStep> received(String element, String method, String path, String prefix, Certainty certainty) {
            List<FlowStart> own = endpoints(element, method, path);
            if (own.size() == 1) {
                return insideService(own.getFirst(), prefix, certainty);
            }
            if (own.size() > 1) {
                own.forEach(s -> new Walk(element, prefix, certainty).start(s, "żądanie obsłuży "
                    + (s.javaMethod() == null ? "Spring Data REST" : s.javaMethod()), true));
                return List.of();
            }
            String visit = element + " " + method + " " + path;
            List<Hop> next = entryPaths.forward(element, path);
            if (next.isEmpty() || !active.add(visit)) {
                return List.of();
            }
            Walk gateway = new Walk(element, prefix, certainty);
            for (Hop hop : next) {
                List<FlowStart> target = endpoints(hop.element(), method, hop.path());
                boolean known = target.size() == 1;
                gateway.add(StepKind.HTTP, hop.element(), method + " " + hop.path(),
                    next.size() == 1 ? null : "brama wybierze " + hop.element(),
                    known ? target.getFirst().evidence() : hop.route(), known ? hop.route() : null, next.size() > 1,
                    (p, c) -> received(hop.element(), method, hop.path(), p, c), missing(hop.element(), method, hop.path()));
            }
            active.remove(visit);
            return gateway.steps;
        }

        private List<TracedStep> consumers(String topic, String from, String prefix, Certainty certainty) {
            List<TracedStep> steps = new ArrayList<>();
            starts.stream().filter(s -> s.kind() == StartKind.TOPIC
                    && TopicUse.receives(s.path(), s.pattern(), topic))
                .forEach(s -> steps.add(consume(s, from, prefix + (steps.size() + 1), certainty)));
            return steps;
        }

        private TracedStep consume(FlowStart listener, String from, String id, Certainty certainty) {
            return new TracedStep(id, from, listener.serviceId(), StepKind.CONSUME, listener.path(), null, certainty,
                listener.evidence(), null, insideService(listener, id + ".", certainty));
        }

        private List<TracedStep> insideService(FlowStart start, String prefix, Certainty certainty) {
            Walk walk = new Walk(start.serviceId(), prefix, certainty);
            walk.start(start, null, false);
            return walk.steps;
        }

        private final class Walk {

            private final String service;
            private final String prefix;
            private final Certainty certainty;
            private final List<TracedStep> steps = new ArrayList<>();

            Walk(String service, String prefix, Certainty certainty) {
                this.service = service;
                this.prefix = prefix;
                this.certainty = certainty;
            }

            void start(FlowStart start, String condition, boolean unsure) {
                CodeIndex index = code.get(service);
                if (start.javaMethod() == null) {
                    add(StepKind.DATABASE, database(service, ""), "Spring Data REST", condition, start.evidence(), null,
                        unsure, Continuation.NONE);
                } else if (index != null) {
                    List<String> methods = index.startMethods(start.evidence().file(), start.javaMethod());
                    for (String method : methods) {
                        boolean several = methods.size() > 1;
                        String when = several ? both(condition, implementation(method)) : condition;
                        if (start.kind() == StartKind.HTTP) {
                            index.method(method).beforeEndpoint().forEach(m -> follow(index, m, null, when, unsure || several));
                        }
                        follow(index, method, null, when, unsure || several);
                    }
                }
            }

            private void follow(CodeIndex index, String method, Evidence callSite, String condition, boolean unsure) {
                String visit = service + " " + method;
                if (!index.leadsToStep(method) || active.contains(visit)) {
                    return;
                }
                if (!expanded.add(visit + " " + unsure) && actionCount > MAX_ACTIONS) {
                    shortened.add(service + ": " + method.replaceFirst("^(?:\\w+\\.)*(?=\\w+\\.[\\w<>]+\\()", ""));
                    return;
                }
                active.add(visit);
                for (CodeAction action : index.method(method).actions()) {
                    actionCount++;
                    String when = both(condition, action.condition());
                    boolean unsureHere = unsure || action.onError();
                    switch (action.kind()) {
                        case METHOD -> {
                            boolean several = action.targets().size() > 1;
                            action.targets().forEach(t -> follow(index, t, action.evidence(),
                                several ? both(when, implementation(t)) : when, unsureHere || several));
                        }
                        case CHECK -> addInternal("sprawdzenie: " + action.label(), when, action, callSite, unsureHere);
                        case MODEL -> {
                            addInternal(MODEL_QUESTION, when, action, callSite, unsureHere);
                            if (askedModels.add(service)) {
                                index.tools().forEach(t -> follow(index, t, null, both(when, TOOL_CONDITION + methodName(t)), true));
                            }
                        }
                        case HTTP, DATABASE, PUBLISH -> addCall(action, when, callSite, unsureHere);
                        case UNRECOGNIZED -> addUnrecognized(action, when);
                    }
                }
                active.remove(visit);
            }

            void addUnrecognized(CodeAction action, String condition) {
                if (unrecognizedKeys.add(key(service, action))) {
                    unrecognized.add(new UnrecognizedCall(service, action.label(), condition, action.evidence()));
                }
            }

            private void addInternal(String label, String condition, CodeAction action, Evidence callSite, boolean unsure) {
                if (!unsure) {
                    add(StepKind.INTERNAL, service, label, condition, action.evidence(), callSite, false, Continuation.NONE);
                }
            }

            void addCall(CodeAction action, String condition, Evidence callSite, boolean unsure) {
                String to = target(service, action);
                HttpCall http = action.http();
                Continuation next = switch (action.kind()) {
                    case HTTP -> (p, c) -> received(to, http.method(), http.path(), p, c);
                    case PUBLISH -> (p, c) -> consumers(action.label(), to, p, c);
                    default -> Continuation.NONE;
                };
                add(stepKind(action), to, label(action), condition, action.evidence(),
                    action.callSite() == null ? callSite : action.callSite(), unsure, next, http == null ? null : missing(to, http.method(), http.path()));
            }

            void add(StepKind kind, String to, String label, String condition, Evidence evidence, Evidence callSite,
                     boolean unsure, Continuation next) {
                add(kind, to, label, condition, evidence, callSite, unsure, next, null);
            }

            void add(StepKind kind, String to, String label, String condition, Evidence evidence, Evidence callSite,
                     boolean unsure, Continuation next, String note) {
                if (!unsure) {
                    String id = prefix + (steps.size() + 1);
                    steps.add(new TracedStep(id, service, to, kind, label, condition, certainty, evidence, callSite,
                        next.steps(id + ".", certainty), note));
                } else if (!(kind == StepKind.DATABASE && to.equals(service))
                    && uncertainKeys.add(key(kind, to, label, evidence) + " " + condition)) {
                    String id = "n" + ++uncertainCount;
                    uncertain.add(new TracedStep(id, service, to, kind, label, condition, Certainty.UNCERTAIN, evidence,
                        callSite, next.steps(id + ".", Certainty.UNCERTAIN), note));
                }
            }
        }

        private void addUnreachable(Set<String> services, Set<String> known) {
            for (String service : services) {
                Map<String, String> reached = startsByCall(service);
                Walk walk = new Walk(service, "", Certainty.UNCERTAIN);
                for (CodeAction call : code.get(service).calls()) {
                    String key = key(service, call);
                    if (known.contains(key) || reached.containsKey(key)) {
                        continue;
                    }
                    if (call.kind() == CodeAction.Kind.UNRECOGNIZED) {
                        walk.addUnrecognized(call, call.condition());
                    } else {
                        walk.addCall(call, call.condition(), null, true);
                    }
                }
            }
        }
    }

    private List<OutsideCall> outside(Set<String> services, Set<String> known) {
        List<OutsideCall> result = new ArrayList<>();
        Set<String> seen = new HashSet<>(known);
        for (String service : services) {
            Map<String, String> reached = startsByCall(service);
            for (CodeAction call : code.get(service).calls()) {
                String key = key(service, call);
                if (call.kind() != CodeAction.Kind.DATABASE && reached.containsKey(key) && seen.add(key)) {
                    result.add(new OutsideCall(service, label(call), reached.get(key), call.evidence()));
                }
            }
            for (HttpCall call : code.get(service).unusedClientCalls()) {
                result.add(new OutsideCall(service, call.method() + " " + call.path(), null, call.evidence()));
            }
            starts.stream().filter(s -> s.kind() == StartKind.TOPIC && s.serviceId().equals(service))
                .filter(s -> seen.add(key(StepKind.CONSUME, service, s.path(), s.evidence())))
                .forEach(s -> result.add(new OutsideCall(service, s.path(), s.id(), s.evidence())));
        }
        return result;
    }

    private Map<String, String> startsByCall(String service) {
        CodeIndex index = code.get(service);
        Map<String, String> result = new HashMap<>();
        for (FlowStart start : starts) {
            if (start.serviceId().equals(service) && start.javaMethod() != null) {
                List<String> methods = index.startMethods(start.evidence().file(), start.javaMethod()).stream()
                    .flatMap(m -> start.kind() == StartKind.HTTP
                        ? Stream.concat(index.method(m).beforeEndpoint().stream(), Stream.of(m)) : Stream.of(m)).toList();
                index.callsFrom(methods).forEach(c -> result.putIfAbsent(key(service, c), start.id()));
            }
        }
        return result;
    }

    private String key(String service, CodeAction call) {
        return key(stepKind(call), target(service, call), label(call), call.evidence());
    }

    private static String key(StepKind kind, String to, String label, Evidence evidence) {
        return kind + " " + to + " " + label + " " + evidence.file() + ":" + evidence.line();
    }

    @SafeVarargs
    private static Set<String> keys(List<TracedStep>... steps) {
        Set<String> result = new HashSet<>();
        flatten(steps).forEach(s -> result.add(key(s.kind(), s.to(), s.label(), s.evidence())));
        return result;
    }

    @SafeVarargs
    private static Stream<TracedStep> flatten(List<TracedStep>... steps) {
        return Stream.of(steps).flatMap(List::stream).flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }

    private static StepKind stepKind(CodeAction call) {
        return switch (call.kind()) {
            case HTTP -> StepKind.HTTP;
            case DATABASE -> StepKind.DATABASE;
            case PUBLISH -> StepKind.PUBLISH;
            default -> StepKind.INTERNAL;
        };
    }

    private static String label(CodeAction call) {
        return call.http() == null ? call.label() : call.http().method() + " " + call.http().path();
    }

    private static String both(String outer, String inner) {
        return outer == null || outer.equals(inner) ? inner : inner == null ? outer : outer + " && " + inner;
    }

    private static String implementation(String method) {
        return "działa implementacja " + method.replaceFirst("^(?:\\w+\\.)*(?=\\w+\\.[\\w<>]+\\()", "");
    }

    private static String methodName(String method) {
        return method.replaceFirst("\\(.*$", "").replaceFirst("^.*\\.", "");
    }

    private Optional<Relation> userRelation(String element) {
        return model.relations().stream().filter(r -> r.to().equals(element)
            && model.infra().stream().anyMatch(n -> n.id().equals(r.from()) && Roles.ACTOR.equalsIgnoreCase(n.role()))).findFirst();
    }

    private List<FlowStart> endpoints(String service, String method, String path) {
        List<FlowStart> matching = starts.stream().filter(s -> s.kind() == StartKind.HTTP && s.serviceId().equals(service)
            && EndpointMatcher.matches(method, path, s.method(), s.path())).toList();
        int best = matching.stream().mapToInt(s -> EndpointMatcher.specificity(path, s.path())).max().orElse(0);
        List<FlowStart> closest = matching.stream().filter(s -> EndpointMatcher.specificity(path, s.path()) == best).toList();
        List<FlowStart> named = closest.stream().filter(s -> !s.method().equals(Endpoint.ANY_METHOD)).toList();
        return named.isEmpty() ? closest : named;
    }

    private String missing(String element, String method, String path) {
        return code.containsKey(element) && endpoints(element, method, path).isEmpty()
            && entryPaths.forward(element, path).isEmpty() ? NO_ENDPOINT : null;
    }

    private String target(String service, CodeAction call) {
        return switch (call.kind()) {
            case HTTP -> element(call.http().targetHost());
            case DATABASE -> database(service, call.storeType());
            case PUBLISH -> broker().orElse(service);
            default -> service;
        };
    }

    private String element(String host) {
        boolean known = model.services().stream().anyMatch(s -> s.serviceId().equals(host))
            || model.infra().stream().anyMatch(n -> n.id().equals(host));
        return known ? host : aliases.getOrDefault(host.toLowerCase(Locale.ROOT), host);
    }

    private Optional<String> broker() {
        return model.infra().stream().filter(n -> Roles.BROKER.equalsIgnoreCase(n.role())).map(InfraNode::id).findFirst();
    }

    private String database(String service, String storeType) {
        List<DataStore> stores = model.services().stream().filter(s -> s.serviceId().equals(service))
            .map(ServiceContract::stores).flatMap(List::stream).toList();
        String wanted = storeType.contains("Mongo") ? "mongodb" : storeType.contains("Redis") ? "redis" : "";
        return stores.stream().filter(s -> wanted.isEmpty()
                ? !s.type().equals("mongodb") && !s.type().equals("redis") : s.type().equals(wanted)).findFirst()
            .or(() -> stores.size() == 1 ? Optional.of(stores.getFirst()) : Optional.empty())
            .map(s -> element(s.host()))
            .filter(id -> model.infra().stream().anyMatch(n -> n.id().equals(id))).orElse(service);
    }
}
