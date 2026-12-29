package com.archdiagram.diagram;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Endpoint;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Flow;
import com.archdiagram.model.FlowStep;
import com.archdiagram.model.Relation;
import com.archdiagram.model.ServiceContract;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Diagram zlozenia zamowienia zgadza sie z oczekiwanym. */
class MermaidSequenceDiagramGeneratorTest {

    private static final Path EXPECTED = Path.of("src/test/resources/expected/microservice-kafka.json");

    private static final String EXPECTED_ORDER_SEQUENCE = """
        sequenceDiagram
          title POST /order (przez Apache)
          actor uzytkownik
          participant apache
          participant order
          participant postgres
          participant kafka
          participant shipping
          participant invoicing
          uzytkownik->>apache: port 8080:80 (docker-compose)
          apache->>order: trasa /order
          order->>postgres: zapis zamowienia
          order-)kafka: wyslanie na topik order
          par
          kafka-)shipping: topik order
          shipping->>postgres: zapis przesylki, jesli nie istnieje
          and
          kafka-)invoicing: topik order
          invoicing->>postgres: zapis faktury, jesli nie istnieje
          end
        """;

    @Test
    void onlyTheOrderPlacementScenarioBecomesATopLevelDiagram() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        List<NamedSequenceDiagram> diagrams = new MermaidSequenceDiagramGenerator().generate(expected);

        assertEquals(1, diagrams.size(), "Oczekiwany jeden diagram najwyzszego poziomu: " + diagrams);
        assertEquals("order", diagrams.get(0).key());
    }

    @Test
    void orderPlacementSequenceMatchesExpectedMermaidText() {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);

        List<NamedSequenceDiagram> diagrams = new MermaidSequenceDiagramGenerator().generate(expected);

        assertEquals(EXPECTED_ORDER_SEQUENCE.strip(), diagrams.get(0).mermaidText().strip());
    }

    @Test
    void stepsWithoutConfirmedRelationStayInsideTheServiceAndEachFlowGetsItsOwnFile() {
        ArchitectureModel model = ArchitectureModelJson.read(EXPECTED);
        Evidence evidence = new Evidence("OrderController.java", 69, "return new ModelAndView(\"success\");");
        Flow methodTargets = new Flow("formularz; krok #1", List.of(
            new FlowStep(1, "zapis;\nwidok #1", "OrderService.order(...)", evidence),
            new FlowStep(2, "brak relacji w modelu", "zookeeper", evidence)));

        List<NamedSequenceDiagram> diagrams = new MermaidSequenceDiagramGenerator()
            .generate(withFlows(model, "order", List.of(serviceOf(model, "order").flows().get(0), methodTargets)));

        assertEquals(List.of("order", "order-2"), diagrams.stream().map(NamedSequenceDiagram::key).toList());
        assertEquals("""
            sequenceDiagram
              title formularz#59; krok #35;1
              actor uzytkownik
              participant apache
              participant order
              uzytkownik->>apache: port 8080:80 (docker-compose)
              apache->>order: trasa /order
              order->>order: zapis#59; widok #35;1
              order->>order: brak relacji w modelu
            """, diagrams.get(1).mermaidText());
    }

    @Test
    void consumerBranchUsesTheFlowTriggeredByTheListenerNotTheFirstOne() {
        ArchitectureModel model = ArchitectureModelJson.read(EXPECTED);
        Flow httpList = new Flow("lista przesylek", List.of(new FlowStep(1, "odczyt listy", "postgres",
            new Evidence("ShippingController.java", 28, "x"))));

        ArchitectureModel reordered = withFlows(model, "shipping",
            List.of(httpList, serviceOf(model, "shipping").flows().get(0)));

        assertEquals(EXPECTED_ORDER_SEQUENCE.strip(),
            new MermaidSequenceDiagramGenerator().generate(reordered).get(0).mermaidText().strip());
    }

    @Test
    void consumersOfOtherTopicsAreNotDrawn() {
        ArchitectureModel model = ArchitectureModelJson.read(EXPECTED);
        List<Relation> relations = model.relations().stream()
            .map(r -> r.from().equals("kafka") && r.to().equals("invoicing")
                ? new Relation(r.from(), r.to(), r.protocol(), "topik payment", r.evidence()) : r)
            .toList();

        String text = new MermaidSequenceDiagramGenerator().generate(new ArchitectureModel(model.system(),
            model.services(), model.infra(), relations, model.warnings())).get(0).mermaidText();

        assertTrue(text.contains("kafka-)shipping"), text);
        assertFalse(text.contains("invoicing"), text);
    }

    @Test
    void stepsOfTheServiceCalledOverHttpFollowTheCall() {
        Evidence line = new Evidence("StockClient.java", 7, "x");
        HttpCall call = new HttpCall("stock-service", "GET", "/items/{}", line);
        ServiceContract shop = new ServiceContract("shop", null, List.of(), List.of(call), List.of(), List.of(), List.of(),
            List.of(new Flow("POST /orders - zakup", List.of(new FlowStep(1, "sprawdzenie stanu", "stock", line)))), List.of());
        Evidence other = new Evidence("ItemController.java", 3, "x");
        ServiceContract stock = new ServiceContract("stock", null, List.of(new Endpoint("GET", "/items/{id}", other)),
            List.of(), List.of(), List.of(), List.of(), List.of(
                new Flow("POST /items - dostawa", List.of(new FlowStep(1, "zapis", "db", other))),
                new Flow("GET /items/{id} - stan", List.of(new FlowStep(1, "odczyt stanu", "db", other)))), List.of());
        ArchitectureModel model = new ArchitectureModel("s", List.of(shop, stock), List.of(new InfraNode("db", "database", "pg", other)),
            List.of(new Relation("shop", "stock", "HTTP", "GET /items/{}", line), new Relation("stock", "db", "JDBC", "baza", other)), List.of());

        String text = new MermaidSequenceDiagramGenerator().generate(model).get(0).mermaidText();

        assertTrue(text.endsWith("  shop->>stock: sprawdzenie stanu\n  stock->>db: odczyt stanu\n"), text);
    }

    private static ServiceContract serviceOf(ArchitectureModel model, String id) {
        return model.services().stream().filter(s -> s.serviceId().equals(id)).findFirst().orElseThrow();
    }

    private static ArchitectureModel withFlows(ArchitectureModel model, String id, List<Flow> flows) {
        List<ServiceContract> services = model.services().stream()
            .map(s -> !s.serviceId().equals(id) ? s : new ServiceContract(s.serviceId(), s.responsibility(),
                s.exposes(), s.calls(), s.publishes(), s.consumes(), s.stores(), flows, s.unresolved()))
            .toList();
        return new ArchitectureModel(model.system(), services, model.infra(), model.relations(), model.warnings());
    }

    @Test
    void writerSavesOneMmdFilePerTopLevelFlow(@org.junit.jupiter.api.io.TempDir Path tempDir) throws java.io.IOException {
        ArchitectureModel expected = ArchitectureModelJson.read(EXPECTED);
        List<NamedSequenceDiagram> diagrams = new MermaidSequenceDiagramGenerator().generate(expected);

        List<Path> written = new MermaidDiagramWriter().write(diagrams, tempDir);

        assertEquals(1, written.size());
        Path orderSequenceFile = tempDir.resolve("order-sequence.mmd");
        assertTrue(java.nio.file.Files.exists(orderSequenceFile));
        assertTrue(java.nio.file.Files.readString(orderSequenceFile).startsWith("sequenceDiagram"));
    }
}
