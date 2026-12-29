package com.archdiagram.flow;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Route;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.java.JavaFactsParser;
import com.archdiagram.parser.java.JavaStart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Poczatek kazdego wzorca jest na liscie, ze sciezka widziana przez uzytkownika. */
class FlowStartsTest {

    static final List<String> REPOSITORIES = ExpectedFlows.REPOSITORIES;

    @TempDir
    Path dir;

    @ParameterizedTest
    @FieldSource("REPOSITORIES")
    void findsTheStartOfEveryExpectedFlow(String repository) {
        List<FlowStart> starts = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(ExpectedFlows.sources(repository), repository, dir, false,
            (step, status, detail) -> { }).starts();

        String all = starts.stream().map(FlowStart::toString).collect(Collectors.joining("\n"));
        for (ExpectedFlow flow : ExpectedFlows.read(repository).flows()) {
            assertEquals(1, starts.stream().filter(s -> FlowDiff.sameStart(s, flow.start())).count(), flow.id() + " wsrod:\n" + all);
        }
        assertEquals(starts.size(), starts.stream().map(FlowStart::id).distinct().count(), "powtorzone id:\n" + all);
    }

    @Test
    void mappingWithoutPathIsTheAddressOfTheClass() throws IOException {
        Files.createDirectories(dir.resolve("src/main/java"));
        Files.writeString(dir.resolve("src/main/java/A.java"), """
            @RequestMapping("/owners") class A { @PostMapping void a() { } @GetMapping("/") void b() { } }
            @RequestMapping("/") class B { @GetMapping void c() { } }
            class C { @GetMapping void d() { } }
            """);

        assertEquals(List.of("/owners", "/owners/", "/", "/"),
            new JavaFactsParser().parse(dir, dir).starts().stream().map(JavaStart::path).toList());
    }

    @Test
    void readsMethodsStartedByTheApplicationItself() throws IOException {
        Files.createDirectories(dir.resolve("src/main/java"));
        Files.writeString(dir.resolve("src/main/java/Jobs.java"), """
            class Jobs implements CommandLineRunner {
                @PostConstruct
                void init() { }
                public void run(String... args) { }
                @Scheduled(fixedRate = 1000)
                void clean() { }
                @KafkaListener(topics = {"a", "b"})
                void read(String text) { }
                void helper() { }
            }
            class Other { void run() { } }
            """);

        assertEquals(List.of("STARTUP null Jobs.init() 3", "STARTUP null Jobs.run(String) 4", "SCHEDULED null Jobs.clean() 6",
                "TOPIC a Jobs.read(String) 7", "TOPIC b Jobs.read(String) 7"),
            new JavaFactsParser().parse(dir, dir).starts().stream()
                .map(s -> s.kind() + " " + s.path() + " " + s.javaMethod() + " " + s.evidence().line()).toList());
    }

    @Test
    void pathGoesBackThroughEveryGatewayAndUnreachableEndpointHasNone() {
        Evidence e = new Evidence("a", 1, "a");
        List<RouteRule> routes = List.of(
            new RouteRule(new Route("gateway", "/orders", "ORDER-SERVICE", e), ""),
            new RouteRule(new Route("order", "/loop", "gateway", e), ""),
            new RouteRule(new Route("nginx", "/api/", "gateway", e), "/"));
        JavaStart endpoint = new JavaStart(StartKind.HTTP, "GET", "/{id}", "A.get()", e);

        List<FlowStart> starts = new FlowStarts(new EntryPaths(routes, Set.of("nginx"), Map.of("order-service", "order"))).find(
            new java.util.LinkedHashMap<>(Map.of("order", List.of(endpoint, endpoint, endpoint))));
        assertEquals(List.of("order GET /{id}", "order GET /{id} A.get()", "order GET /{id} #2"),
            starts.stream().map(FlowStart::id).toList());
        assertEquals("/api/orders/{id}", starts.getFirst().externalPath());
        assertEquals(null, new FlowStarts(new EntryPaths(routes, Set.of("nginx"), Map.of())).find(Map.of("internal", List.of(endpoint)))
            .getFirst().externalPath());
    }
}
