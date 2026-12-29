package com.archdiagram.linker;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.DataStore;
import com.archdiagram.model.DeclaredLink;
import com.archdiagram.model.Endpoint;
import com.archdiagram.model.EndpointMatcher;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Flow;
import com.archdiagram.model.FlowStep;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.InfraContract;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.Route;
import com.archdiagram.model.ServiceContract;
import com.archdiagram.model.TopicUse;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Laczy kontrakty wszystkich serwisow i infrastruktury w jeden {@link ArchitectureModel}. */
public final class ContractLinker {

    private static final int MAX_QUESTION_ROUNDS = 2;
    private static final String USER_ID = "uzytkownik";
    private static final int MAX_LABEL_ITEMS = 3;

    private final EvidenceValidator evidenceValidator;
    private final GapAnswerer gapAnswerer;

    public ContractLinker(Path repoDir, GapAnswerer gapAnswerer) {
        this.evidenceValidator = new EvidenceValidator(repoDir);
        this.gapAnswerer = gapAnswerer;
    }

    public ArchitectureModel link(String system, List<ServiceContract> services, InfraContract infra,
                                   List<InfraNode> baselineInfraNodes) {
        return link(system, services, infra, baselineInfraNodes, List.of());
    }

    public ArchitectureModel link(String system, List<ServiceContract> services, InfraContract infra,
                                   List<InfraNode> baselineInfraNodes, List<PublishedPort> publishedPorts) {
        return link(system, services, infra, ParserFacts.of(baselineInfraNodes, publishedPorts));
    }

    public ArchitectureModel link(String system, List<ServiceContract> services, InfraContract infra, ParserFacts facts) {
        List<String> warnings = new ArrayList<>();
        List<InfraNode> validInfra = mergeAndValidateInfraNodes(facts.infraNodes(), infra.nodes(), warnings);
        Elements elements = new Elements(services, validInfra, facts.aliases());
        List<ServiceContract> validServices = services.stream().map(s -> validateService(s, elements, warnings)).toList();

        List<Relation> relations = new ArrayList<>();
        linkRoutes(facts.routes(), elements, relations, warnings);

        List<Route> agentRoutes = infra.routes();
        List<PublishedPort> entryPoints = userEntryPoints(facts.publishedPorts(), validServices, elements, relations, warnings);
        if (!entryPoints.isEmpty()) {
            Set<String> agentActors = new LinkedHashSet<>(Set.of(USER_ID));
            infra.nodes().stream().filter(n -> Roles.ACTOR.equalsIgnoreCase(n.role())).forEach(n -> agentActors.add(n.id()));
            agentRoutes = agentRoutes.stream().filter(r -> !agentActors.contains(r.from())).toList();
            validInfra = new ArrayList<>(validInfra);
            validInfra.removeIf(n -> agentActors.contains(n.id()));
            validInfra.add(new InfraNode(USER_ID, Roles.ACTOR, "person", entryPoints.get(0).evidence()));
            linkUser(entryPoints, relations);
        }
        linkTopics(validServices, validInfra, relations, warnings);
        linkRoutes(agentRoutes.stream()
            .filter(r -> !isLinked(relations, elements.resolve(r.from()), elements.resolve(r.targetHost())))
            .filter(r -> evidenceNamesTarget(r, elements, warnings)).toList(), elements, relations, warnings);
        linkHttpCalls(validServices, elements, relations, warnings);
        linkDataStores(validServices, elements, relations, warnings);
        linkDeclared(facts.links(), elements, relations, warnings);

        warnings.addAll(infra.unresolved());
        validServices.forEach(s -> warnings.addAll(s.unresolved()));

        return new ArchitectureModel(system, validServices, validInfra, relations, warnings);
    }

    private static boolean evidenceNamesTarget(Route route, Elements elements, List<String> warnings) {
        boolean fromActor = USER_ID.equals(route.from())
            || elements.resolve(route.from()).map(elements::role).filter(Roles.ACTOR::equals).isPresent();
        if (fromActor || route.evidence() == null || route.targetHost() == null
            || elements.namesOf(route.targetHost()).anyMatch(name -> String.valueOf(route.evidence().snippet())
                .toLowerCase(Locale.ROOT).contains(name.toLowerCase(Locale.ROOT)))) {
            return true;
        }
        warnings.add("Pominieto trase " + route.from() + " -> " + route.targetHost() + ": dowod nie wymienia celu.");
        return false;
    }

    private static boolean isLinked(List<Relation> relations, Optional<String> from, Optional<String> to) {
        return from.isPresent() && to.isPresent()
            && relations.stream().anyMatch(r -> r.from().equals(from.get()) && r.to().equals(to.get()));
    }

    private static final class Elements {

        private final Map<String, String> roles = new LinkedHashMap<>();
        private final Map<String, String> aliases;
        private final Set<String> serviceIds = new LinkedHashSet<>();

        Elements(List<ServiceContract> services, List<InfraNode> infra, Map<String, String> aliases) {
            infra.forEach(n -> roles.put(n.id(), n.role() == null ? null : n.role().toLowerCase(Locale.ROOT)));
            services.forEach(s -> {
                roles.put(s.serviceId(), s.role());
                serviceIds.add(s.serviceId());
            });
            this.aliases = aliases;
        }

        Optional<String> resolve(String name) {
            if (name == null || roles.containsKey(name)) {
                return Optional.ofNullable(name);
            }
            return Optional.ofNullable(aliases.get(name.toLowerCase(Locale.ROOT))).filter(roles::containsKey)
                .or(() -> roles.keySet().stream().filter(name::equalsIgnoreCase).findFirst());
        }

        Stream<String> namesOf(String name) {
            Optional<String> id = resolve(name);
            return Stream.concat(Stream.concat(Stream.of(name), id.stream()), aliases.entrySet().stream()
                .filter(a -> id.isPresent() && a.getValue().equals(id.get())).map(Map.Entry::getKey));
        }

        String role(String id) {
            return roles.get(id);
        }

        boolean isService(String id) {
            return serviceIds.contains(id);
        }

        Optional<String> only(String role) {
            List<String> matching = roles.entrySet().stream().filter(e -> role.equals(e.getValue())).map(Map.Entry::getKey).toList();
            return matching.size() == 1 ? Optional.of(matching.get(0)) : Optional.empty();
        }
    }

    private List<PublishedPort> userEntryPoints(List<PublishedPort> ports, List<ServiceContract> services,
                                                 Elements elements, List<Relation> routes, List<String> warnings) {
        Set<String> stores = new LinkedHashSet<>();
        services.forEach(s -> s.stores().forEach(store -> elements.resolve(store.host()).ifPresent(stores::add)));
        List<PublishedPort> candidates = ports.stream()
            .filter(p -> elements.resolve(p.elementId()).isPresent() && !stores.contains(p.elementId()))
            .filter(p -> !Roles.isBehindTheScenes(elements.role(p.elementId())))
            .filter(p -> evidenceValidator.isValid(p.evidence()))
            .toList();
        Set<String> entries = candidates.stream().map(PublishedPort::elementId)
            .filter(id -> Roles.isEntry(elements.role(id))).collect(Collectors.toCollection(LinkedHashSet::new));
        if (entries.isEmpty()) {
            return candidates;
        }
        Set<String> behindOther = entries.stream()
            .filter(id -> routes.stream().anyMatch(r -> r.to().equals(id) && entries.contains(r.from())
                && routes.stream().noneMatch(back -> back.from().equals(id) && back.to().equals(r.from()))))
            .collect(Collectors.toSet());
        List<PublishedPort> skipped = candidates.stream().filter(p -> behindOther.contains(p.elementId())
            || elements.isService(p.elementId()) && !entries.contains(p.elementId())).toList();
        if (!skipped.isEmpty()) {
            warnings.add("Port na hoscie maja tez " + skipped.stream().map(PublishedPort::elementId).distinct()
                .collect(Collectors.joining(", ")) + ". Diagram pokazuje wejscie uzytkownika tylko przez brame lub proxy.");
        }
        return candidates.stream().filter(p -> !skipped.contains(p)).toList();
    }

    private void linkUser(List<PublishedPort> entryPoints, List<Relation> relations) {
        Map<String, List<PublishedPort>> byElement = entryPoints.stream()
            .collect(Collectors.groupingBy(PublishedPort::elementId, LinkedHashMap::new, Collectors.toList()));
        byElement.forEach((elementId, ports) -> relations.add(new Relation(USER_ID, elementId, "HTTP",
            "port " + ports.stream().map(PublishedPort::mapping).collect(Collectors.joining(", ")) + " (docker-compose)",
            ports.get(0).evidence())));
    }

    private static void addMerged(List<Relation> relations, List<Relation> found) {
        Map<String, List<Relation>> byPair = found.stream()
            .collect(Collectors.groupingBy(r -> r.from() + "\n" + r.to(), LinkedHashMap::new, Collectors.toList()));
        for (List<Relation> same : byPair.values()) {
            List<Relation> best = same.stream().filter(r -> r.protocol().equals("HTTP")).toList();
            best = best.isEmpty() ? same.subList(0, 1) : best;
            List<String> labels = best.stream().map(Relation::label).distinct().toList();
            String label = String.join(", ", labels.subList(0, Math.min(MAX_LABEL_ITEMS, labels.size())))
                + (labels.size() > MAX_LABEL_ITEMS ? " (+" + (labels.size() - MAX_LABEL_ITEMS) + ")" : "");
            Relation first = best.get(0);
            relations.add(new Relation(first.from(), first.to(), first.protocol(), label, first.evidence()));
        }
    }

    private void linkTopics(List<ServiceContract> services, List<InfraNode> infra,
                             List<Relation> relations, List<String> warnings) {
        Set<String> topics = new LinkedHashSet<>();
        services.forEach(s -> {
            s.publishes().forEach(t -> topics.add(t.topic()));
            s.consumes().stream().filter(t -> !t.pattern()).forEach(t -> topics.add(t.topic()));
        });
        List<TopicUse> unmatched = services.stream().flatMap(s -> s.consumes().stream())
            .filter(t -> topics.stream().noneMatch(t::receives)).toList();
        unmatched.forEach(t -> topics.add(t.topic()));
        if (topics.isEmpty()) {
            return;
        }
        InfraNode broker = infra.stream().filter(n -> Roles.BROKER.equalsIgnoreCase(n.role())).findFirst().orElse(null);
        if (broker == null) {
            warnings.add("Brak wezla z rola 'broker' w infrastrukturze - polaczenia przez topiki ("
                + String.join(", ", topics) + ") pominiete.");
            return;
        }

        for (String topic : topics) {
            List<ServiceContract> publishers = services.stream()
                .filter(s -> s.publishes().stream().anyMatch(t -> t.topic().equals(topic)))
                .toList();
            List<ServiceContract> consumers = services.stream()
                .filter(s -> s.consumes().stream().anyMatch(t -> t.receives(topic)))
                .toList();

            if (publishers.isEmpty() && !consumers.isEmpty()) {
                resolvePublishGap(topic, consumers, services, broker, relations, warnings);
            } else {
                for (ServiceContract publisher : publishers) {
                    TopicUse use = findTopicUse(publisher.publishes(), topic);
                    relations.add(new Relation(publisher.serviceId(), broker.id(), "Kafka", "topik " + topic, use.evidence()));
                }
            }
            for (ServiceContract consumer : consumers) {
                TopicUse use = findTopicUse(consumer.consumes(), topic);
                relations.add(new Relation(broker.id(), consumer.serviceId(), "Kafka", "topik " + topic, use.evidence()));
            }
        }
    }

    private void resolvePublishGap(String topic, List<ServiceContract> consumers, List<ServiceContract> allServices,
                                    InfraNode broker, List<Relation> relations, List<String> warnings) {
        List<String> consumerIds = consumers.stream().map(ServiceContract::serviceId).toList();
        List<String> candidates = allServices.stream()
            .filter(s -> s.role() == null && !consumerIds.contains(s.serviceId()))
            .map(ServiceContract::serviceId)
            .sorted(Comparator.comparing(id -> !id.equals(topic)))
            .toList();
        for (int round = 1; round <= MAX_QUESTION_ROUNDS && gapAnswerer != null; round++) {
            for (String candidate : candidates) {
                String question = "Topik '" + topic + "' ma odbiorcow " + consumerIds
                    + ", ale zaden serwis nie zglosil nadawcy. Czy " + candidate + " go publikuje? Podaj plik i linie.";
                Optional<GapAnswerer.Answer> answer = gapAnswerer.askWhoPublishes(candidate, topic, question)
                    .filter(a -> evidenceValidator.isValid(a.evidence()));
                if (answer.isPresent()) {
                    relations.add(new Relation(candidate, broker.id(), "Kafka", "topik " + topic, answer.get().evidence()));
                    return;
                }
            }
        }
        warnings.add("Topik '" + topic + "' ma odbiorcow " + consumerIds + ", ale brak potwierdzonego nadawcy ("
            + (candidates.isEmpty() ? "nie ma kogo zapytac" : "pytanie do " + String.join(", ", candidates) + " bez odpowiedzi") + ").");
    }

    private TopicUse findTopicUse(List<TopicUse> uses, String topic) {
        return uses.stream().filter(t -> t.receives(topic)).findFirst()
            .orElseThrow(() -> new IllegalStateException("Brak topiku " + topic));
    }

    private void linkRoutes(List<Route> routes, Elements elements, List<Relation> relations, List<String> warnings) {
        List<Relation> found = new ArrayList<>();
        for (Route route : routes) {
            if (!evidenceValidator.isValid(route.evidence())) {
                warnings.add("Pominieto trase " + route.from() + " -> " + route.targetHost() + " bez poprawnego dowodu.");
                continue;
            }
            Optional<String> targetId = elements.resolve(route.targetHost());
            if (targetId.isEmpty()) {
                warnings.add("Trasa " + route.from() + " -> " + route.targetHost()
                    + " wskazuje na nieznany element docelowy, pominieto.");
                continue;
            }
            Optional<String> sourceId = elements.resolve(route.from());
            if (sourceId.isEmpty()) {
                warnings.add("Trasa " + route.from() + " -> " + route.targetHost()
                    + " wskazuje na nieznany element zrodlowy (nie zglosony jako osobny wezel), pominieto.");
                continue;
            }
            if (sourceId.equals(targetId)) {
                continue;
            }
            boolean hasPath = route.pathPrefix() != null && !route.pathPrefix().isBlank();
            found.add(new Relation(sourceId.get(), targetId.get(), hasPath ? "HTTP" : "TCP",
                hasPath ? "trasa " + route.pathPrefix() : "link: " + route.evidence().snippet(), route.evidence()));
        }
        addMerged(relations, found);
    }

    private void linkHttpCalls(List<ServiceContract> services, Elements elements, List<Relation> relations,
                               List<String> warnings) {
        Map<String, ServiceContract> byId = services.stream()
            .collect(Collectors.toMap(ServiceContract::serviceId, Function.identity()));
        List<Relation> found = new ArrayList<>();
        for (ServiceContract caller : services) {
            for (HttpCall call : caller.calls()) {
                Optional<String> target = elements.resolve(call.targetHost());
                if (target.isEmpty()) {
                    warnings.add("Wywolanie HTTP " + caller.serviceId() + " -> " + call.targetHost()
                        + " wskazuje na nieznany serwis, pominieto.");
                    continue;
                }
                if (target.get().equals(caller.serviceId())) {
                    continue;
                }
                ServiceContract service = byId.get(target.get());
                boolean checkEndpoint = service != null && service.role() == null;
                if (checkEndpoint && service.exposes().stream().noneMatch(e -> EndpointMatcher.matches(call, e))) {
                    warnings.add("Wywolanie HTTP " + caller.serviceId() + " -> " + target.get() + " "
                        + call.method() + " " + call.path() + " nie pasuje do zadnego endpointu, pominieto.");
                    continue;
                }
                found.add(new Relation(caller.serviceId(), target.get(), "HTTP",
                    call.method() + " " + (call.path() == null ? "" : call.path().replaceFirst("[?#].*$", "")), call.evidence()));
            }
        }
        addMerged(relations, found);
    }

    private void linkDataStores(List<ServiceContract> services, Elements elements,
                                 List<Relation> relations, List<String> warnings) {
        for (ServiceContract service : services) {
            for (DataStore store : service.stores()) {
                Optional<String> node = elements.resolve(store.host()).filter(id -> !elements.isService(id));
                if (node.isEmpty()) {
                    warnings.add("Baza " + store.host() + " serwisu " + service.serviceId()
                        + " nie odpowiada zadnemu wezlowi infrastruktury, pominieto.");
                    continue;
                }
                String protocol = switch (store.type()) {
                    case "mongodb" -> "MongoDB";
                    case "redis" -> "Redis";
                    default -> "JDBC";
                };
                relations.add(new Relation(service.serviceId(), node.get(), protocol,
                    store.database() == null || store.database().isBlank() ? store.type() : "baza " + store.database(),
                    store.evidence()));
            }
        }
    }

    private void linkDeclared(List<DeclaredLink> links, Elements elements, List<Relation> relations, List<String> warnings) {
        for (DeclaredLink link : links) {
            Optional<String> target = link.targetHost() != null
                ? elements.resolve(link.targetHost()) : elements.only(link.targetRole());
            if (target.isEmpty() || target.get().equals(link.from()) || isLinked(relations, Optional.of(link.from()), target)) {
                continue;
            }
            if (!evidenceValidator.isValid(link.evidence())) {
                warnings.add("Pominieto polaczenie " + link.from() + " -> " + target.get() + " bez poprawnego dowodu.");
                continue;
            }
            relations.add(new Relation(link.from(), target.get(), "HTTP", link.label(), link.evidence()));
        }
    }

    private List<InfraNode> mergeAndValidateInfraNodes(List<InfraNode> baseline, List<InfraNode> agentNodes,
                                                         List<String> warnings) {
        List<InfraNode> result = new ArrayList<>();
        for (InfraNode base : baseline) {
            Optional<InfraNode> fromAgent = agentNodes.stream().filter(n -> n.id().equals(base.id())).findFirst();
            if (fromAgent.isPresent() && evidenceValidator.isValid(fromAgent.get().evidence())) {
                InfraNode agent = fromAgent.get();
                result.add(base.role() == null ? agent
                    : new InfraNode(agent.id(), base.role(), agent.technology(), agent.evidence()));
            } else {
                if (fromAgent.isPresent()) {
                    warnings.add("Agent infra zglosil wezel '" + base.id()
                        + "' bez poprawnego dowodu - uzyto samych faktow parsera (bez roli/technologii od agenta).");
                }
                result.add(base);
            }
        }
        List<InfraNode> extras = agentNodes.stream()
            .filter(n -> baseline.stream().noneMatch(b -> b.id().equals(n.id())))
            .toList();
        result.addAll(filterValid(extras, InfraNode::evidence, "wezel infrastruktury (spoza listy parsera, np. aktor)", warnings));
        return result;
    }

    private ServiceContract validateService(ServiceContract s, Elements elements, List<String> warnings) {
        List<Endpoint> exposes = filterValid(s.exposes(), Endpoint::evidence, "endpoint serwisu " + s.serviceId(), warnings);
        List<HttpCall> calls = filterValid(s.calls(), HttpCall::evidence, "wywolanie HTTP serwisu " + s.serviceId(), warnings);
        List<TopicUse> publishes = filterValid(s.publishes(), TopicUse::evidence, "publikacja serwisu " + s.serviceId(), warnings);
        List<TopicUse> consumes = filterValid(s.consumes(), TopicUse::evidence, "konsumpcja serwisu " + s.serviceId(), warnings);
        List<DataStore> stores = filterValid(s.stores(), DataStore::evidence, "baza serwisu " + s.serviceId(), warnings);
        List<Flow> flows = s.flows().stream().filter(f -> allStepsValid(f, s.serviceId(), warnings))
            .map(f -> new Flow(f.trigger(), f.steps().stream().map(step -> new FlowStep(step.order(), step.action(),
                stepTarget(step, calls, elements), step.evidence())).toList()))
            .filter(f -> isRealScenario(f, s.serviceId(), consumes))
            .toList();
        return new ServiceContract(s.serviceId(), s.responsibility(), exposes, calls, publishes, consumes,
            stores, flows, s.unresolved(), s.role());
    }

    private static boolean isRealScenario(Flow flow, String serviceId, List<TopicUse> consumes) {
        String trigger = flow.trigger().strip().toLowerCase(Locale.ROOT);
        if (trigger.startsWith("topik")) {
            return consumes.stream().anyMatch(t -> trigger.contains(t.topic().toLowerCase(Locale.ROOT)));
        }
        return trigger.contains("/") || flow.steps().stream().anyMatch(step -> !step.target().equals(serviceId));
    }

    private static String stepTarget(FlowStep step, List<HttpCall> calls, Elements elements) {
        return calls.stream()
            .filter(c -> c.evidence().file().equals(step.evidence().file()) && c.evidence().line() == step.evidence().line())
            .flatMap(c -> elements.resolve(c.targetHost()).stream()).findFirst()
            .or(() -> elements.resolve(step.target())).orElse(step.target());
    }

    private boolean allStepsValid(Flow flow, String serviceId, List<String> warnings) {
        boolean valid = flow.steps().stream().allMatch(step -> evidenceValidator.isValid(step.evidence()));
        if (!valid) {
            warnings.add("Pominieto scenariusz '" + flow.trigger() + "' serwisu " + serviceId
                + " - co najmniej jeden krok bez poprawnego dowodu.");
        }
        return valid;
    }

    private <T> List<T> filterValid(List<T> items, Function<T, Evidence> evidenceOf, String kind, List<String> warnings) {
        List<T> valid = new ArrayList<>();
        for (T item : items) {
            if (evidenceValidator.isValid(evidenceOf.apply(item))) {
                valid.add(item);
            } else {
                warnings.add("Pominieto " + kind + " bez poprawnego dowodu: " + item);
            }
        }
        return valid;
    }
}
