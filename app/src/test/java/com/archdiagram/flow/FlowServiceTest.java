package com.archdiagram.flow;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.agent.FlowAgents;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Od nazwy poczatku albo pytania do zapisanego diagramu. */
class FlowServiceTest {

    static final List<String> REPOSITORIES = ExpectedFlows.REPOSITORIES;

    @TempDir
    Path dir;

    private FlowService service(String repository) {
        return analyze(repository).flows();
    }

    private AnalysisResult analyze(String repository) {
        return new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(ExpectedFlows.sources(repository), repository, dir, false,
            (step, status, detail) -> { });
    }

    private static List<String> ids(List<FlowStart> starts) {
        return starts.stream().map(FlowStart::id).toList();
    }

    @ParameterizedTest
    @FieldSource("REPOSITORIES")
    void everyExpectedFlowIsFoundByNameAndSaved(String repository) throws IOException {
        FlowService service = service(repository);
        for (ExpectedFlow expected : ExpectedFlows.read(repository).flows()) {
            ExpectedFlows.Start wanted = expected.start();
            String name = wanted.kind() == StartKind.HTTP
                ? wanted.method() + " " + wanted.externalPath()
                : "genai-service start VectorStoreController.loadVetDataToVectorStoreOnStartup(ApplicationStartedEvent)";
            List<FlowStart> found = service.find(name);
            assertEquals(1, found.size(), expected.id() + " " + ids(found));
            assertTrue(FlowDiff.sameStart(found.getFirst(), wanted), expected.id());

            FlowService.DrawnFlow drawn = service.draw(found.getFirst());
            List<Path> files = service.write(drawn, dir.resolve("flows"));

            List<TracedStep> tools = drawn.flow().uncertain().stream()
                .filter(s -> s.condition() != null && s.condition().contains(FlowTracer.TOOL_CONDITION)).toList();
            long steps = count(drawn.flow().steps()) + count(tools);
            List<String> lines = Files.readAllLines(files.getFirst());
            assertEquals(steps, drawn.diagram().messages().size(), expected.id());
            assertEquals(steps, lines.stream().filter(l -> l.matches("\\s+\\S+(->>|-\\))\\S+: .+")).count(), expected.id());
            assertEquals(drawn.flow().steps().size(), new ObjectMapper().readTree(files.get(1).toFile()).get("steps").size());
        }
    }

    private static long count(List<TracedStep> steps) {
        return steps.stream().mapToLong(s -> 1 + count(s.nested())).sum();
    }

    @Test
    void nameCanBeAnIdOrAnAddressAndIsNotGuessedWhenAmbiguous() {
        FlowService service = service("microservice-kafka");

        assertEquals(List.of("order POST /"), ids(service.find("order POST /")));
        assertEquals(List.of("order POST /"), ids(service.find(" post  /order/ ")));
        assertEquals(List.of("order DELETE /{id}"), ids(service.find("DELETE /order/{orderId}")));
        assertEquals(List.of(), service.find("POST /nothing"));
        assertEquals(List.of(), service.find(" "));
        assertTrue(service.find("GET /{id}").size() > 1);
    }

    @Test
    void everyStartHasItsOwnFile() {
        FlowService service = service("microservice-kafka");
        List<String> keys = Stream.of("order", "shipping", "invoicing").flatMap(s -> Stream.of("GET /", "GET /{id}").map(p -> s + " " + p))
            .flatMap(id -> service.find(id).stream()).map(s -> service.draw(s).diagram().key()).toList();
        assertEquals(6, keys.size());
        assertEquals(6, keys.stream().map(String::toLowerCase).distinct().count(), keys.toString());
    }

    private static final Map<String, String> ORDER_MODULE = Map.of(
        "microservice-kafka", "microservice-kafka/microservice-kafka-order",
        "ewolff-microservice", "microservice-demo/microservice-demo-order", "spring-petclinic-microservices", "");

    private final List<String> sent = new ArrayList<>();

    private List<String> choices(String repository, String... ids) {
        List<String> all = ids(analyze(repository).starts());
        return ids(withModel(repository, Stream.of(ids).map(id -> "{\"number\": " + (all.indexOf(id) + 1)
            + ", \"does\": \"\", \"sameAction\": true, \"sameThing\": true, \"otherPlace\": false}").collect(Collectors.joining(",", "{\"asked\": \"\", \"candidates\": [", "]}")))
            .match("pytanie"));
    }

    @Test
    void choicesAreDifferentFunctionsAndAtMostThree() {
        String shop = "ewolff-microservice";
        assertEquals(List.of("catalog POST /form.html", "order POST /line"),
            choices(shop, "catalog POST /catalog", "catalog POST /form.html", "order POST /line"));
        assertEquals(List.of("catalog POST /catalog", "order POST /line"),
            choices(shop, "catalog POST /catalog", "order POST /line"));
        assertEquals(List.of("api-gateway GET /api/gateway/owners/{ownerId}"), choices("spring-petclinic-microservices",
            "customers-service GET /owners/{ownerId}", "api-gateway GET /api/gateway/owners/{ownerId}"));
        assertEquals(3, choices(shop, "order GET /", "order GET /form.html", "catalog GET /form.html", "customer GET /form.html").size());
    }

    private FlowService withModel(String answer) {
        return withModel("microservice-kafka", answer);
    }

    private FlowService withModel(String repository, String answer) {
        ChatModel model = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                sent.add(request.messages().toString());
                if (answer == null) {
                    throw new IllegalStateException("limit zapytan");
                }
                return ChatResponse.builder().aiMessage(AiMessage.from(answer)).build();
            }
        };
        AnalysisResult result = analyze(repository);
        return new FlowService(result.model(), result.starts(), result.tracer(),
            () -> new FlowAgents("m", model, model, new AgentCache(dir.resolve("cache")), false, result.repoDir(),
                Map.of("order", result.repoDir().resolve(ORDER_MODULE.get(repository)).toAbsolutePath())));
    }

    @Test
    void questionIsMatchedOnlyToStartsFromTheList() {
        FlowService service = withModel("""
            {"asked": "", "candidates": [{"number": 2, "does": "", "sameAction": true, "sameThing": true, "otherPlace": false},
              {"number": 500, "does": "", "sameAction": true, "sameThing": true, "otherPlace": false}]}""");
        List<FlowStart> found = service.match("flow czegos");

        assertEquals(1, found.size());
        assertTrue(sent.getFirst().contains("\n2. " + found.getFirst().id() + " | "), sent.getFirst());
        assertTrue(sent.getFirst().contains("flow czegos"));
        assertTrue(sent.getFirst().contains("metoda: OrderController.post(Order) | kod: order = orderService.order(order);"), sent.getFirst());
    }

    @Test
    void exactNameDoesNotAskTheModel() {
        assertEquals(List.of("order POST /"), ids(withModel(null).match("order POST /")));
        assertEquals(List.of(), sent);
    }

    @Test
    void descriptionsChangeLabelsAndNeverArrows() throws IOException {
        FlowService service = withModel("{\"steps\": [{\"id\": \"1\", \"text\": \"złożenie zamówienia\"}, {\"id\": \"99\", \"text\": \"zmyślony\"}]}");
        FlowStart start = service.find("POST /order").getFirst();
        FlowService.DrawnFlow plain = service.draw(start);
        FlowService.DrawnFlow described = service.drawDescribed(start);

        assertNull(described.problem());
        assertEquals("złożenie zamówienia (POST /order)", described.diagram().messages().getFirst().label());
        assertEquals(plain.diagram().messages().stream().skip(1).toList(), described.diagram().messages().stream().skip(1).toList());
        assertEquals(plain.flow(), described.flow());
        assertEquals("złożenie zamówienia", new ObjectMapper().readTree(
            service.write(described, dir.resolve("flows")).get(1).toFile()).at("/descriptions/1").asText());
    }

    @Test
    void failingModelLeavesTechnicalLabelsAndSaysWhy() {
        FlowService service = withModel(null);
        FlowStart start = service.find("POST /order").getFirst();
        FlowService.DrawnFlow drawn = service.drawDescribed(start);

        assertTrue(drawn.problem().contains("limit zapytan"), drawn.problem());
        assertEquals(service.draw(start).diagram(), drawn.diagram());
        assertThrows(RuntimeException.class, () -> service.match("flow czegos"));
    }

    private static String verdict(String verdict, String file, int line, String snippet) {
        return "{\"method\": \"\", \"usages\": [], \"request\": \"\", \"verdict\": \"" + verdict + "\", \"reason\": \"powód\", \"evidence\": [{\"file\": \""
            + file + "\", \"line\": " + line + ", \"snippet\": \"" + snippet + "\"}]}";
    }

    @Test
    void confirmedCallGoesToTheEndOfItsServiceWithAMark() {
        FlowService service = withModel("ewolff-microservice",
            verdict("BELONGS", "src/main/resources/templates/order.html", 15, "@customerClient.getOne(order.customerId)"));
        FlowService.DrawnFlow before = service.draw(service.find("GET /order/{id}").getFirst());
        TracedStep customer = before.flow().uncertain().stream().filter(s -> s.to().equals("customer")).findFirst().orElseThrow();
        FlowService.DrawnFlow after = service.check(before, customer.id());

        assertEquals(before.flow().uncertain().size() - 1, after.flow().uncertain().size());
        assertEquals(before.flow().outside(), after.flow().outside());
        List<String> lines = after.diagram().mermaidText().lines().map(String::strip).toList();
        int call = lines.indexOf("order->>customer: " + customer.label() + " – potwierdzone przez agenta");
        assertTrue(call > lines.indexOf("zuul->>order: GET /{id}"), after.diagram().mermaidText());
        assertEquals("customer->>customer: operacja na bazie: Spring Data REST", lines.get(call + 1));
        assertEquals("order.html", after.checks().get(customer.id()).evidence().getFirst().file().replaceFirst("^.*/", ""));
    }

    @Test
    void rejectedCallGoesOutsideWithTheReasonAndUnprovenOneStays() {
        FlowService service = withModel(
            verdict("NOT_IN_FLOW", "src/main/java/com/ewolff/microservice/order/logic/OrderService.java", 37, "getPrice"));
        FlowService.DrawnFlow before = service.draw(service.find("POST /order").getFirst());
        TracedStep price = before.flow().uncertain().stream().filter(s -> s.evidence().file().endsWith("OrderService.java")).findFirst().orElseThrow();
        FlowService.DrawnFlow after = service.check(before, price.id());

        assertEquals(before.diagram(), after.diagram());
        assertEquals("powód", after.flow().outside().getLast().reason());
        assertEquals(2, after.flow().uncertain().size());

        FlowService lying = withModel(verdict("BELONGS", "src/main/java/Nothing.java", 1, "getPrice"));
        FlowService.DrawnFlow unproven = lying.check(before, price.id());
        assertEquals(before.flow(), unproven.flow());
        assertEquals(Verdict.UNDECIDABLE, unproven.checks().get(price.id()).verdict());
    }

    @Test
    void architectDecidesUncertainCallsAndCanTakeItBack() {
        FlowService service = withModel("ewolff-microservice", null);
        FlowStart start = service.find("GET /order/{id}").getFirst();
        FlowService.DrawnFlow before = service.draw(start);
        List<TracedStep> uncertain = before.flow().uncertain();
        String customer = uncertain.stream().filter(s -> s.to().equals("customer")).findFirst().orElseThrow().id();
        String other = uncertain.stream().map(TracedStep::id).filter(id -> !id.equals(customer)).findFirst().orElseThrow();

        FlowService.DrawnFlow after = service.decide(service.decide(before, customer, true), other, false);
        assertEquals(uncertain.size() - 2, after.flow().uncertain().size());
        assertTrue(after.diagram().mermaidText().contains(" – podane przez architekta"), after.diagram().mermaidText());
        assertEquals(OutsideCall.BY_ARCHITECT, after.flow().outside().getLast().reason());
        assertEquals(java.util.Map.of(customer, true, other, false), after.decisions().entrySet().stream()
            .collect(java.util.stream.Collectors.toMap(java.util.Map.Entry::getKey, e -> e.getValue().belongs())));
        assertEquals(after.flow(), service.draw(start).flow());

        assertThrows(IllegalArgumentException.class, () -> service.decide(after, customer, false));
        assertEquals(before.flow(), service.decide(service.decide(after, customer, null), other, null).flow());
        assertEquals(List.of(), sent);
    }

    @Test
    void toolCallsAreUndecidableWithoutAskingTheModel() {
        FlowService service = withModel("spring-petclinic-microservices", null);
        FlowService.DrawnFlow drawn = service.draw(service.find("POST /api/genai/chatclient").getFirst());
        for (TracedStep step : drawn.flow().uncertain()) {
            assertEquals(Verdict.UNDECIDABLE, service.check(drawn, step.id()).checks().get(step.id()).verdict());
        }
        assertEquals(List.of(), sent);
        assertThrows(IllegalArgumentException.class, () -> service.check(drawn, "n99"));
    }
}
