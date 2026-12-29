package com.archdiagram.flow;

import com.archdiagram.agent.FlowAgents;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.diagram.FlowDiagramGenerator;
import com.archdiagram.diagram.NamedSequenceDiagram;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Endpoint;
import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.secrets.SecretMasker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Wspolne wejscie do "Znajdz flow" dla CLI i okna: pytanie albo nazwa, wybor poczatku, sledzenie i diagram. */
public final class FlowService {

    public record DrawnFlow(TracedFlow flow, Map<String, String> descriptions, Map<String, CheckAnswer> checks,
        Map<String, Decision> decisions, String problem, NamedSequenceDiagram diagram) {
    }

    public record Decision(TracedStep step, boolean belongs) {
    }

    private static final int MAX_CHOICES = 3;
    private static final int MAX_CODE_LINES = 5;

    private static final int MAX_DESCRIBED = 150;

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final List<FlowStart> starts;
    private final FlowTracer tracer;
    private final FlowDiagramGenerator generator;
    private final Supplier<FlowAgents> agents;
    private final Map<String, Map<String, Boolean>> decided = new ConcurrentHashMap<>();

    public FlowService(ArchitectureModel model, List<FlowStart> starts, FlowTracer tracer, Supplier<FlowAgents> agents) {
        this.agents = agents;
        this.starts = starts;
        this.tracer = tracer;
        this.generator = new FlowDiagramGenerator(model);
    }

    public String llmProblem() {
        try {
            agents.get();
            return null;
        } catch (RuntimeException e) {
            return AnalysisService.rootMessage(e);
        }
    }

    public List<FlowStart> find(String name) {
        List<FlowStart> found = named(name);
        return !found.isEmpty() ? found
            : named(name.strip().replaceFirst("(?i)^(GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\\s", Endpoint.ANY_METHOD + " "));
    }

    private List<FlowStart> named(String name) {
        String wanted = name.strip().replaceAll("\\s+", " ");
        List<Function<FlowStart, String>> names = List.of(FlowStart::id,
            s -> s.externalPath() == null ? "" : s.method() + " " + s.externalPath(),
            s -> s.kind() == StartKind.HTTP ? s.method() + " " + s.path() : "");
        return names.stream()
            .flatMap(n -> Stream.of(
                starts.stream().filter(s -> n.apply(s).equals(wanted)).toList(),
                starts.stream().filter(s -> normalize(n.apply(s)).equals(normalize(wanted))).toList()))
            .filter(found -> !wanted.isEmpty() && !found.isEmpty()).findFirst().orElse(List.of());
    }

    public List<FlowStart> match(String question) {
        List<FlowStart> named = find(question);
        if (named.size() == 1 || question.isBlank() || starts.isEmpty()) {
            return named;
        }
        return withoutRepeats(agents.get().match(question.strip(), starts.stream().map(this::summaryWithCode).toList())
            .stream().map(starts::get).toList()).stream().limit(MAX_CHOICES).toList();
    }

    public List<FlowStart> ownInsteadOf(FlowStart start) {
        return start.kind() != StartKind.HTTP || start.javaMethod() != null ? List.of() : starts.stream()
            .filter(s -> s.javaMethod() != null && s.serviceId().equals(start.serviceId())
                && Objects.equals(s.method(), start.method())).toList();
    }

    private List<FlowStart> withoutRepeats(List<FlowStart> found) {
        if (found.size() < 2) {
            return found;
        }
        List<FlowStart> own = found.stream().filter(s -> s.javaMethod() != null || found.stream().noneMatch(o ->
            o.javaMethod() != null && o.serviceId().equals(s.serviceId()) && Objects.equals(o.method(), s.method()))).toList();
        return own.stream().filter(s -> own.stream().noneMatch(o -> o != s && passesThrough(o, s))).toList();
    }

    private boolean passesThrough(FlowStart outer, FlowStart inner) {
        return inner.kind() == StartKind.HTTP && flatten(tracer.trace(outer).steps())
            .filter(s -> s.kind() == StepKind.HTTP && s.to().equals(inner.serviceId()) && !s.evidence().equals(outer.evidence()))
            .map(s -> s.label().split(" ", 2))
            .anyMatch(call -> EndpointMatcher.matches(call[0], call[1], inner.method(), inner.path()));
    }

    public TracedFlow today(FlowStart start) {
        return trace(start, Map.of()).flow();
    }

    public DrawnFlow draw(FlowStart start) {
        return drawn(trace(start, Map.of()), Map.of(), Map.of(), null);
    }

    public DrawnFlow drawDescribed(FlowStart start) {
        Traced traced = trace(start, Map.of());
        TracedFlow flow = traced.flow();
        List<TracedStep> steps = Stream.of(flow.steps(), flow.uncertain()).flatMap(FlowService::flatten)
            .limit(MAX_DESCRIBED).toList();
        if (steps.isEmpty()) {
            return drawn(traced, Map.of(), Map.of(), null);
        }
        try {
            return drawn(traced, agents.get().describe(summary(start), stepsJson(steps),
                steps.stream().map(TracedStep::id).collect(Collectors.toSet())), Map.of(), null);
        } catch (RuntimeException e) {
            return drawn(traced, Map.of(), Map.of(), AnalysisService.rootMessage(e));
        }
    }

    public DrawnFlow check(DrawnFlow drawn, String stepId) {
        TracedFlow flow = drawn.flow();
        TracedStep step = flow.uncertain().stream().filter(s -> s.id().equals(stepId)).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("nie ma niepewnego wywołania " + stepId));
        CheckAnswer answer = isTool(step)
            ? CheckAnswer.undecidable("o użyciu narzędzia decyduje model w trakcie rozmowy")
            : agents.get().check(step.from(), summary(flow.start()), entry(flow, step.from()), step.kind() + " " + step.label(),
                Stream.of(step.evidence(), step.callSite()).filter(Objects::nonNull).toList());
        Map<String, CheckAnswer> checks = new LinkedHashMap<>(drawn.checks());
        checks.put(stepId, answer);
        return drawn(new Traced(switch (answer.verdict()) {
            case BELONGS -> flow.confirm(step, Certainty.CONFIRMED_BY_AGENT);
            case NOT_IN_FLOW -> flow.reject(step, answer.reason());
            case UNDECIDABLE -> flow;
        }, drawn.decisions()), drawn.descriptions(), checks, drawn.problem());
    }

    public DrawnFlow decide(DrawnFlow drawn, String stepId, Boolean belongs) {
        boolean known = belongs == null ? drawn.decisions().containsKey(stepId)
            : drawn.flow().uncertain().stream().anyMatch(s -> s.id().equals(stepId));
        if (!known) {
            throw new IllegalArgumentException("nie ma niepewnego wywołania " + stepId);
        }
        FlowStart start = drawn.flow().start();
        Map<String, Boolean> decisions = decided.computeIfAbsent(start.id(), id -> new ConcurrentHashMap<>());
        if (belongs == null) {
            decisions.remove(stepId);
        } else {
            decisions.put(stepId, belongs);
        }
        return drawn(trace(start, drawn.checks()), drawn.descriptions(), drawn.checks(), drawn.problem());
    }

    private record Traced(TracedFlow flow, Map<String, Decision> decisions) {
    }

    private Traced trace(FlowStart start, Map<String, CheckAnswer> checks) {
        TracedFlow flow = tracer.trace(start);
        Map<String, Boolean> mine = decided.getOrDefault(start.id(), Map.of());
        Map<String, Decision> decisions = new LinkedHashMap<>();
        List<TracedStep> uncertain = flow.uncertain();
        for (boolean belongs : new boolean[] {false, true}) {
            for (TracedStep original : uncertain) {
                Boolean decision = mine.get(original.id());
                CheckAnswer check = checks.get(original.id());
                Boolean result = decision != null ? decision : check == null || check.verdict() == Verdict.UNDECIDABLE ? null
                    : (Boolean) (check.verdict() == Verdict.BELONGS);
                if (decision != null) {
                    decisions.put(original.id(), new Decision(original, decision));
                }
                if (result == null || result != belongs) {
                    continue;
                }
                TracedStep step = flow.uncertain().stream().filter(s -> s.id().equals(original.id())).findFirst().orElseThrow();
                flow = belongs ? flow.confirm(step, decision != null ? Certainty.CONFIRMED_BY_ARCHITECT : Certainty.CONFIRMED_BY_AGENT)
                    : flow.reject(step, decision != null ? OutsideCall.BY_ARCHITECT : check.reason());
            }
        }
        return new Traced(flow, decisions);
    }

    static boolean isTool(TracedStep step) {
        return step.condition() != null && step.condition().contains(FlowTracer.TOOL_CONDITION);
    }

    private static String entry(TracedFlow flow, String service) {
        FlowStart start = flow.start();
        if (start.serviceId().equals(service)) {
            return summary(start) + " | " + start.evidence().file().replaceFirst("^.*/", "") + ":" + start.evidence().line();
        }
        String calls = Stream.of(flow.steps(), flow.uncertain()).flatMap(FlowService::flatten)
            .filter(s -> s.to().equals(service) && !s.from().equals(service))
            .map(s -> (s.kind() == StepKind.CONSUME ? "wiadomość z topiku " : "żądanie ") + s.label())
            .distinct().collect(Collectors.joining(", "));
        return calls.isEmpty() ? "nieznane" : calls;
    }

    private DrawnFlow drawn(Traced traced, Map<String, String> descriptions, Map<String, CheckAnswer> checks, String problem) {
        TracedFlow flow = traced.flow();
        return new DrawnFlow(flow, descriptions, checks, traced.decisions(), problem, generator.generate(fileName(flow.start()), flow, descriptions));
    }

    private static Stream<TracedStep> flatten(List<TracedStep> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }

    public static String summary(FlowStart start) {
        return start.id()
            + (start.externalPath() == null ? "" : " | adres dla użytkownika: " + start.method() + " " + start.externalPath())
            + " | " + (start.javaMethod() == null ? "wbudowany endpoint Spring Data REST" : "metoda: " + start.javaMethod());
    }

    private String summaryWithCode(FlowStart start) {
        String code = tracer.insideStart(start).stream().limit(MAX_CODE_LINES)
            .map(e -> SecretMasker.maskLine(e.file(), e.snippet())).collect(Collectors.joining(" "));
        return summary(start) + (code.isEmpty() ? "" : " | kod: " + code);
    }

    private static String stepsJson(List<TracedStep> steps) {
        ArrayNode array = JSON.createArrayNode();
        for (TracedStep step : steps) {
            ObjectNode node = array.addObject().put("id", step.id()).put("od", step.from()).put("do", step.to())
                .put("rodzaj", step.kind().name()).put("podpis", SecretMasker.maskLine("x.java", step.label()));
            if (step.condition() != null) {
                node.put("warunek", SecretMasker.maskLine("x.java", step.condition()));
            }
            ArrayNode code = node.putArray("kod");
            Stream.of(step.evidence(), step.callSite()).filter(Objects::nonNull)
                .forEach(e -> code.add(SecretMasker.maskLine(e.file(), e.snippet())));
        }
        return array.toString();
    }

    public List<Path> write(DrawnFlow drawn, Path dir) {
        Path diagram = dir.resolve(drawn.diagram().key() + ".mmd");
        Path flow = dir.resolve(drawn.diagram().key() + ".json");
        try {
            Files.createDirectories(dir);
            Files.writeString(diagram, drawn.diagram().mermaidText(), StandardCharsets.UTF_8);
            ObjectNode content = JSON.valueToTree(drawn.flow());
            content.set("descriptions", JSON.valueToTree(drawn.descriptions()));
            content.set("checks", JSON.valueToTree(drawn.checks()));
            content.set("decisions", JSON.valueToTree(drawn.decisions()));
            Files.writeString(flow, JSON.writeValueAsString(content), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return List.of(diagram, flow);
    }

    private String fileName(FlowStart start) {
        String name = simplified(start);
        List<String> same = starts.stream().filter(s -> simplified(s).equalsIgnoreCase(name)).map(FlowStart::id).toList();
        int position = same.indexOf(start.id());
        return position <= 0 ? name : name + "~" + (position + 1);
    }

    private static String simplified(FlowStart start) {
        return start.id().replaceAll("[^\\p{L}\\p{N}_.]+", "-").replaceAll("^[-.]+|[-.]+$", "");
    }

    private static String normalize(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("\\{[^}]*}|\\*+", "{}").replaceAll("(?<=[^ ])/$", "");
    }
}
