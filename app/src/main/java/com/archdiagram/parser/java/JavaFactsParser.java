package com.archdiagram.parser.java;

import com.archdiagram.flow.StartKind;
import com.archdiagram.model.Endpoint;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.TopicUse;
import com.archdiagram.parser.properties.SpringConfig;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MemberValuePair;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.NormalAnnotationExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.MalformedInputException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Odczytuje endpointy, topiki, wywolania HTTP i trasy z kodu Java jednego mikroserwisu. */
public final class JavaFactsParser {

    private static final Map<String, String> MAPPINGS = Map.of(
        "GetMapping", "GET",
        "PostMapping", "POST",
        "PutMapping", "PUT",
        "DeleteMapping", "DELETE",
        "PatchMapping", "PATCH",
        "RequestMapping", Endpoint.ANY_METHOD);

    private static final Map<String, String> CLIENT_METHODS = Map.ofEntries(
        Map.entry("getForObject", "GET"), Map.entry("getForEntity", "GET"), Map.entry("headForHeaders", "HEAD"),
        Map.entry("postForObject", "POST"), Map.entry("postForEntity", "POST"), Map.entry("postForLocation", "POST"),
        Map.entry("patchForObject", "PATCH"), Map.entry("put", "PUT"), Map.entry("delete", "DELETE"),
        Map.entry("exchange", ""), Map.entry("execute", ""));
    private static final Set<String> HTTP_METHODS = Set.of("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD", "OPTIONS");

    private static final Set<String> STARTUP_ANNOTATIONS = Set.of("PostConstruct");
    private static final Set<String> STARTUP_INTERFACES = Set.of("CommandLineRunner", "ApplicationRunner");
    private static final Set<String> PATH_FILTERS = Set.of("stripPrefix", "prefixPath", "rewritePath", "setPath");

    private static final Pattern URL = Pattern.compile("(?:https?|lb)://([^/:{}?#]+)(?::[^/?#]*)?([/?#].*)?");

    private static final int MAX_CODE = 80;

    record SourceFile(String label, List<String> lines, CompilationUnit unit) {

        Evidence evidence(Node node) {
            int line = node.getBegin().map(p -> p.line).orElse(0);
            return new Evidence(label, line, line >= 1 && line <= lines.size() ? lines.get(line - 1).strip() : "");
        }
    }

    public JavaFacts parse(Path repoRoot, Path moduleDir) {
        return parse(repoRoot, moduleDir, SpringConfig.EMPTY);
    }

    public JavaFacts parse(Path repoRoot, Path moduleDir, SpringConfig config) {
        List<String> problems = new ArrayList<>();
        List<SourceFile> files = readSources(repoRoot, moduleDir.resolve("src/main/java"), problems);
        Map<String, ClassOrInterfaceDeclaration> types = new LinkedHashMap<>();
        files.forEach(f -> f.unit().findAll(ClassOrInterfaceDeclaration.class)
            .forEach(t -> types.putIfAbsent(t.getNameAsString(), t)));
        return new ModuleReader(types, new TextEvaluator(types, config), config).read(files, problems);
    }

    private static List<SourceFile> readSources(Path repoRoot, Path srcRoot, List<String> problems) {
        if (!Files.isDirectory(srcRoot)) {
            return List.of();
        }
        JavaParser parser = new JavaParser(new ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        List<SourceFile> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String label = repoRoot.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
                try {
                    List<String> lines = Files.readAllLines(file);
                    ParseResult<CompilationUnit> result = parser.parse(String.join("\n", lines));
                    if (result.isSuccessful() && result.getResult().isPresent()) {
                        files.add(new SourceFile(label, lines, result.getResult().get()));
                        continue;
                    }
                } catch (MalformedInputException e) {
                }
                problems.add("Nie udalo sie odczytac pliku " + label + ".");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    private static final class ModuleReader {

        private final Map<String, ClassOrInterfaceDeclaration> types;
        private final TextEvaluator evaluator;
        private final SpringConfig config;

        private final List<Endpoint> endpoints = new ArrayList<>();
        private final List<TopicUse> publishes = new ArrayList<>();
        private final List<TopicUse> consumes = new ArrayList<>();
        private final List<HttpCall> calls = new ArrayList<>();
        private final List<GatewayRoute> gatewayRoutes = new ArrayList<>();
        private final List<JavaStart> starts = new ArrayList<>();
        private final Map<String, Evidence> annotations = new LinkedHashMap<>();
        private final CodeIndexBuilder.Connections connections = new CodeIndexBuilder.Connections();
        private final Map<CompilationUnit, SourceFile> filesByUnit = new IdentityHashMap<>();

        ModuleReader(Map<String, ClassOrInterfaceDeclaration> types, TextEvaluator evaluator, SpringConfig config) {
            this.types = types;
            this.evaluator = evaluator;
            this.config = config;
        }

        JavaFacts read(List<SourceFile> files, List<String> problems) {
            Set<String> implemented = new LinkedHashSet<>();
            types.values().stream().filter(t -> !t.isInterface())
                .forEach(t -> t.getImplementedTypes().forEach(i -> implemented.add(i.getNameAsString())));
            files.forEach(f -> filesByUnit.put(f.unit(), f));
            for (SourceFile file : files) {
                for (ClassOrInterfaceDeclaration type : file.unit().findAll(ClassOrInterfaceDeclaration.class)) {
                    type.getAnnotations().forEach(a -> annotations.putIfAbsent(
                        a.getName().getIdentifier(), file.evidence(a)));
                    readType(type, file, implemented);
                }
                for (MethodCallExpr call : file.unit().findAll(MethodCallExpr.class)) {
                    readKafkaPublish(call, file);
                    readHttpCall(call, file);
                }
            }
            CodeIndexBuilder codeBuilder = new CodeIndexBuilder(files, connections);
            CodeIndex code = codeBuilder.build();
            starts.addAll(codeBuilder.creationStarts());
            return new JavaFacts(endpoints, publishes, consumes, calls, gatewayRoutes, annotations, starts, code, problems);
        }

        private void readType(ClassOrInterfaceDeclaration type, SourceFile file, Set<String> implemented) {
            Optional<AnnotationExpr> feign = type.getAnnotationByName("FeignClient");
            if (feign.isPresent()) {
                readFeignClient(type, feign.get(), file);
                return;
            }
            type.getAnnotationByName("RepositoryRestResource").ifPresent(a -> readRestRepository(a, file));
            for (MethodDeclaration method : type.getMethods()) {
                readKafkaListener(method, file);
                readOwnStart(type, method, file);
                if (!type.isInterface() || implemented.contains(type.getNameAsString())) {
                    mapping(method, basePath(type)).ifPresent(m -> addEndpoint(new Endpoint(m.httpMethod(),
                        join(contextPath(), m.path()), file.evidence(m.annotation())), signature(method)));
                }
            }
        }

        private void addEndpoint(Endpoint endpoint, String javaMethod) {
            endpoints.add(endpoint);
            starts.add(new JavaStart(StartKind.HTTP, endpoint.method(), endpoint.path(), javaMethod, endpoint.evidence()));
        }

        private void readOwnStart(ClassOrInterfaceDeclaration type, MethodDeclaration method, SourceFile file) {
            boolean runner = method.getNameAsString().equals("run") && type.getImplementedTypes().stream()
                .anyMatch(t -> STARTUP_INTERFACES.contains(t.getNameAsString()));
            if (runner || EventListeners.isStart(method) || STARTUP_ANNOTATIONS.stream().anyMatch(a -> method.getAnnotationByName(a).isPresent())) {
                starts.add(new JavaStart(StartKind.STARTUP, null, null, signature(method), file.evidence(method.getName())));
            }
            if (method.getAnnotationByName("Scheduled").isPresent() || method.getAnnotationByName("Schedules").isPresent()) {
                starts.add(new JavaStart(StartKind.SCHEDULED, null, null, signature(method), file.evidence(method.getName())));
            }
        }

        private static String signature(MethodDeclaration method) {
            return CodeIndexBuilder.signature(method);
        }

        private record Mapping(String httpMethod, String path, AnnotationExpr annotation) {
        }

        private String basePath(ClassOrInterfaceDeclaration type) {
            return type.getAnnotationByName("RequestMapping").flatMap(this::path).orElse("");
        }

        private String contextPath() {
            return config.value("server.servlet.context-path").or(() -> config.value("spring.webflux.base-path")).orElse("");
        }

        private Optional<Mapping> mapping(MethodDeclaration method, String basePath) {
            return method.getAnnotations().stream()
                .filter(a -> MAPPINGS.containsKey(a.getNameAsString()))
                .findFirst()
                .map(a -> new Mapping(
                    attribute(a, "method").map(this::firstName).orElse(MAPPINGS.get(a.getNameAsString())),
                    mappedPath(basePath, path(a).orElse("")), a));
        }

        private static String mappedPath(String basePath, String path) {
            String joined = join(basePath, path);
            return joined.isEmpty() ? "/" : joined;
        }

        private Optional<String> path(AnnotationExpr annotation) {
            return attribute(annotation, "value").or(() -> attribute(annotation, "path")).map(this::firstText);
        }

        private void readRestRepository(AnnotationExpr annotation, SourceFile file) {
            if (attribute(annotation, "exported").map(Object::toString).orElse("true").equals("false")) {
                return;
            }
            attribute(annotation, "path").map(this::firstText).ifPresent(resource -> {
                String base = join(join(contextPath(), config.value("spring.data.rest.base-path").orElse("")), "/" + resource);
                Evidence evidence = file.evidence(annotation);
                for (String method : List.of("GET", "POST")) {
                    addEndpoint(new Endpoint(method, base, evidence), null);
                }
                for (String method : List.of("GET", "PUT", "PATCH", "DELETE")) {
                    addEndpoint(new Endpoint(method, base + "/{id}", evidence), null);
                }
            });
        }

        private void readKafkaListener(MethodDeclaration method, SourceFile file) {
            for (AnnotationExpr annotation : method.getAnnotations()) {
                if (!annotation.getNameAsString().equals("KafkaListener")) {
                    continue;
                }
                String payloadType = method.getParameters().stream()
                    .map(Parameter::getTypeAsString)
                    .filter(t -> !t.equals("Acknowledgment"))
                    .findFirst().orElse(null);
                boolean pattern = attribute(annotation, "topics").isEmpty();
                attribute(annotation, "topics").or(() -> attribute(annotation, "topicPattern"))
                    .map(this::texts).orElse(List.of())
                    .forEach(topic -> {
                        consumes.add(new TopicUse(topic, payloadType, file.evidence(annotation), pattern));
                        starts.add(new JavaStart(StartKind.TOPIC, null, topic, signature(method), file.evidence(annotation), pattern));
                    });
            }
        }

        private void readKafkaPublish(MethodCallExpr call, SourceFile file) {
            if (!call.getNameAsString().equals("send") && !call.getNameAsString().equals("sendDefault")
                || call.getArguments().isEmpty()
                || call.getScope().isEmpty() || !isKafkaTemplateField(call, call.getScope().get().toString())) {
                return;
            }
            Optional<ObjectCreationExpr> record = call.getArguments().size() == 1 ? producerRecord(call.getArgument(0)) : Optional.empty();
            List<Expression> arguments = record.map(ObjectCreationExpr::getArguments).orElse(call.getArguments());
            String topic = call.getNameAsString().equals("sendDefault") || arguments.size() < 2 ? TextEvaluator.UNKNOWN
                : evaluator.evaluate(arguments.getFirst());
            if (topic.contains(TextEvaluator.UNKNOWN)) {
                unrecognized(call, "wysłanie na topik o nieustalonej nazwie: " + call.getNameAsString() + shortText(call.getArguments()), file);
                return;
            }
            TopicUse use = new TopicUse(topic, payloadType(call, arguments.getLast()), file.evidence(call));
            publishes.add(use);
            connections.publishes().put(call, use);
        }

        private static Optional<ObjectCreationExpr> producerRecord(Expression e) {
            Optional<Expression> value = !(e instanceof NameExpr variable) ? Optional.of(e)
                : TextEvaluator.enclosingMethod(e).stream().flatMap(m -> m.findAll(VariableDeclarator.class).stream())
                    .filter(v -> v.getNameAsString().equals(variable.getNameAsString())).findFirst()
                    .flatMap(VariableDeclarator::getInitializer);
            return value.filter(ObjectCreationExpr.class::isInstance).map(ObjectCreationExpr.class::cast)
                .filter(r -> r.getType().getNameAsString().equals("ProducerRecord"));
        }

        private void unrecognized(MethodCallExpr call, String label, SourceFile file) {
            connections.unrecognized().put(call, new CodeIndexBuilder.Unrecognized(label, file.evidence(call.getName())));
        }

        private static String shortText(List<Expression> arguments) {
            String text = arguments.stream().map(Object::toString).collect(Collectors.joining(", ", "(", ")")).replaceAll("\\s+", " ");
            return text.length() <= MAX_CODE ? text : text.substring(0, MAX_CODE - 1) + "…";
        }

        private static boolean isKafkaTemplateField(Node node, String scope) {
            String name = scope.replaceFirst("^this\\.", "");
            return node.findAncestor(ClassOrInterfaceDeclaration.class)
                .flatMap(type -> type.getFieldByName(name))
                .filter(f -> f.getElementType().asString().startsWith("KafkaTemplate")).isPresent();
        }

        private static String payloadType(Node node, Expression payload) {
            if (!(payload instanceof NameExpr variable)) {
                return null;
            }
            String name = variable.getNameAsString();
            Optional<MethodDeclaration> method = TextEvaluator.enclosingMethod(node);
            Stream<String> parameters = method.stream().flatMap(m -> m.getParameters().stream())
                .filter(p -> p.getNameAsString().equals(name)).map(Parameter::getTypeAsString);
            Stream<String> locals = method.stream().flatMap(m -> m.findAll(VariableDeclarator.class).stream())
                .filter(v -> v.getNameAsString().equals(name)).map(VariableDeclarator::getTypeAsString);
            Stream<String> fields = node.findAncestor(ClassOrInterfaceDeclaration.class).stream()
                .flatMap(t -> t.getFieldByName(name).stream()).map(f -> f.getElementType().asString());
            return Stream.of(parameters, locals, fields).flatMap(s -> s).findFirst().orElse(null);
        }

        private void readFeignClient(ClassOrInterfaceDeclaration client, AnnotationExpr annotation, SourceFile file) {
            String name = Stream.of("name", "value", "serviceId")
                .flatMap(a -> attribute(annotation, a).map(this::firstText).stream()).findFirst().orElse("");
            Matcher url = URL.matcher(withScheme(attribute(annotation, "url").map(this::firstText).orElse("")));
            String host = url.matches() ? url.group(1) : withScheme(name).replaceFirst("^\\w+://", "");
            if (host.isBlank() || host.contains(TextEvaluator.UNKNOWN) || host.contains("$")) {
                connections.unrecognized().put(client, new CodeIndexBuilder.Unrecognized(
                    "wywołanie HTTP pod nieustalony adres: klient Feign " + client.getNameAsString(), file.evidence(annotation)));
                return;
            }
            String base = join(url.matches() && url.group(2) != null ? url.group(2) : "",
                attribute(annotation, "path").map(this::firstText).orElse(""));
            Evidence evidence = file.evidence(annotation);
            Map<Node, HttpCall> byMethod = new IdentityHashMap<>();
            connections.feign().put(client, byMethod);
            clientMethods(client, new LinkedHashSet<>()).forEach(method -> {
                String typePath = method.findAncestor(ClassOrInterfaceDeclaration.class).map(this::basePath).orElse("");
                mapping(method, join(base, typePath)).ifPresent(m -> {
                    String httpMethod = m.httpMethod().equals(Endpoint.ANY_METHOD) ? "GET" : m.httpMethod();
                    calls.add(new HttpCall(host, httpMethod, m.path(), evidence));
                    byMethod.put(method, new HttpCall(host, httpMethod, m.path(), method.findCompilationUnit()
                        .map(filesByUnit::get).map(f -> f.evidence(m.annotation())).orElse(evidence)));
                });
            });
        }

        private List<MethodDeclaration> clientMethods(ClassOrInterfaceDeclaration type, Set<String> visited) {
            List<MethodDeclaration> methods = new ArrayList<>(type.getMethods());
            type.getExtendedTypes().stream().map(t -> types.get(t.getNameAsString()))
                .filter(t -> t != null && visited.add(t.getNameAsString()))
                .forEach(t -> methods.addAll(clientMethods(t, visited)));
            return methods;
        }

        private void readHttpCall(MethodCallExpr call, SourceFile file) {
            String name = call.getNameAsString();
            boolean fluent = name.equals("uri");
            if (call.getArguments().isEmpty() || call.getScope().isEmpty()
                || !fluent && !CLIENT_METHODS.containsKey(name)) {
                return;
            }
            String text = evaluator.evaluate(call.getArgument(0));
            if (fluent && text.startsWith("/")) {
                text = clientBaseUrl(call).map(base -> join(base, evaluator.evaluate(call.getArgument(0)))).orElse(text);
            }
            Matcher url = URL.matcher(text);
            if (!url.matches()) {
                if (isHttpClient(call, fluent)) {
                    unrecognized(call, "wywołanie HTTP pod nieustalony adres: " + name + shortText(call.getArguments()), file);
                }
                return;
            }
            String path = url.group(2) == null ? "/" : url.group(2);
            Optional<String> routePath = fluent ? gatewayPath(call) : Optional.empty();
            if (routePath.isPresent()) {
                gatewayRoutes.add(new GatewayRoute(url.group(1), routePath.get(), gatewayFilters(call),
                    file.evidence(call.getName())));
                return;
            }
            HttpCall http = new HttpCall(url.group(1), fluent ? fluentMethod(call) : clientMethod(call), path,
                file.evidence(call.getName()));
            calls.add(http);
            connections.http().put(call, http);
        }

        private boolean isHttpClient(MethodCallExpr call, boolean fluent) {
            Expression scope = call.getScope().orElseThrow();
            if (fluent) {
                return gatewayPath(call).isEmpty() && scope instanceof MethodCallExpr before
                    && (HTTP_METHODS.contains(before.getNameAsString().toUpperCase(Locale.ROOT)) || before.getNameAsString().equals("method")
                        || scope.toString().startsWith("HttpRequest.newBuilder"));
            }
            String type = scope instanceof ObjectCreationExpr created ? created.getType().getNameAsString()
                : payloadType(call, scope instanceof FieldAccessExpr field && field.getScope().isThisExpr()
                    ? field.getNameAsExpression() : scope);
            return call.getNameAsString().matches("(get|post|patch)For\\w+|headForHeaders")
                || type != null && type.matches("(Test)?RestTemplate|RestOperations");
        }

        private static String clientMethod(MethodCallExpr call) {
            String fixed = CLIENT_METHODS.get(call.getNameAsString());
            return !fixed.isEmpty() ? fixed : call.getArguments().stream().skip(1)
                .map(a -> a.toString().replaceFirst("^.*\\.", "")).filter(HTTP_METHODS::contains).findFirst().orElse("GET");
        }

        private static String fluentMethod(MethodCallExpr uri) {
            for (Expression scope = uri; scope instanceof MethodCallExpr call; scope = call.getScope().orElse(null)) {
                String name = call.getNameAsString().toUpperCase(Locale.ROOT);
                if (HTTP_METHODS.contains(name)) {
                    return name;
                }
                if (name.equals("METHOD") && !call.getArguments().isEmpty()) {
                    return call.getArgument(0).toString().replaceFirst("^.*\\.", "");
                }
            }
            return "GET";
        }

        private Optional<String> gatewayPath(MethodCallExpr uri) {
            for (Expression scope = uri; scope instanceof MethodCallExpr call; scope = call.getScope().orElse(null)) {
                if (call.getNameAsString().equals("path") && !call.getArguments().isEmpty()) {
                    return Optional.of(evaluator.evaluate(call.getArgument(0)));
                }
            }
            return Optional.empty();
        }

        private List<String> gatewayFilters(MethodCallExpr uri) {
            List<String> filters = new ArrayList<>();
            for (Expression scope = uri; scope instanceof MethodCallExpr call; scope = call.getScope().orElse(null)) {
                if (call.getNameAsString().equals("filters")) {
                    call.getArguments().stream().flatMap(a -> a.findAll(MethodCallExpr.class, Node.TreeTraversal.POSTORDER).stream())
                        .filter(f -> PATH_FILTERS.contains(f.getNameAsString()))
                        .forEach(f -> filters.add(f.getNameAsString().substring(0, 1).toUpperCase(Locale.ROOT)
                            + f.getNameAsString().substring(1) + "=" + f.getArguments().stream().map(this::filterArgument)
                                .collect(Collectors.joining(","))));
                }
            }
            return filters;
        }

        private String filterArgument(Expression argument) {
            return argument.isIntegerLiteralExpr() ? argument.toString() : evaluator.evaluate(argument);
        }

        private Optional<String> clientBaseUrl(MethodCallExpr call) {
            Set<String> bases = new LinkedHashSet<>();
            call.findAncestor(ClassOrInterfaceDeclaration.class).ifPresent(type ->
                type.findAll(MethodCallExpr.class).stream()
                    .filter(c -> !c.getArguments().isEmpty())
                    .filter(c -> c.getNameAsString().equals("baseUrl") || c.getNameAsString().equals("create")
                        && c.getScope().map(Object::toString).orElse("").matches("WebClient|RestClient"))
                    .map(c -> evaluator.evaluate(c.getArgument(0)))
                    .filter(base -> URL.matcher(base).matches())
                    .forEach(bases::add));
            return bases.size() == 1 ? bases.stream().findFirst() : Optional.empty();
        }

        private static String withScheme(String address) {
            return address.isEmpty() || address.contains("://") ? address : "http://" + address;
        }

        private static Optional<Expression> attribute(AnnotationExpr annotation, String name) {
            if (annotation instanceof NormalAnnotationExpr normal) {
                return normal.getPairs().stream().filter(p -> p.getNameAsString().equals(name))
                    .map(MemberValuePair::getValue).findFirst();
            }
            return annotation instanceof SingleMemberAnnotationExpr single && name.equals("value")
                ? Optional.of(single.getMemberValue()) : Optional.empty();
        }

        private List<String> texts(Expression value) {
            List<Expression> items = value instanceof ArrayInitializerExpr array ? array.getValues() : List.of(value);
            return items.stream().map(evaluator::evaluate).filter(t -> !t.contains(TextEvaluator.UNKNOWN)).toList();
        }

        private String firstText(Expression value) {
            Expression first = first(value);
            return first == null ? "" : evaluator.evaluate(first);
        }

        private String firstName(Expression value) {
            Expression first = first(value);
            return first instanceof FieldAccessExpr field ? field.getNameAsString() : String.valueOf(first);
        }

        private static Expression first(Expression value) {
            return value instanceof ArrayInitializerExpr array
                ? array.getValues().isEmpty() ? null : array.getValues().get(0) : value;
        }

        private static String join(String base, String path) {
            if (base.isEmpty() || base.equals("/")) {
                return path.isEmpty() || path.startsWith("/") || path.contains("://") ? path : "/" + path;
            }
            if (path.isEmpty()) {
                return base;
            }
            return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base)
                + (path.startsWith("/") ? path : "/" + path);
        }
    }
}
