package com.archdiagram.analysis;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.agent.FlowAgents;
import com.archdiagram.agent.InfraAgent;
import com.archdiagram.agent.InfraAgentRunner;
import com.archdiagram.agent.OwnerAgent;
import com.archdiagram.agent.OwnerAgentRunner;
import com.archdiagram.agent.OwnerFindings;
import com.archdiagram.agent.ParallelAgentRunner;
import com.archdiagram.agent.PublishGapAnswer;
import com.archdiagram.agent.ReadScope;
import com.archdiagram.analysis.ProgressListener.Status;
import com.archdiagram.agent.ServiceExperts;
import com.archdiagram.change.ChangeService;
import com.archdiagram.chat.ChangeConversation;
import com.archdiagram.diagram.PlantUmlDiagramWriter;
import com.archdiagram.diagram.StructurizrDiagramGenerator;
import com.archdiagram.flow.EntryPaths;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowStarts;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.linker.ContractLinker;
import com.archdiagram.linker.GapAnswerer;
import com.archdiagram.linker.ParserFacts;
import com.archdiagram.linker.PublishedPort;
import com.archdiagram.llm.LlmConfig;
import com.archdiagram.llm.OpenAiModelFactory;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.InfraContract;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.RouteRule;
import com.archdiagram.model.ServiceContract;
import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.ComposeService;
import com.archdiagram.parser.compose.DockerComposeParser;
import com.archdiagram.parser.infra.InfraFactsParser;
import com.archdiagram.parser.java.CodeIndex;
import com.archdiagram.parser.java.JavaFacts;
import com.archdiagram.parser.java.JavaFactsParser;
import com.archdiagram.parser.java.JavaStart;
import com.archdiagram.parser.properties.ApplicationPropertiesParser;
import com.archdiagram.parser.properties.SpringConfig;
import com.archdiagram.parser.spring.SpringCloudFacts;
import com.archdiagram.parser.spring.SpringCloudParser;
import com.archdiagram.scanner.DetectedService;
import com.archdiagram.scanner.RepoScanner;
import com.archdiagram.scanner.ServiceDetector;
import com.archdiagram.secrets.SecretMasker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.structurizr.Workspace;
import dev.langchain4j.model.chat.ChatModel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Cala analiza jednego repozytorium: klonowanie, parsery, agenci, linker i diagramy. */
public final class AnalysisService {

    public record Llm(String modelName, ChatModel chatModel, ChatModel reasoningModel, ChatModel leadModel) {

        public Llm(String modelName, ChatModel chatModel) {
            this(modelName, chatModel, chatModel, chatModel);
        }

        public static Llm of(LlmConfig config) {
            return new Llm(config.modelName(), OpenAiModelFactory.create(config), OpenAiModelFactory.createReasoning(config),
                OpenAiModelFactory.createLead(config));
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int AGENT_ATTEMPTS = 2;
    private static final List<String> COMPOSE_NAMES = List.of("docker-compose.yml", "docker-compose.yaml",
        "compose.yaml", "compose.yml");

    private final Supplier<Llm> llmSupplier;
    private final AgentCache cache;

    public AnalysisService(Supplier<Llm> llmSupplier, AgentCache cache) {
        this.llmSupplier = llmSupplier;
        this.cache = cache;
    }

    public static AnalysisService createDefault() {
        return new AnalysisService(() -> Llm.of(LlmConfig.fromEnvironment()), new AgentCache(appDir().resolve("cache")));
    }

    public static Path appDir() {
        return Path.of(System.getProperty("user.home"), ".archdiagram");
    }

    public AnalysisResult analyze(AnalysisRequest request, ProgressListener progress) {
        Path repoDir = request.outDir().resolve("repo");
        RepoScanner scanner = new RepoScanner();
        String sha = step(progress, "Klonowanie repozytorium", () -> {
            scanner.cloneAtCommit(request.repoUrl(), request.commitSha(), repoDir);
            return scanner.headSha(repoDir);
        }, s -> "commit " + s.substring(0, 7));
        return analyzeRepository(repoDir, systemName(request.repoUrl(), sha), request.outDir(), request.useCache(), progress);
    }

    public AnalysisResult analyzeRepository(Path repoDir, String system, Path outDir, boolean useCache, ProgressListener progress) {
        ParsedRepository parsed = step(progress, "Skaner i parsery", () -> parse(repoDir),
            p -> "mikroserwisy: " + p.services().size() + ", infrastruktura: " + p.infraNodes().size());

        List<String> agentWarnings = Collections.synchronizedList(new ArrayList<>());
        AgentResults agents = runAgents(repoDir, parsed, useCache, progress, agentWarnings);

        ArchitectureModel model = step(progress, "Linker kontraktów", () -> {
            ArchitectureModel linked = new ContractLinker(repoDir, agents.gapAnswerer())
                .link(system, agents.services(), agents.infra(), parsed.facts());
            List<String> warnings = new ArrayList<>(agentWarnings);
            warnings.addAll(linked.warnings());
            return new ArchitectureModel(linked.system(), linked.services(), linked.infra(), linked.relations(), warnings);
        }, m -> "połączenia: " + m.relations().size() + ", ostrzeżenia: " + m.warnings().size());

        return step(progress, "Diagramy", () -> {
            Path diagramsDir = outDir.resolve("diagrams");
            Path modelFile = outDir.resolve("architecture-model.json");
            ArchitectureModelJson.write(model, modelFile);
            Workspace workspace = new StructurizrDiagramGenerator().build(model);
            List<Path> files = new ArrayList<>(List.of(modelFile));
            files.addAll(new PlantUmlDiagramWriter().write(workspace, diagramsDir));
            Map<String, Evidence> composeEvidence = new LinkedHashMap<>();
            parsed.compose().services().forEach(s -> composeEvidence.put(s.name(), s.evidence()));
            EntryPaths entryPaths = entryPaths(parsed, model);
            List<FlowStart> starts = new FlowStarts(entryPaths).find(parsed.starts());
            FlowTracer tracer = new FlowTracer(model, starts, parsed.code(), entryPaths, parsed.facts().aliases());
            Map<String, Path> modules = parsed.detected().stream()
                .collect(Collectors.toMap(DetectedService::serviceId, DetectedService::moduleDir));
            FlowService flows = new FlowService(model, starts, tracer, () -> {
                Llm llm = llmSupplier.get();
                return new FlowAgents(llm.modelName(), llm.chatModel(), llm.reasoningModel(), cache, useCache, repoDir, modules);
            });
            ChangeService changes = new ChangeService(model, repoDir, starts, tracer, flows::today);
            Function<Llm, ServiceExperts> experts = llm -> new ServiceExperts(llm.modelName(), llm.reasoningModel(), cache,
                useCache, repoDir, modules, parsed.infraScope());
            return new AnalysisResult(model, repoDir, workspace, composeEvidence, starts, tracer, flows, changes,
                () -> experts.apply(llmSupplier.get()), listener -> {
                    Llm llm = llmSupplier.get();
                    return new ChangeConversation(model, starts, flows, changes, experts.apply(llm), llm.leadModel(), listener);
                }, files);
        }, r -> "HLD: " + r.workspace().getViews().getViews().size());
    }

    private static EntryPaths entryPaths(ParsedRepository parsed, ArchitectureModel model) {
        Set<String> actors = model.infra().stream().filter(n -> Roles.ACTOR.equalsIgnoreCase(n.role()))
            .map(InfraNode::id).collect(Collectors.toSet());
        Set<String> entryPoints = model.relations().stream().filter(r -> actors.contains(r.from()))
            .map(Relation::to).collect(Collectors.toSet());
        return new EntryPaths(parsed.routes(), entryPoints, parsed.facts().aliases());
    }

    private record ParsedRepository(ComposeFile compose, List<DetectedService> detected, List<ServiceContract> services,
        ParserFacts facts, List<RouteRule> routes, Map<String, List<JavaStart>> starts,
        Map<String, CodeIndex> code, ReadScope infraScope) {

        List<InfraNode> infraNodes() {
            return facts.infraNodes();
        }
    }

    private ParsedRepository parse(Path repoDir) {
        Path composeFile = findDockerCompose(repoDir).orElseThrow(() -> new IllegalStateException(
            "W repozytorium nie ma pliku docker-compose (" + String.join(", ", COMPOSE_NAMES)
                + "), a od niego zaczyna się analiza."));
        ComposeFile compose = new DockerComposeParser().parseInRepo(repoDir, composeFile);
        List<DetectedService> detected = new ServiceDetector().detect(repoDir, composeFile, compose);
        Set<String> serviceIds = detected.stream().map(DetectedService::serviceId).collect(Collectors.toSet());

        List<ServiceContract> services = new ArrayList<>();
        Map<String, SpringCloudFacts> cloud = new LinkedHashMap<>();
        Map<String, SpringConfig> configs = new LinkedHashMap<>();
        Map<String, List<JavaStart>> starts = new LinkedHashMap<>();
        Map<String, CodeIndex> code = new LinkedHashMap<>();
        for (DetectedService service : detected) {
            SpringConfig config = SpringConfig.load(repoDir, service.moduleDir(), compose.service(service.serviceId()).environment());
            JavaFacts java = new JavaFactsParser().parse(repoDir, service.moduleDir(), config);
            SpringCloudFacts facts = new SpringCloudParser().parse(service.serviceId(), repoDir, service.moduleDir(), config, java);
            cloud.put(service.serviceId(), facts);
            configs.put(service.serviceId(), config);
            if (!Roles.isSupport(facts.role())) {
                starts.put(service.serviceId(), java.starts());
                code.put(service.serviceId(), java.code());
            }
            List<String> problems = new ArrayList<>(config.problems());
            problems.addAll(java.problems());
            services.add(new ServiceContract(service.serviceId(), null, java.exposes(), java.calls(), java.publishes(),
                java.consumes(), new ApplicationPropertiesParser().parse(config), List.of(), problems, facts.role()));
        }

        InfraFactsParser infraParser = new InfraFactsParser(repoDir, composeFile.getParent(), compose, serviceIds);
        List<ComposeService> containers = compose.services().stream().filter(s -> !serviceIds.contains(s.name())).toList();
        List<InfraNode> infraNodes = containers.stream()
            .map(s -> new InfraNode(s.name(), infraParser.role(s),
                s.image() != null ? s.image() : "build: " + s.buildContext(), s.evidence()))
            .toList();
        List<RouteRule> routes = new ArrayList<>(infraParser.routes());
        cloud.values().forEach(c -> routes.addAll(c.routes()));
        routes.addAll(defaultGatewayRoutes(cloud, configs));
        ParserFacts facts = new ParserFacts(infraNodes, publishedPorts(compose),
            routes.stream().map(RouteRule::route).toList(),
            cloud.values().stream().flatMap(c -> c.links().stream()).toList(), aliases(compose, cloud));

        Path composeDir = composeFile.getParent();
        List<Path> infraFiles = new ArrayList<>(composeDir.equals(repoDir) ? List.of(composeFile) : List.of(composeDir));
        containers.forEach(c -> infraFiles.addAll(infraParser.configPaths(c)));
        return new ParsedRepository(compose, detected, services, facts, routes, starts, code,
            new ReadScope(repoDir, infraFiles, detected.stream().map(DetectedService::moduleDir).toList()));
    }

    private static List<RouteRule> defaultGatewayRoutes(Map<String, SpringCloudFacts> cloud,
                                                        Map<String, SpringConfig> configs) {
        List<RouteRule> routes = new ArrayList<>();
        cloud.forEach((gateway, facts) -> {
            if (facts.defaultRoutes() != null) {
                cloud.forEach((id, target) -> {
                    if (target.role() == null && target.registered()) {
                        String name = target.applicationName() == null ? id : target.applicationName();
                        routes.add(SpringCloudParser.defaultRule(gateway, configs.get(gateway), name, id, facts.defaultRoutes()));
                    }
                });
            }
        });
        return routes;
    }

    private static Map<String, String> aliases(ComposeFile compose, Map<String, SpringCloudFacts> cloud) {
        Map<String, String> aliases = new LinkedHashMap<>();
        cloud.forEach((id, facts) -> {
            if (facts.applicationName() != null) {
                aliases.putIfAbsent(facts.applicationName().toLowerCase(Locale.ROOT), id);
            }
        });
        compose.services().forEach(s -> s.aliases().forEach(a -> aliases.putIfAbsent(a.toLowerCase(Locale.ROOT), s.name())));
        return aliases;
    }

    private Optional<Path> findDockerCompose(Path repoDir) {
        try (Stream<Path> walk = Files.walk(repoDir)) {
            return walk
                .filter(p -> p.getFileName() != null && COMPOSE_NAMES.contains(p.getFileName().toString()))
                .filter(Files::isRegularFile)
                .min(Comparator.comparingInt(Path::getNameCount)
                    .thenComparing(p -> COMPOSE_NAMES.indexOf(p.getFileName().toString())).thenComparing(p -> p));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static List<PublishedPort> publishedPorts(ComposeFile compose) {
        return compose.services().stream()
            .flatMap(s -> s.ports().stream()
                .filter(p -> p.hostPort() != null)
                .map(p -> new PublishedPort(s.name(), p.hostPort() + ":" + p.containerPort(), p.evidence())))
            .toList();
    }

    static String systemName(String repoUrl, String commitSha) {
        String path = repoUrl.replaceFirst("/+$", "").replaceFirst("\\.git$", "");
        String[] parts = path.split("[/:]");
        String name = parts.length < 2 ? path : parts[parts.length - 2] + "/" + parts[parts.length - 1];
        return name + " @ " + commitSha;
    }

    private record AgentResults(List<ServiceContract> services, InfraContract infra, GapAnswerer gapAnswerer) {
    }

    private AgentResults runAgents(Path repoDir, ParsedRepository parsed, boolean useCache, ProgressListener progress,
                                   List<String> warnings) {
        InfraContract noInfra = new InfraContract(List.of(), List.of(), List.of());
        Llm llm;
        try {
            llm = llmSupplier.get();
        } catch (IllegalStateException e) {
            parsed.services().forEach(s -> progress.update(agentStep(s.serviceId()), Status.SKIPPED, "brak dostępu do LLM"));
            progress.update(agentStep("infra"), Status.SKIPPED, "brak dostępu do LLM");
            warnings.add("Agenci LLM nie zostali uruchomieni, model powstał z samych faktów parsera. " + e.getMessage());
            return new AgentResults(parsed.services(), noInfra, null);
        }

        String elementNames = elementNames(parsed);
        OwnerFindings noFindings = new OwnerFindings(null, List.of(), List.of());
        Map<String, OwnerAgentRunner> owners = new LinkedHashMap<>();
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < parsed.services().size(); i++) {
            ServiceContract facts = parsed.services().get(i);
            if (Roles.isSupport(facts.role())) {
                progress.update(agentStep(facts.serviceId()), Status.SKIPPED, "serwis pomocniczy: " + facts.role());
                tasks.add(() -> noFindings);
                continue;
            }
            Path moduleDir = parsed.detected().get(i).moduleDir();
            OwnerAgentRunner runner = new OwnerAgentRunner(facts.serviceId(), llm.chatModel(), repoDir, moduleDir);
            owners.put(facts.serviceId(), runner);
            String factsJson = maskedJson(facts);
            tasks.add(() -> runAgent(facts.serviceId(), OwnerFindings.class,
                () -> AgentCache.key(OwnerAgent.class, moduleDir, llm.modelName(), relative(repoDir, moduleDir),
                    facts.serviceId(), factsJson, elementNames),
                () -> runner.enrich(factsJson, elementNames),
                noFindings, useCache, progress, warnings));
        }
        if (parsed.infraNodes().isEmpty()) {
            progress.update(agentStep("infra"), Status.SKIPPED, "brak kontenerów infrastruktury");
            tasks.add(() -> noInfra);
        } else {
            InfraAgentRunner infraRunner = new InfraAgentRunner(llm.chatModel(), parsed.infraScope());
            String composeJson = maskedJson(parsed.compose());
            String infraNames = parsed.infraNodes().stream().map(InfraNode::id).collect(Collectors.joining(", "));
            String knownRoutes = parsed.facts().routes().stream().map(r -> r.from() + " -> " + r.targetHost())
                .distinct().collect(Collectors.joining(", "));
            tasks.add(() -> runAgent("infra", InfraContract.class,
                () -> AgentCache.key(InfraAgent.class, parsed.infraScope(), llm.modelName(), composeJson, infraNames, knownRoutes),
                () -> infraRunner.analyze(composeJson, infraNames, knownRoutes), noInfra, useCache, progress, warnings));
        }

        List<Object> results = ParallelAgentRunner.runAll(tasks);

        List<ServiceContract> enriched = new ArrayList<>();
        for (int i = 0; i < parsed.services().size(); i++) {
            ServiceContract s = parsed.services().get(i);
            OwnerFindings f = (OwnerFindings) results.get(i);
            List<String> unresolved = new ArrayList<>(s.unresolved());
            unresolved.addAll(f.unresolved());
            enriched.add(new ServiceContract(s.serviceId(), f.responsibility(), s.exposes(),
                mergedCalls(s, f, parsed), s.publishes(), s.consumes(), s.stores(), List.of(),
                unresolved, s.role()));
        }
        GapAnswerer gapAnswerer = (serviceId, topic, question) -> {
            OwnerAgentRunner runner = owners.get(serviceId);
            if (runner == null) {
                return Optional.empty();
            }
            try {
                PublishGapAnswer answer = runner.answerPublishGap(question);
                return answer.resolved()
                    ? Optional.of(new GapAnswerer.Answer(answer.payloadType(), answer.evidence())) : Optional.empty();
            } catch (RuntimeException e) {
                warnings.add("Agent " + serviceId + " nie odpowiedział na pytanie linkera: " + rootMessage(e));
                return Optional.empty();
            }
        };
        return new AgentResults(enriched,
            withinItsArea((InfraContract) results.get(results.size() - 1), parsed), gapAnswerer);
    }

    private static String elementNames(ParsedRepository parsed) {
        Map<String, String> roles = new LinkedHashMap<>();
        parsed.services().forEach(s -> roles.put(s.serviceId(), s.role() == null ? "mikroserwis" : s.role()));
        parsed.infraNodes().forEach(n -> roles.put(n.id(), n.role() == null ? n.technology() : n.role()));
        return parsed.compose().services().stream().map(ComposeService::name)
            .map(name -> name + " (" + roles.get(name) + ")").collect(Collectors.joining(", "));
    }

    private static List<HttpCall> mergedCalls(ServiceContract service, OwnerFindings found, ParsedRepository parsed) {
        Map<String, String> aliases = parsed.facts().aliases();
        Set<String> known = service.calls().stream().map(c -> elementId(c.targetHost(), aliases)).collect(Collectors.toSet());
        parsed.services().stream().filter(s -> Roles.isSupport(s.role())).forEach(s -> known.add(s.serviceId()));
        known.add(service.serviceId());
        List<HttpCall> calls = new ArrayList<>(service.calls());
        found.calls().stream().filter(c -> !known.contains(elementId(c.targetHost(), aliases))).forEach(calls::add);
        return calls;
    }

    private static String elementId(String name, Map<String, String> aliases) {
        return name == null ? "" : aliases.getOrDefault(name.toLowerCase(Locale.ROOT), name);
    }

    private static InfraContract withinItsArea(InfraContract infra, ParsedRepository parsed) {
        Set<String> containers = parsed.infraNodes().stream().map(InfraNode::id).collect(Collectors.toSet());
        Set<String> services = parsed.services().stream().map(ServiceContract::serviceId).collect(Collectors.toSet());
        return new InfraContract(
            infra.nodes().stream().filter(n -> containers.contains(n.id()) || Roles.ACTOR.equalsIgnoreCase(n.role())).toList(),
            infra.routes().stream().filter(r -> !services.contains(r.from())).toList(),
            infra.unresolved());
    }

    private <T> T runAgent(String agentId, Class<T> type, Supplier<String> cacheKey, Supplier<T> call, T fallback,
                           boolean useCache, ProgressListener progress, List<String> warnings) {
        String step = agentStep(agentId);
        progress.update(step, Status.RUNNING, "");
        try {
            String key = cacheKey.get();
            Optional<T> cached = useCache ? cache.read(key, type) : Optional.empty();
            if (cached.isPresent()) {
                progress.update(step, Status.DONE, "zapisana odpowiedź, kod bez zmian");
                return cached.get();
            }
            T answer = callWithRetry(call, step, progress);
            cache.write(key, answer);
            progress.update(step, Status.DONE, "");
            return answer;
        } catch (RuntimeException e) {
            progress.update(step, Status.FAILED, rootMessage(e));
            warnings.add("Agent " + agentId + " zakończył się błędem, użyto samych faktów parsera: " + rootMessage(e));
            return fallback;
        }
    }

    private static <T> T callWithRetry(Supplier<T> call, String step, ProgressListener progress) {
        for (int attempt = 1; ; attempt++) {
            try {
                T answer = call.get();
                if (answer == null) {
                    throw new IllegalStateException("pusta odpowiedź modelu");
                }
                return answer;
            } catch (RuntimeException e) {
                if (attempt == AGENT_ATTEMPTS) {
                    throw e;
                }
                progress.update(step, Status.RUNNING, "ponowna próba");
            }
        }
    }

    private static String agentStep(String agentId) {
        return "Agent " + agentId;
    }

    private static String relative(Path repoDir, Path dir) {
        return repoDir.toAbsolutePath().normalize().relativize(dir.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private static String maskedJson(Object value) {
        return SecretMasker.maskJson(JSON.valueToTree(value)).toString();
    }

    private static <T> T step(ProgressListener progress, String name, Supplier<T> work,
                              Function<T, String> summary) {
        progress.update(name, Status.RUNNING, "");
        try {
            T result = work.get();
            progress.update(name, Status.DONE, summary.apply(result));
            return result;
        } catch (RuntimeException e) {
            progress.update(name, Status.FAILED, rootMessage(e));
            throw e;
        }
    }

    public static String rootMessage(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause.getMessage() != null && cause.getMessage().contains("api_key_spend_limit_exceeded")) {
            return "klucz API osiągnął ustawiony na nim limit wydatków";
        }
        if (cause.getMessage() != null && cause.getMessage().contains("insufficient_quota")) {
            return "na koncie dostawcy LLM skończyły się środki";
        }
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    }
}
