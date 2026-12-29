package com.archdiagram.linker;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.FlowStep;
import com.archdiagram.model.Flow;
import com.archdiagram.model.InfraContract;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.ModelDiff;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Route;
import com.archdiagram.model.ServiceContract;
import com.archdiagram.model.TopicUse;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Linker odtwarza architekture projektu testowego: 8 elementow i 11 polaczen z dowodami. */
class ContractLinkerTest {

    private static final Path REPO_ROOT = Path.of("src/test/resources/fixtures/microservice-kafka");
    private static final Path EXPECTED = Path.of("src/test/resources/expected/microservice-kafka.json");

    private static final PublishedPort APACHE_PORT = new PublishedPort("apache", "8080:80",
        new Evidence("docker/docker-compose.yml", 21, "8080:80"));

    private final ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

    @Test
    void perfectAgentResultProducesExactly8ElementsAnd11RelationsWithEvidence() {
        InfraContract infra = new InfraContract(expected.infra(), routesFromExpected(), List.of());

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null)
            .link(expected.system(), expected.services(), infra, List.of());

        assertEquals(8, actual.services().size() + actual.infra().size());
        assertEquals(11, actual.relations().size());
        assertTrue(actual.warnings().isEmpty(), "Brak luk w projekcie testowym - nie powinno byc ostrzezen: " + actual.warnings());

        ModelDiff diff = ModelDiff.compare(actual, expected);
        assertTrue(diff.isEmpty(), diff.format());
    }

    @Test
    void invalidEvidenceIsDroppedInsteadOfReachingTheDiagram() {
        InfraContract infra = new InfraContract(expected.infra(), routesFromExpected(), List.of());

        Evidence fabricatedEvidence = new Evidence(
            "microservice-kafka/microservice-kafka-order/src/main/resources/application.properties",
            9, "to nigdy nie bylo w tym pliku");
        List<ServiceContract> tampered = new ArrayList<>(expected.services());
        ServiceContract order = tampered.stream().filter(s -> s.serviceId().equals("order")).findFirst().orElseThrow();
        tampered.remove(order);
        tampered.add(new ServiceContract(order.serviceId(), order.responsibility(), order.exposes(), order.calls(),
            order.publishes(), order.consumes(),
            List.of(new com.archdiagram.model.DataStore("postgresql", "postgres", "dborder", fabricatedEvidence)),
            order.flows(), order.unresolved()));

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link(expected.system(), tampered, infra, List.of());

        assertTrue(actual.relations().stream().noneMatch(r -> r.from().equals("order") && r.to().equals("postgres")));
        assertTrue(actual.warnings().stream().anyMatch(w -> w.contains("baza serwisu order")));
    }

    @Test
    void publishGapIsResolvedByAskingTheGuessedOwnerUpToTwoRounds() {
        InfraContract infra = new InfraContract(expected.infra(), routesFromExpected(), List.of());
        List<ServiceContract> servicesWithoutOrderPublish = withoutOrderPublish();

        AtomicInteger calls = new AtomicInteger();
        Evidence realPublishEvidence = relation("order", "kafka").evidence();
        GapAnswerer answersOnSecondRound = (candidateServiceId, topic, question) -> {
            int round = calls.incrementAndGet();
            assertEquals("order", candidateServiceId);
            assertEquals("order", topic);
            if (round < 2) {
                return Optional.empty();
            }
            return Optional.of(new GapAnswerer.Answer("Order", realPublishEvidence));
        };

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, answersOnSecondRound)
            .link(expected.system(), servicesWithoutOrderPublish, infra, List.of());

        assertEquals(2, calls.get(), "Linker powinien dopytac maksymalnie 2 razy, tu odpowiedz przyszla w 2. rundzie");
        assertTrue(actual.relations().stream().anyMatch(r -> r.from().equals("order") && r.to().equals("kafka")));
    }

    @Test
    void unresolvedPublishGapAfterTwoRoundsBecomesWarningNotARelation() {
        InfraContract infra = new InfraContract(expected.infra(), routesFromExpected(), List.of());
        List<ServiceContract> servicesWithoutOrderPublish = withoutOrderPublish();

        AtomicInteger calls = new AtomicInteger();
        GapAnswerer neverAnswers = (candidateServiceId, topic, question) -> {
            calls.incrementAndGet();
            return Optional.empty();
        };

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, neverAnswers)
            .link(expected.system(), servicesWithoutOrderPublish, infra, List.of());

        assertEquals(2, calls.get());
        assertFalse(actual.relations().stream().anyMatch(r -> r.from().equals("order") && r.to().equals("kafka")));
        assertTrue(actual.warnings().stream().anyMatch(w -> w.contains("order") && w.contains("bez odpowiedzi")));
    }

    @Test
    void infraAgentBadEvidenceFallsBackToParserBaselineInsteadOfDroppingTheElement() {
        InfraNode agentApacheWithBadEvidence = new InfraNode("apache", "reverse-proxy", "Apache HTTP Server",
            new Evidence("apache/Dockerfile", 999, "to nigdy nie bylo w tym pliku"));
        List<InfraNode> agentNodes = new ArrayList<>(expected.infra());
        agentNodes.removeIf(n -> n.id().equals("apache"));
        agentNodes.add(agentApacheWithBadEvidence);
        InfraContract infra = new InfraContract(agentNodes, routesFromExpected(), List.of());

        InfraNode parserBaselineApache = new InfraNode("apache", null, "build: apache",
            new Evidence("docker/docker-compose.yml", 15, "build: apache"));

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null)
            .link(expected.system(), expected.services(), infra, List.of(parserBaselineApache));

        assertTrue(actual.infra().stream().anyMatch(n -> n.id().equals("apache")),
            "apache nie powinien zniknac tylko dlatego, ze agent infra zle zacytowal dowod");
        InfraNode keptApache = actual.infra().stream().filter(n -> n.id().equals("apache")).findFirst().orElseThrow();
        assertEquals("build: apache", keptApache.technology());
        assertTrue(actual.warnings().stream().anyMatch(w -> w.contains("apache") && w.contains("bez poprawnego dowodu")));
    }

    @Test
    void userComesFromPublishedPortsEvenWhenTheInfraAgentReportsOnlyTheRoute() {
        List<InfraNode> withoutActor = expected.infra().stream().filter(n -> !n.id().equals("uzytkownik")).toList();

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link(expected.system(), expected.services(),
            new InfraContract(withoutActor, routesFromExpected(), List.of()), List.of(), List.of(APACHE_PORT));

        assertTrue(ModelDiff.compare(actual, expected).isEmpty(), ModelDiff.compare(actual, expected).format());
        assertEquals(11, actual.relations().size());
        assertTrue(actual.warnings().isEmpty(), actual.warnings().toString());
    }

    @Test
    void actorReportedByTheAgentIsNotDuplicated() {
        List<InfraNode> nodes = new ArrayList<>(expected.infra());
        nodes.add(new InfraNode("user", "actor", "person", APACHE_PORT.evidence()));
        List<Route> routes = new ArrayList<>(routesFromExpected());
        routes.add(new Route("user", "/", "apache", APACHE_PORT.evidence()));

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link(expected.system(), expected.services(),
            new InfraContract(nodes, routes, List.of()), List.of(), List.of(APACHE_PORT));

        assertEquals(1, actual.infra().stream().filter(n -> "actor".equals(n.role())).count());
        assertEquals(11, actual.relations().size());
    }

    @Test
    void portsOfDatabaseAndBrokerDoNotConnectTheUser() {
        List<InfraNode> withoutActor = expected.infra().stream().filter(n -> !n.id().equals("uzytkownik")).toList();
        List<PublishedPort> ports = List.of(new PublishedPort("postgres", "5432:5432", APACHE_PORT.evidence()),
            new PublishedPort("kafka", "9092:9092", APACHE_PORT.evidence()));

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link(expected.system(), expected.services(),
            new InfraContract(withoutActor, List.of(), List.of()), List.of(), ports);

        assertTrue(actual.infra().stream().noneMatch(n -> "actor".equals(n.role())));
        assertTrue(actual.relations().stream().noneMatch(r -> r.from().equals("uzytkownik")));
    }

    @Test
    void publisherWithAnotherNameThanTheTopicIsAlsoAsked() {
        Evidence proof = relation("order", "kafka").evidence();
        List<ServiceContract> renamed = withoutOrderPublish().stream().map(s -> !s.serviceId().equals("order") ? s
            : new ServiceContract("sales", null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of())).toList();

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, (service, topic, question) ->
            Optional.of(new GapAnswerer.Answer("Order", proof))).link("s", renamed,
                new InfraContract(expected.infra(), List.of(), List.of()), List.of());

        assertTrue(actual.relations().stream().anyMatch(r -> r.from().equals("sales") && r.to().equals("kafka")));
    }

    @Test
    void userEntersThroughTheOutermostProxyAndSkippedPortsAreReported() {
        Evidence e = APACHE_PORT.evidence();
        List<InfraNode> nodes = List.of(new InfraNode("nginx", "reverse-proxy", "nginx", e), new InfraNode("web", null, "node", e));
        ServiceContract gateway = new ServiceContract("gateway", null, List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of(), "gateway");
        ServiceContract stock = new ServiceContract("stock", null, List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(), List.of());
        ParserFacts facts = new ParserFacts(nodes, java.util.stream.Stream.of("nginx", "gateway", "stock", "web")
                .map(id -> new PublishedPort(id, "1:1", e)).toList(),
            List.of(new Route("nginx", "/", "gateway", e), new Route("gateway", "/a", "STOCK-SERVICE", e),
                new Route("gateway", "/b", "stock", e)), List.of(), java.util.Map.of("stock-service", "stock"));

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link("s", List.of(gateway, stock),
            new InfraContract(List.of(), List.of(), List.of()), facts);

        assertEquals(List.of("nginx->gateway trasa /", "gateway->stock trasa /a, trasa /b"), actual.relations().stream()
            .filter(r -> !r.from().equals("uzytkownik")).map(r -> r.from() + "->" + r.to() + " " + r.label()).toList());
        assertEquals(List.of("nginx", "web"), actual.relations().stream()
            .filter(r -> r.from().equals("uzytkownik")).map(Relation::to).toList());
        assertTrue(actual.warnings().get(0).contains("gateway, stock"), actual.warnings().toString());
    }

    @Test
    void agentRouteNeedsEvidenceThatNamesItsTarget() {
        Route unrelated = new Route("kafka", null, "postgres", relation("kafka", "zookeeper").evidence());

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link("s", expected.services(),
            new InfraContract(expected.infra(), List.of(unrelated), List.of()), List.of());

        assertTrue(actual.relations().stream().noneMatch(r -> r.from().equals("kafka") && r.to().equals("postgres")));
        assertTrue(actual.warnings().stream().anyMatch(w -> w.contains("nie wymienia celu")), actual.warnings().toString());
    }

    @Test
    void topicPatternIsLinkedToEveryMatchingTopic() {
        Evidence line = relation("order", "kafka").evidence();
        ServiceContract sender = new ServiceContract("a", null, List.of(), List.of(), List.of(new TopicUse("order.new", null, line),
            new TopicUse("bill", null, line)), List.of(), List.of(), List.of(), List.of());
        ServiceContract listener = new ServiceContract("b", null, List.of(), List.of(), List.of(),
            List.of(new TopicUse("order\\..*", null, line, true)), List.of(), List.of(), List.of());

        ArchitectureModel actual = new ContractLinker(REPO_ROOT, null).link("s", List.of(sender, listener),
            new InfraContract(expected.infra(), List.of(), List.of()), List.of());

        assertEquals(List.of("a->kafka topik order.new", "kafka->b topik order.new", "a->kafka topik bill"),
            actual.relations().stream().filter(r -> r.protocol().equals("Kafka"))
                .map(r -> r.from() + "->" + r.to() + " " + r.label()).toList());
    }

    @Test
    void inventedScenariosAreDroppedAndKnownCallLineDecidesTheTarget() {
        Evidence line = relation("order", "kafka").evidence();
        FlowStep internal = new FlowStep(1, "walidacja", "a", line);
        ServiceContract a = new ServiceContract("a", null, List.of(), List.of(new HttpCall("b", "GET", "/x", line)), List.of(),
            List.of(new TopicUse("paid", null, line)), List.of(), java.util.stream.Stream.of("topik <brak> - nic", "topik paid - zaplata",
                "GET /a - lista").map(t -> new Flow(t, List.of(internal))).toList(), List.of());
        ServiceContract b = new ServiceContract("b", null, List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(new Flow("start aplikacji - nic", List.of(new FlowStep(1, "start", "b", line)))), List.of());

        List<ServiceContract> linked = new ContractLinker(REPO_ROOT, null).link("s", List.of(a, b),
            new InfraContract(List.of(), List.of(), List.of()), List.of()).services();

        assertEquals(List.of("topik paid - zaplata", "GET /a - lista"), linked.get(0).flows().stream().map(Flow::trigger).toList());
        assertEquals("b", linked.get(0).flows().get(0).steps().get(0).target());
        assertTrue(linked.get(1).flows().isEmpty());
    }

    private List<ServiceContract> withoutOrderPublish() {
        List<ServiceContract> services = new ArrayList<>(expected.services());
        ServiceContract order = services.stream().filter(s -> s.serviceId().equals("order")).findFirst().orElseThrow();
        services.remove(order);
        services.add(new ServiceContract(order.serviceId(), order.responsibility(), order.exposes(), order.calls(),
            List.<TopicUse>of(), order.consumes(), order.stores(), order.flows(), order.unresolved()));
        return services;
    }

    private List<Route> routesFromExpected() {
        List<Route> routes = new ArrayList<>();
        routes.add(new Route("uzytkownik", null, "apache", relation("uzytkownik", "apache").evidence()));
        routes.add(new Route("apache", "/order", "order", relation("apache", "order").evidence()));
        routes.add(new Route("apache", "/shipping", "shipping", relation("apache", "shipping").evidence()));
        routes.add(new Route("apache", "/invoicing", "invoicing", relation("apache", "invoicing").evidence()));
        routes.add(new Route("kafka", null, "zookeeper", relation("kafka", "zookeeper").evidence()));
        return routes;
    }

    private Relation relation(String from, String to) {
        return expected.relations().stream()
            .filter(r -> r.from().equals(from) && r.to().equals(to))
            .findFirst()
            .orElseThrow();
    }
}
