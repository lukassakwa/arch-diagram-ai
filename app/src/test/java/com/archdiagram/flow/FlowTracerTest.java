package com.archdiagram.flow;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Route;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.java.CodeIndex;
import com.archdiagram.parser.java.JavaFacts;
import com.archdiagram.parser.java.JavaFactsParser;
import com.archdiagram.parser.java.JavaStart;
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
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sledzenie wewnatrz serwisu, miedzy serwisami i podzial wywolan na trzy grupy. */
class FlowTracerTest {

    static final List<String> REPOSITORIES = ExpectedFlows.REPOSITORIES;

    private static final String SPRING_DATA = "import org.springframework.data.jpa.repository.JpaRepository;\n";

    private static final ArchitectureModel EMPTY = new ArchitectureModel("test", List.of(), List.of(), List.of(), List.of());
    private static final EntryPaths NO_ROUTES = new EntryPaths(List.of(), Set.of(), Map.of());

    @TempDir
    Path dir;

    @ParameterizedTest
    @FieldSource("REPOSITORIES")
    void everythingMatchesTheExpectedFlows(String repository) {
        AnalysisResult result = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(ExpectedFlows.sources(repository), repository, dir, false,
            (step, status, detail) -> { });

        ExpectedFlows expected = ExpectedFlows.read(repository);
        for (ExpectedFlow flow : expected.flows()) {
            TracedFlow traced = result.tracer().trace(start(result, flow));
            assertEquals(List.of(), FlowDiff.compare(traced, flow), flow.id());
            flow.outside().stream().filter(o -> o.startedBy() != null).forEach(o -> assertEquals(
                List.of(start(result, expected.flow(o.startedBy())).id()), traced.outside().stream()
                    .filter(a -> a.evidence().equals(o.evidence())).map(OutsideCall::startedBy).toList(), flow.id()));
        }
    }

    private static FlowStart start(AnalysisResult result, ExpectedFlow flow) {
        return result.starts().stream().filter(s -> FlowDiff.sameStart(s, flow.start())).findFirst().orElseThrow();
    }

    private List<String> trace(String javaMethod, String... files) throws IOException {
        JavaFacts facts = parse(files);
        List<FlowStart> starts = new FlowStarts(NO_ROUTES).find(Map.of("app", facts.starts()));
        FlowTracer tracer = new FlowTracer(EMPTY, starts, Map.of("app", facts.code()), NO_ROUTES, Map.of());
        FlowStart start = starts.stream().filter(s -> javaMethod.equals(s.javaMethod())).findFirst().orElseThrow();
        return tracer.trace(start).steps().stream()
            .map(s -> s.kind() + " " + s.label() + (s.condition() == null ? "" : " [" + s.condition() + "]")).toList();
    }

    private JavaFacts parse(String... files) throws IOException {
        for (int i = 0; i < files.length; i += 2) {
            Path file = dir.resolve("src/main/java").resolve(files[i]);
            Files.createDirectories(file.getParent());
            Files.writeString(file, files[i + 1]);
        }
        return new JavaFactsParser().parse(dir, dir);
    }

    @Test
    void classIsFoundByImportAndNotByShortName() throws IOException {
        assertEquals(List.of("DATABASE Store.right"), trace("C.get()",
            "a/Store.java", "package a;\n" + SPRING_DATA + "public interface Store extends JpaRepository<X, Long> { }",
            "a/Helper.java", "package a; public class Helper { Store s; public void run() { s.wrong(); } }",
            "b/Helper.java", "package b; public class Helper { a.Store s; public void run() { s.right(); } }",
            "c/C.java", """
                package c;
                import b.Helper;
                import org.library.Store;
                @RestController class C {
                    private Helper helper;
                    private Store store;
                    @GetMapping("/x") void get() { helper.run(); store.save(1); }
                }"""));
    }

    @Test
    void interfaceLeadsToItsOnlyImplementationAndIsNotGuessedWhenThereAreMore() throws IOException {
        String common = SPRING_DATA + """
            interface Repo extends JpaRepository<X, Long> { }
            interface One { void run(int a); }
            abstract class Base { Repo repo; void save() { repo.save(null); } }
            class OneImpl extends Base implements One { public void run(int a) { save(); } public void run() { repo.count(); } }
            interface Many { void run(); }
            class A implements Many { Repo repo; public void run() { repo.findAll(); } }
            class B implements Many { public void run() { } }
            @RestController class C {
                One one; Many many;
                @GetMapping("/x") void get() { many.run(); one.run(1); unknown.run(); }
            }""";
        assertEquals(List.of("DATABASE Repo.save"), trace("C.get()", "C.java", common));
    }

    @Test
    void conditionsComeFromBranchesAndEarlierReturns() throws IOException {
        assertEquals(List.of(
                "DATABASE Repo.a",
                "INTERNAL sprawdzenie: x == 0",
                "DATABASE Repo.b",
                "DATABASE Repo.c [x > 1 && ready()]",
                "DATABASE Repo.d [x > 1 && !ready()]",
                "DATABASE Repo.e [!(x > 1 && !ready())]",
                "DATABASE Repo.f [!(x > 1 && !ready()) && mode = 1]",
                "DATABASE Repo.g [!(x > 1 && !ready())]"),
            trace("C.get(int)", "C.java", SPRING_DATA + """
                interface Repo extends JpaRepository<X, Long> { }
                @RestController class C {
                    Repo repo;
                    @GetMapping("/x") int get(int x) {
                        repo.a();
                        if (x == 0) { throw new IllegalArgumentException(); }
                        repo.b();
                        if (x > 1) {
                            if (ready()) { repo.c(); } else { repo.d(); return 1; }
                        }
                        repo.e();
                        switch (mode) { case 1: repo.f(); break; default: }
                        return items.stream().map(i -> { if (i) { return 1; } return 2; }).count() + repo.g();
                    }
                }"""));
    }

    @Test
    void readsLambdasReferencesAndLocalVariablesButNotCatch() throws IOException {
        assertEquals(List.of("DATABASE Repo.findAll", "DATABASE Repo.one", "DATABASE Repo.two", "DATABASE Repo.three"),
            trace("C.get(Repo)", "C.java", SPRING_DATA + """
                interface Repo extends JpaRepository<X, Long> { default void both() { two(); } void two(); }
                class Helper { Repo r; void three(String s) { r.three(); } void three(int i) { r.wrong(); } }
                @RestController class C {
                    Repo repo;
                    @GetMapping("/x") void get(Repo other) {
                        try {
                            other.findAll().forEach(x -> one());
                            list.forEach(repo::both);
                            var helper = new Helper();
                            helper.three("a");
                            get(other);
                        } catch (Exception e) { repo.failed(); }
                    }
                    private void one() { repo.one(); }
                }"""));
    }

    @Test
    void feignCallPointsToTheClientMethodAndToThePlaceOfTheCall() throws IOException {
        JavaFacts facts = parse("C.java", """
            @FeignClient("cards") interface Cards extends CardApi { @GetMapping("/cards") List<Card> get(); }
            interface CardApi { @GetMapping("/cards/{id}") Card get(long id); }
            @RestController class C {
                Cards cards;
                @GetMapping("/x") void one() {
                    cards.get(5);
                }
            }""");
        FlowTracer tracer = new FlowTracer(EMPTY, List.of(), Map.of("app", facts.code()), NO_ROUTES,
            Map.of("cards", "card-service"));
        JavaStart s = facts.starts().getFirst();
        List<TracedStep> steps = tracer.trace(new FlowStart("x", "app", s.kind(), s.method(), s.path(), null, s.javaMethod(),
            s.evidence())).steps();

        assertEquals(1, steps.size(), steps.toString());
        TracedStep call = steps.getFirst();
        assertEquals("app -> card-service GET /cards/{id} 2 6", call.from() + " -> " + call.to() + " " + call.label() + " "
            + call.evidence().line() + " " + call.callSite().line());
    }

    @Test
    void constructorsAndBeansAreStartsOnlyWhenTheyLeadToACall() throws IOException {
        String source = SPRING_DATA + """
            interface Repo extends JpaRepository<X, Long> { }
            class Loader { Loader(Repo r) { r.load(); } }
            @Component class Warm { final List<X> all; Warm(Repo r) { all = r.findAll(); } }
            @Component class Quiet { Quiet(Repo r) { if (r == null) { throw new IllegalStateException(); } } }
            @Component class Fields { Loader loader = new Loader(null); }
            class NotASpringObject { NotASpringObject(Repo r) { r.findAll(); } }
            @Configuration class Config {
                @Bean Loader loader(Repo r) { return new Loader(r); }
                @Bean CommandLineRunner runner(Repo r) { return args -> r.save(null); }
                @Bean Object plain() { return new Object(); }
            }""";
        List<String> starts = new ArrayList<>(parse("Config.java", source).starts().stream()
            .map(s -> s.kind() + " " + s.javaMethod() + " " + s.evidence().line()).toList());

        assertEquals(List.of("STARTUP new Warm(Repo) 4", "STARTUP new Fields() 6", "STARTUP Config.loader(Repo) 9",
            "STARTUP Config.runner(Repo) 10"), starts);
        assertEquals(List.of("DATABASE Repo.load"), trace("Config.loader(Repo)", "Config.java", source));
        assertEquals(List.of("DATABASE Repo.load"), trace("new Fields()", "Config.java", source));
    }

    private List<String> traceSystem(List<RouteRule> routes, Map<String, String> sources) throws IOException {
        List<String> result = new ArrayList<>();
        print(traceFlow(routes, sources).steps(), "", result);
        return result;
    }

    private TracedFlow traceFlow(List<RouteRule> routes, Map<String, String> sources) throws IOException {
        Map<String, List<JavaStart>> javaStarts = new TreeMap<>();
        Map<String, CodeIndex> code = new TreeMap<>();
        for (Map.Entry<String, String> source : sources.entrySet()) {
            Path module = dir.resolve(source.getKey());
            Files.createDirectories(module.resolve("src/main/java"));
            Files.writeString(module.resolve("src/main/java/C.java"), source.getValue());
            JavaFacts facts = new JavaFactsParser().parse(dir, module);
            javaStarts.put(source.getKey(), facts.starts());
            code.put(source.getKey(), facts.code());
        }
        EntryPaths paths = new EntryPaths(routes, Set.of(), Map.of());
        List<FlowStart> starts = new FlowStarts(paths).find(javaStarts);
        return new FlowTracer(EMPTY, starts, code, paths, Map.of()).trace(starts.getFirst());
    }

    private static void print(List<TracedStep> steps, String indent, List<String> result) {
        for (TracedStep s : steps) {
            result.add(indent + s.id() + " " + s.from() + " -> " + s.to() + " " + s.label());
            print(s.nested(), indent + "  ", result);
        }
    }

    private static RouteRule route(String from, String prefix, String to, String targetPrefix) {
        return new RouteRule(new Route(from, prefix, to, new Evidence("conf", 1, prefix)), targetPrefix);
    }

    @Test
    void callThroughGatewayFollowsTheLongestRoute() throws IOException {
        assertEquals(List.of("1 a -> gate GET /api/b/items/5?x=1", "  1.1 gate -> b GET /items/5?x=1",
                "    1.1.1 b -> gate GET /api/other", "      1.1.1.1 gate -> c GET /api/other"),
            traceSystem(List.of(route("gate", "/api", "c", "/api"), route("gate", "/api/b/", "b", "/")), Map.of(
                "a", """
                    @RestController class C { RestTemplate t;
                      @GetMapping("/x") void x() { t.getForObject("http://gate/api/b/items/5?x=1", X.class); } }""",
                "b", """
                    @RestController class C { RestTemplate t;
                      @GetMapping("/items/{id}") void x() { t.getForObject("http://gate/api/other", X.class); } }""")));
    }

    @Test
    void choosesTheClosestEndpointAndDoesNotGuessBetweenEqualOnes() throws IOException {
        assertEquals(List.of("1 a -> b GET /items/new", "  1.1 b -> right GET /", "2 a -> b GET /same"),
            traceSystem(List.of(), Map.of(
                "a", """
                    @RestController class C { RestTemplate t; @GetMapping("/x") void x() {
                      t.getForObject("http://b/items/new", X.class); t.getForObject("http://b/same", X.class); } }""",
                "b", """
                    @RestController class C { RestTemplate t;
                      @GetMapping("/items/{id}") void one() { t.getForObject("http://wrong/", X.class); }
                      @GetMapping("/items/new") void two() { t.getForObject("http://right/", X.class); }
                      @GetMapping(value = "/same", produces = "text/html") void html() { t.getForObject("http://wrong/", X.class); }
                      @GetMapping(value = "/same") void json() { t.getForObject("http://wrong/", X.class); } }""")));
    }

    @Test
    void loopsBetweenServicesAndGatewaysEnd() throws IOException {
        assertEquals(List.of("1 a -> b GET /y", "  1.1 b -> a GET /x", "2 a -> g GET /z", "  2.1 g -> h GET /z", "    2.1.1 h -> g GET /z"),
            traceSystem(List.of(route("g", "/", "h", ""), route("h", "/", "g", "")), Map.of(
                "a", """
                    @RestController class C { RestTemplate t; @GetMapping("/x") void x() {
                      t.getForObject("http://b/y", X.class); t.getForObject("http://g/z", X.class); } }""",
                "b", """
                    @RestController class C { RestTemplate t;
                      @GetMapping("/y") void y() { t.getForObject("http://a/x", X.class); } }""")));
    }

    @Test
    void messageReachesEveryListenerAndRepublishingEnds() throws IOException {
        assertEquals(List.of("1 a -> a t", "  1.1 a -> b t", "    1.1.1 b -> b t", "      1.1.1.1 b -> b t",
                "      1.1.1.2 b -> c t", "  1.2 a -> c t"),
            traceSystem(List.of(), Map.of(
                "a", """
                    @RestController class C { KafkaTemplate<String, String> k; @GetMapping("/x") void x() { k.send("t", "m"); } }""",
                "b", """
                    class C { KafkaTemplate<String, String> k; @KafkaListener(topics = "t") void on(String m) { k.send("t", m); } }""",
                "c", """
                    class C { @KafkaListener(topics = "t") void on(String m) { } }""")));
    }

    @Test
    void routeRulesWorkInBothDirections() {
        assertEquals("/items/5", route("g", "/api/x", "a", "").servicePath("/api/x/items/5").orElseThrow());
        assertEquals("/", route("g", "/order", "a", "/").servicePath("/order").orElseThrow());
        assertEquals("/v1/a", route("g", "/", "a", "/v1").servicePath("/a").orElseThrow());
        assertEquals("/a?q=1", route("g", "/x/*", "a", "").servicePath("/x/any/a?q=1").orElseThrow());
        assertTrue(route("g", "/orders", "a", "").servicePath("/orders-archive").isEmpty());
        assertTrue(route("g", "/orders", "a", null).servicePath("/orders").isEmpty());
    }

    private static List<String> uncertain(TracedFlow flow) {
        List<String> result = new ArrayList<>();
        for (TracedStep s : flow.uncertain()) {
            assertEquals(Certainty.UNCERTAIN, s.certainty());
            result.add(s.from() + " -> " + s.to() + " " + s.label() + (s.condition() == null ? "" : " [" + s.condition() + "]"));
            print(s.nested(), "  ", result);
        }
        return result;
    }

    private static List<String> outside(TracedFlow flow) {
        return flow.outside().stream().map(o -> o.serviceId() + " " + o.label() + " <- " + o.startedBy()).toList();
    }

    @Test
    void placesTheCodeDoesNotDecideAreUncertain() throws IOException {
        TracedFlow flow = traceFlow(List.of(route("gate", "/", "b", ""), route("gate", "/", "d", "")), Map.of(
            "a", """
                interface Many { void run(); }
                class One implements Many { RestTemplate t; public void run() { t.getForObject("http://b/one", X.class); } }
                class Two implements Many { public void run() { } }
                @RestController class C { RestTemplate t; Many many;
                  static final X EARLY = new RestTemplate().getForObject("http://b/static", X.class);
                  @GetMapping("/x") void x() {
                    many.run();
                    try { t.getForObject("http://b/same", X.class); }
                    catch (RestClientException e) { t.getForObject("http://b/spare", X.class); return; }
                    t.getForObject("http://gate/one", X.class);
                  } }""",
            "b", """
                @RestController class C { RestTemplate t;
                  @GetMapping("/one") void one() { t.getForObject("http://c/", X.class); }
                  @GetMapping(value = "/same", produces = "text/html") void html() { t.getForObject("http://c/html", X.class); }
                  @GetMapping("/same") void json() { }
                }"""));

        List<String> steps = new ArrayList<>();
        print(flow.steps(), "", steps);
        assertEquals(List.of("1 a -> b GET /same", "2 a -> gate GET /one"), steps);
        assertEquals(List.of("a -> b GET /one [działa implementacja One.run()]", "  n1.1 b -> c GET /",
            "b -> c GET /html [żądanie obsłuży C.html()]",
            "a -> b GET /spare [po błędzie RestClientException]",
            "gate -> b GET /one [brama wybierze b]", "  n4.1 b -> c GET /",
            "gate -> d GET /one [brama wybierze d]",
            "a -> b GET /static"), uncertain(flow));
        assertEquals(List.of(), outside(flow));
    }

    @Test
    void toolsBelongToTheFlowThatAsksTheModelAndToNoOther() throws IOException {
        String chat = """
            import org.springframework.ai.chat.client.ChatClient;
            class Tools { RestTemplate t;
              @Tool void find() { t.getForObject("http://b/found", X.class); }
              @Tool void nothing() { } }
            """;
        String ask = "@GetMapping(\"/ask\") void ask() { client.prompt().call(); }\n";
        String other = "@GetMapping(\"/other\") void other() { client.mutate(); }\n";
        String controller = chat + "@RestController class C { ChatClient client;\n";

        TracedFlow asking = traceFlow(List.of(), Map.of("a", controller + ask + other + "}"));
        assertEquals(List.of("a -> b GET /found [model wybierze narzędzie find]"), uncertain(asking));
        assertEquals("pytanie do modelu językowego", asking.steps().getFirst().label());

        TracedFlow notAsking = traceFlow(List.of(), Map.of("a", controller + other + ask + "}"));
        assertEquals(List.of(), notAsking.steps());
        assertEquals(List.of(), uncertain(notAsking));
        assertEquals(List.of("a GET /found <- a GET /ask"), outside(notAsking));
    }

    @Test
    void unusedClientMethodIsOutsideAndCallFromUnusedMethodIsUncertain() throws IOException {
        TracedFlow flow = traceFlow(List.of(), Map.of("a", """
            @FeignClient("b") interface B { @GetMapping("/used") X used(); @GetMapping("/unused") X unused();
              @GetMapping("/dead") X dead(); @GetMapping("/later") X later(); }
            @RestController class C { B b; KafkaTemplate<String, String> k;
              @GetMapping("/x") void x() { b.used(); }
              @GetMapping("/y") void y() { b.used(); b.later(); k.send("t", "m"); }
              void nobody() { b.used(); b.dead(); }
              @KafkaListener(topics = "in") void on(String m) { } }"""));

        assertEquals(List.of("a -> b GET /dead"), uncertain(flow));
        assertEquals(List.of("a GET /later <- a GET /y", "a t <- a GET /y", "a GET /unused <- null", "a in <- a topik in"),
            outside(flow));
    }

    @Test
    void callDoesNotEnterAnEndpointWithOtherTextAroundTheParameter() throws IOException {
        TracedFlow flow = traceFlow(List.of(), Map.of(
            "a", """
                @RestController class C { RestTemplate t; @GetMapping("/x") void x() {
                  t.getForObject("http://b/foo", X.class); t.getForObject("http://b/5.html", X.class);
                  t.getForObject("http://elsewhere/foo", X.class); } }""",
            "b", """
                @RestController class C { RestTemplate t;
                  @GetMapping("/{id}.html") void one() { t.getForObject("http://c/", X.class); } }"""));

        assertEquals(List.of("GET /foo 0 nie znaleziono endpointu", "GET /5.html 1 null", "GET /foo 0 null"),
            flow.steps().stream().map(s -> s.label() + " " + s.nested().size() + " " + s.note()).toList());
    }

    @Test
    void mappingWithoutMethodAcceptsEveryMethodButTheNamedOneIsCloser() throws IOException {
        Map<String, String> sources = Map.of(
            "a", """
                @RestController class C { RestTemplate t; @RequestMapping("/x") void x() {
                  t.postForObject("http://b/y", null, X.class); t.getForObject("http://b/y", X.class); } }""",
            "b", """
                @RestController class C { RestTemplate t;
                  @RequestMapping("/y") void any() { t.getForObject("http://any/", X.class); }
                  @GetMapping("/y") void get() { t.getForObject("http://get/", X.class); } }""");

        assertEquals(List.of("1 a -> b POST /y", "  1.1 b -> any GET /", "2 a -> b GET /y", "  2.1 b -> get GET /"),
            traceSystem(List.of(), sources));
        assertEquals("a ANY /x", traceFlow(List.of(), sources).start().id());
    }

    @Test
    void repeatedCallsDoNotExplode() throws IOException {
        StringBuilder levels = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            levels.append("void m%d() { m%d(); m%d(); }\n".formatted(i, i + 1, i + 1));
        }
        TracedFlow flow = traceFlow(List.of(), Map.of("a", SPRING_DATA + """
            interface Repo extends JpaRepository<X, Long> { }
            @RestController class C { Repo repo;
              @GetMapping("/x") void x() { m0(); repo.last(); }
              @GetMapping("/y") void y() { try { } catch (Exception e) { m0(); } }
              void m40() { repo.save(null); }
            """ + levels + "}"));

        assertTrue(flow.steps().size() < 1000, "krokow: " + flow.steps().size());
        assertEquals("Repo.last", flow.steps().getLast().label());
        assertTrue(flow.shortened().contains("a: C.m20()"), flow.shortened().toString());
    }

    @Test
    void placesWithUnknownTargetAreListedAsUnrecognized() throws IOException {
        TracedFlow flow = traceFlow(List.of(), Map.of("a", """
            @FeignClient(name = "${cards.host}") interface Cards { @GetMapping("/cards") X all(); }
            @RestController class C { KafkaTemplate<String, String> k; RestTemplate t; WebClient w; Cards cards; Map<String, X> map;
              @GetMapping("/x") void x(String name, String url) {
                k.send(name, "m");
                k.send(new ProducerRecord<>("known", "m"));
                var later = new ProducerRecord<String, String>("later", "m");
                k.send(later);
                if (url != null) { t.put(url, null); }
                w.post().uri(url).retrieve();
                cards.all();
                map.put(name, null); map.delete(name); }
              @GetMapping("/y") void y(String other) { t.getForObject(other, X.class); }
              void nobody(String z) { t.delete(z); } }"""));

        assertEquals(List.of("PUBLISH known", "PUBLISH later"), flow.steps().stream().map(s -> s.kind() + " " + s.label()).toList());
        assertEquals(List.of(
                "wysłanie na topik o nieustalonej nazwie: send(name, \"m\") null 4",
                "wywołanie HTTP pod nieustalony adres: put(url, null) url != null 8",
                "wywołanie HTTP pod nieustalony adres: uri(url) null 9",
                "wywołanie HTTP pod nieustalony adres: klient Feign Cards null 10",
                "wywołanie HTTP pod nieustalony adres: delete(z) null 13"),
            flow.unrecognized().stream().map(u -> u.label() + " " + u.condition() + " " + u.evidence().line()).toList());
        assertEquals(List.of("a wywołanie HTTP pod nieustalony adres: getForObject(other, X.class) <- a GET /y"), outside(flow));
        assertEquals(List.of(), uncertain(flow));
    }

    @Test
    void topicPatternReceivesMatchingTopics() throws IOException {
        assertEquals(List.of("1 a -> a order.new", "  1.1 a -> b order\\..*"),
            traceSystem(List.of(), Map.of(
                "a", """
                    @RestController class C { KafkaTemplate<String, String> k; @GetMapping("/x") void x() { k.send("order.new", "m"); } }""",
                "b", """
                    class C { @KafkaListener(topicPattern = "order\\\\..*") void on(String m) { } }""",
                "c", """
                    class C { @KafkaListener(topics = "order..*") void on(String m) { } }""")));
    }

    @Test
    void ownEventLeadsToItsListenersAndOnlySpringEventsAreStarts() throws IOException {
        String source = SPRING_DATA + """
            import org.springframework.boot.context.event.ApplicationReadyEvent;
            interface Repo extends JpaRepository<X, Long> { }
            interface Event { }
            record Created(int id) implements Event { }
            record Other(int id) { }
            class On { Repo repo;
              @EventListener void ready(ApplicationReadyEvent e) { repo.ready(); }
              @EventListener void created(Created e) { repo.created(); }
              @TransactionalEventListener(classes = Event.class, condition = "#e.id > 1") void any() { repo.any(); }
              @EventListener void other(Other e) { repo.other(); } }
            @RestController class C { ApplicationEventPublisher events; Repo repo;
              @GetMapping("/x") void x(Object unknown) {
                var event = new Created(1);
                events.publishEvent(event);
                repo.last(); }
              @GetMapping("/y") void y() { events.publishEvent(create()); } }""";
        assertEquals(List.of("DATABASE Repo.created", "DATABASE Repo.any [#e.id > 1]", "DATABASE Repo.last"),
            trace("C.x(Object)", "C.java", source));
        assertEquals(List.of("On.ready(ApplicationReadyEvent)"), parse("C.java", source).starts().stream()
            .filter(s -> s.kind() == StartKind.STARTUP).map(JavaStart::javaMethod).toList());
        assertEquals(List.of("zdarzenie nieustalonego typu: create()"), traceFlow(List.of(), Map.of("a", """
            class On { @EventListener void on(String e) { } }
            @RestController class C { ApplicationEventPublisher events;
              @GetMapping("/x") void x() { events.publishEvent(create()); events.publishEvent("tekst"); } }"""))
            .unrecognized().stream().map(UnrecognizedCall::label).toList());
    }

    @Test
    void elementsOfCollectionsHaveKnownTypes() throws IOException {
        assertEquals(List.of("DATABASE Repo.one", "DATABASE Repo.two", "DATABASE Repo.three", "DATABASE Repo.four",
                "DATABASE Repo.five"),
            trace("C.get()", "C.java", SPRING_DATA + """
                interface Repo extends JpaRepository<X, Long> { }
                class Y { Repo r; void one() { r.one(); } void two() { r.two(); } void three() { r.three(); }
                  void four() { r.four(); } void five() { r.five(); } }
                class Source { List<? extends Y> all() { return null; } }
                @RestController class C {
                    List<Y> ys; Y[] array; Source source; Map<String, Y> map;
                    @GetMapping("/x") void get() {
                        for (var y : ys) { y.one(); }
                        ys.forEach(y -> y.two());
                        this.ys.stream().filter(y -> y != null).map(y -> y).forEach(s -> { });
                        for (var y : array) { y.three(); }
                        source.all().stream().filter(a -> true).forEach((var y) -> y.four());
                        var copy = ys;
                        copy.stream().findFirst().ifPresent(y -> y.five());
                        map.forEach((k, y) -> y.one());
                    }
                }"""));
    }

    @Test
    void httpCallIsSentAfterItsBodyIsComputed() throws IOException {
        assertEquals(List.of("HTTP GET /body", "HTTP POST /send", "HTTP GET /request"), trace("C.get()", "C.java", """
            class Y { RestTemplate t; Object get() { return t.getForObject("http://b/body", X.class); } }
            @RestController class C { WebClient w; Y y;
                @GetMapping("/x") void get() {
                    w.post().uri("http://b/send").body(y.get()).retrieve().bodyToMono(X.class);
                    var request = w.get().uri("http://b/request");
                }
            }"""));
    }
}
