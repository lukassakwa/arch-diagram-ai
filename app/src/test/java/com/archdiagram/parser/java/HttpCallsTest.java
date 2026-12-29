package com.archdiagram.parser.java;

import com.archdiagram.model.HttpCall;
import com.archdiagram.parser.compose.EnvVar;
import com.archdiagram.parser.properties.SpringConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wywolania HTTP, ktorych nie ma w repozytoriach wzorcowych. */
class HttpCallsTest {

    @TempDir
    Path repo;

    private JavaFacts parse(String properties, List<EnvVar> environment, String... sources) throws IOException {
        Path java = Files.createDirectories(repo.resolve("src/main/java"));
        for (int i = 0; i < sources.length; i++) {
            Files.writeString(java.resolve("F" + i + ".java"), sources[i]);
        }
        Files.createDirectories(repo.resolve("src/main/resources"));
        Files.writeString(repo.resolve("src/main/resources/application.properties"), properties);
        return new JavaFactsParser().parse(repo, repo, SpringConfig.load(repo, repo, environment));
    }

    private static List<String> texts(List<HttpCall> calls) {
        return calls.stream().map(c -> c.method() + " " + c.targetHost() + " " + c.path()).toList();
    }

    @Test
    void feignClientInheritsMappingsAndIsNotAnEndpointOfTheCaller() throws IOException {
        JavaFacts facts = parse("", List.of(),
            "@FeignClient(name = \"card-service\") interface CardClient extends CardApi {}",
            """
            interface CardApi {
              String PREFIX = "api/";
              @RequestMapping(value = PREFIX + "card/{id}", method = RequestMethod.GET) Card get(Long id);
              @PostMapping(PREFIX + "cards") void add(Card card);
            }""",
            "@FeignClient(name = \"x\", url = \"${stock.url}/v1\", path = \"/items\") interface Stock { @GetMapping List<Item> all(); }");

        assertEquals(List.of("GET card-service /api/card/{id}", "POST card-service /api/cards"), texts(facts.calls()).subList(0, 2));
        assertTrue(facts.exposes().isEmpty(), facts.exposes().toString());
    }

    @Test
    void addressComesFromConfigurationAndComposeVariableWins() throws IOException {
        String client = """
            class StockClient {
              private final String url;
              private RestTemplate rest;
              StockClient(@Value("${stock.service-url}") String url) { this.url = url; }
              Item get(long id) { return rest.getForObject(url + "/items/" + id, Item.class); }
              void remove(long id) { rest.exchange(url + "/items/{id}", HttpMethod.DELETE, null, Void.class, id); }
            }""";
        assertEquals(List.of("GET localhost /items/{}", "DELETE localhost /items/{id}"),
            texts(parse("stock.service-url=http://localhost:8081", List.of(), client).calls()));
        assertEquals("GET stock /items/{}", texts(parse("stock.service-url=http://localhost:8081",
            List.of(new EnvVar("STOCK_SERVICEURL", "http://stock:8081", null)), client).calls()).get(0));
    }

    @Test
    void webClientWithBaseUrlAndGatewayRoutesInCode() throws IOException {
        JavaFacts facts = parse("", List.of(), """
            class Clients {
              private final WebClient client = WebClient.builder().baseUrl("http://billing:8080/api").build();
              void pay() {
                client
                  .post()
                  .uri("/payments")
                  .retrieve();
              }
              RouteLocator routes(RouteLocatorBuilder b) {
                return b.routes().route(r -> r.path("/orders/**").filters(f -> f.addRequestHeader("a", "b").stripPrefix(1)).uri("lb://order")).build();
              }
            }""");

        assertEquals(List.of("POST billing /api/payments"), texts(facts.calls()));
        assertEquals(6, facts.calls().get(0).evidence().line(), "dowod to linia z adresem, a nie poczatek lancucha");
        assertEquals("order", facts.gatewayRoutes().get(0).targetHost());
        assertEquals("/orders/**", facts.gatewayRoutes().get(0).path());
        assertEquals(List.of("StripPrefix=1"), facts.gatewayRoutes().get(0).filters());
    }

    @Test
    void unreadableFileIsReportedAndTheRestIsStillRead() throws IOException {
        JavaFacts facts = parse("", List.of(), "class Broken {",
            "record Dto(int id) {} class A { @GetMapping(\"/a\") String a() { return switch (1) { default -> \"a\"; }; } }");

        assertEquals(1, facts.exposes().size());
        assertEquals(1, facts.problems().size());
    }
}
