package com.archdiagram.change;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Dzisiejszy przeplyw i lista zmian -> sekwencja po zmianie, bez LLM. */
class SequencePlannerTest {

    @TempDir
    static Path dir;
    private static final Map<String, AnalysisResult> ANALYZED = new HashMap<>();

    private static final String KAFKA = "microservice-kafka";
    private static final String EWOLFF = "ewolff-microservice";
    private static final String PETCLINIC = "spring-petclinic-microservices";

    static AnalysisResult analyzed(String repository) {
        return ANALYZED.computeIfAbsent(repository, r -> new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(Path.of("src/test/resources/fixtures", r), r,
            dir.resolve(r), false, (step, status, detail) -> { }));
    }

    static List<SequenceAfter> sequences(String repository, List<ElementChange> elements, RelationChange... relations) {
        ChangeService changes = analyzed(repository).changes();
        return changes.sequences(changes.plan(new ChangeSet("Zmiana", elements, List.of(relations))));
    }

    static ElementChange element(ChangeKind kind, String id, String role, Evidence... basedOn) {
        return new ElementChange(kind, id, role, null, "opis " + id, "powód " + id, List.of(basedOn));
    }

    static RelationChange added(String from, String to, String protocol, String label) {
        return new RelationChange(ChangeKind.ADDED, from, to, protocol, label, null, null, "powód", List.of());
    }

    private static String text(SequenceAfter sequence) {
        return sequence.diagram().mermaidText();
    }

    private static void assertContains(SequenceAfter sequence, String... parts) {
        for (String part : parts) {
            assertTrue(text(sequence).contains(part), part + " w:\n" + text(sequence));
        }
    }

    private static List<String> starts(List<SequenceAfter> sequences) {
        return sequences.stream().map(s -> s.start() == null ? "nowe" : s.start().id()).toList();
    }

    @Test
    void newConsumerJoinsTheOthersAndItsCallsFollow() {
        List<SequenceAfter> all = sequences(KAFKA,
            List.of(element(ChangeKind.ADDED, "notification", null), element(ChangeKind.ADDED, "poczta", "external")),
            added("notification", "poczta", "SMTP", "e-mail"), added("kafka", "notification", "Kafka", "topik order"));

        assertEquals(List.of("order POST /"), starts(all));
        assertContains(all.getFirst(), """
              and notification
                rect rgb(214, 240, 221)
                  kafka-)notification: nowe: order
                  notification->>poczta: nowe: e-mail
                end
              end
            """);
        assertEquals(List.of(), all.getFirst().unsureCallers());
        assertEquals(List.of(), all.getFirst().notShown());
    }

    @Test
    void codeFromTheListPicksTheFlowAndTheOrderStaysOpen() {
        Evidence delete = new Evidence(
            "microservice-kafka/microservice-kafka-order/src/main/java/com/ewolff/microservice/order/logic/OrderController.java", 74,
            "orderRepository.deleteById(id);");
        List<SequenceAfter> all = sequences(KAFKA, List.of(element(ChangeKind.CHANGED, "order", null, delete),
                element(ChangeKind.CHANGED, "shipping", null), element(ChangeKind.CHANGED, "invoicing", null)),
            added("order", "kafka", "Kafka", "topik order-deleted"), added("kafka", "shipping", "Kafka", "topik order-deleted"),
            added("kafka", "invoicing", "Kafka", "topik order-deleted"));

        assertEquals("order DELETE /{id}", all.getFirst().start().id());
        assertTrue(all.size() > 5);
        assertEquals(List.of("order"), all.getFirst().unsureCallers());
        assertContains(all.getFirst(), "order-)kafka: nowe: order-deleted – kolejność nieustalona", "par shipping", "and invoicing",
            "Note over order: Zmiana: opis order", "Note over invoicing: Zmiana: opis invoicing");
        assertTrue(text(all.getFirst()).indexOf("OrderRepository.deleteById") < text(all.getFirst()).indexOf("order-deleted"));
    }

    @Test
    void newFunctionShowsOnlyNewSteps() {
        List<SequenceAfter> all = sequences(PETCLINIC, List.of(element(ChangeKind.ADDED, "przypomnienia", null),
                element(ChangeKind.ADDED, "sms", "external"), element(ChangeKind.CHANGED, "visits-service", null)),
            added("przypomnienia", "visits-service", "HTTP", "GET /visits/day"),
            added("przypomnienia", "customers-service", "HTTP", "GET /owners"), added("przypomnienia", "sms", "HTTP", "SMS"));

        assertNull(all.getFirst().start());
        assertEquals(List.of(), all.getFirst().notShown());
        assertContains(all.getFirst(), "title Zmiana\n", "nowe: GET /owners", "OwnerRepository.findAll", "Note over visits-service",
            "przypomnienia->>sms: nowe: SMS – kolejność nieustalona");
    }

    @Test
    void removedServiceTakesItsStepsWithIt() {
        SequenceAfter first = sequences(EWOLFF,
            List.of(element(ChangeKind.REMOVED, "customer", null), element(ChangeKind.CHANGED, "order", null))).getFirst();

        assertEquals("order", first.start().serviceId());
        assertEquals(List.of(), first.notShown());
        assertEquals(1, first.goneWith().size());
        assertContains(first, "order-->>customer: usunięte: GET /customer", "  customer-->>customer: operacja", "order->>catalog: GET /catalog");
    }

    @Test
    void changeInsideAServiceIsANote() {
        List<SequenceAfter> all = sequences(EWOLFF, List.of(element(ChangeKind.CHANGED, "order", null)));

        assertTrue(all.stream().allMatch(s -> s.changes().isEmpty() && text(s).contains("Note over order: Zmiana: opis order")));
    }

    @Test
    void technicalElementHasNoSequence() {
        assertEquals(List.of(), sequences(KAFKA, List.of(element(ChangeKind.REMOVED, "zookeeper", null))));
    }

    @Test
    void newEntryStartsItsOwnDiagramInsteadOfExtendingAFlow() {
        List<SequenceAfter> all = sequences(KAFKA, List.of(element(ChangeKind.ADDED, "raporty", null)),
            added("raporty", "order", "HTTP", "GET /"), added("apache", "raporty", "HTTP", "trasa /raporty"));

        assertEquals(List.of("nowe"), starts(all));
        assertContains(all.getFirst(), "apache->>raporty: nowe: trasa /raporty\n", "raporty->>order: nowe: GET /\n", "OrderRepository.findAll");
    }

    @Test
    void cycleOfNewCallsEnds() {
        List<SequenceAfter> all = sequences(KAFKA, List.of(element(ChangeKind.ADDED, "a", null), element(ChangeKind.ADDED, "b", null)),
            added("a", "b", "HTTP", "GET /x"), added("b", "a", "HTTP", "GET /y"));
        assertEquals(2, all.getFirst().diagram().messages().size());
    }

    @Test
    void changedAndRemovedStepsKeepTheirCodeAndNewOnesHaveNone() {
        ChangeService changes = analyzed(KAFKA).changes();
        List<SequenceAfter> all = changes.sequences(changes.plan(
            ChangeSet.read(Path.of("src/test/resources/changes/microservice-kafka.json"))));
        SequenceAfter first = all.getFirst();

        assertEquals("order POST /", first.start().id());
        assertContains(first, "zmienione: operacja na bazie: OrderRepository.save – baza dborder → baza orders", "Note over kafka");
        assertEquals(List.of("zookeeper", "apache → invoicing (trasa /invoicing)"), first.notShown().stream().map(n -> n.subject()).toList());
        first.diagram().messages().forEach(m -> {
            var change = first.changes().get(m.stepId());
            assertEquals(change != null && change.kind() == ChangeKind.ADDED, m.evidence() == null, m.toString());
        });
        SequenceAfter invoicing = all.stream().filter(s -> s.start().id().equals("invoicing GET /")).findFirst().orElseThrow();
        assertContains(invoicing, "uzytkownik->>apache: GET /invoicing", "apache-->>invoicing: usunięte: ");
    }

    @Test
    void oneCallAddedToASharedLabelIsANewStep() {
        String label = analyzed(EWOLFF).model().relations().stream()
            .filter(r -> r.from().equals("order") && r.to().equals("customer")).findFirst().orElseThrow().label();
        SequenceAfter first = sequences(EWOLFF, List.of(element(ChangeKind.CHANGED, "order", null)), new RelationChange(ChangeKind.CHANGED,
            "order", "customer", null, label, null, label + ", GET /limits", "powód", List.of())).getFirst();

        assertContains(first, "order->>customer: nowe: GET /limits – kolejność nieustalona");
        assertEquals(1, first.changes().size());
    }

    @Test
    void stepIdsAreUniqueOnEveryDiagram() {
        for (SequenceAfter s : sequences(KAFKA, List.of(element(ChangeKind.CHANGED, "shipping", null)),
            added("shipping", "kafka", "Kafka", "topik order"))) {
            List<String> ids = s.diagram().messages().stream().map(m -> m.stepId()).toList();
            assertEquals(ids.size(), ids.stream().distinct().count(), text(s));
        }
    }
}
