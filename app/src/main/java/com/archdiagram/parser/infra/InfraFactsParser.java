package com.archdiagram.parser.infra;

import com.archdiagram.model.Evidence;
import com.archdiagram.model.Roles;
import com.archdiagram.model.Route;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.ComposeService;
import com.archdiagram.parser.compose.EnvVar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Role i polaczenia kontenerow infrastruktury odczytane bez LLM, dzieki czemu nie zmieniaja sie miedzy przebiegami. */
public final class InfraFactsParser {

    private static final long MAX_CONFIG_SIZE = 256 * 1024;
    private static final Pattern CONFIG_FILE = Pattern.compile(
        "(?i).*\\.(conf|cfg|ya?ml|ini|toml|properties|template|tmpl|vcl|env)|caddyfile");
    private static final Pattern ADDRESS_VARIABLE = Pattern.compile(
        "(?i).*(HOST|HOSTS|SERVER|SERVERS|URL|URI|ADDR|ADDRESS|CONNECT|ENDPOINT)");
    private static final Pattern APACHE_ROUTE = Pattern.compile(
        "(?i)^\\s*ProxyPass(Match)?\\s+\"?(\\S+?)\"?\\s+\"?\\w+://[^/\\s\"]+([^\\s\"]*).*");
    private static final Pattern NGINX_LOCATION = Pattern.compile("^\\s*location\\s+(?:([=~^*]+)\\s+)?(\\S+)\\s*\\{?.*");
    private static final Pattern NGINX_UPSTREAM = Pattern.compile("^\\s*upstream\\s+([\\w.-]+)\\s*\\{?.*");
    private static final Pattern PROXY_TARGET = Pattern.compile("_pass\\s+\\w+://([\\w.-]+)(?::\\d+)?(/[^\\s;]*)?");
    private static final Pattern TRAEFIK_PATH = Pattern.compile("Path(?:Prefix)?(?:Strip)?[(:]\\s*[`'\"]?([^`'\",)]+)");

    private final Path repoDir;
    private final Path composeDir;
    private final ComposeFile compose;
    private final Set<String> serviceIds;

    public InfraFactsParser(Path repoDir, Path composeDir, ComposeFile compose, Set<String> serviceIds) {
        this.repoDir = repoDir.toAbsolutePath().normalize();
        this.composeDir = composeDir.toAbsolutePath().normalize();
        this.compose = compose;
        this.serviceIds = serviceIds;
    }

    public String role(ComposeService service) {
        String images = Stream.concat(Stream.ofNullable(service.image()), baseImages(service).stream())
            .map(image -> image.toLowerCase(Locale.ROOT)).collect(Collectors.joining(" "));
        String text = service.name().toLowerCase(Locale.ROOT) + " " + images.replaceAll("[^ ]*/", "");
        if (containsAny(text, "zookeeper", "etcd")) {
            return Roles.COORDINATION;
        }
        if (containsAny(text, "exporter", "kafka-ui", "kafdrop", "akhq", "adminer", "pgadmin", "phpmyadmin", "mongo-express",
            "prometheus", "grafana", "kibana", "logstash", "fluentd", "loki", "cadvisor")) {
            return Roles.MONITORING;
        }
        if (containsAny(text, "zipkin", "jaeger", "tempo", "otel")) {
            return Roles.TRACING;
        }
        if (containsAny(text, "kafka", "rabbitmq", "activemq", "redpanda", "artemis")) {
            return Roles.BROKER;
        }
        if (containsAny(text, "postgres", "mysql", "mariadb", "mongo", "oracle", "mssql", "cassandra", "elasticsearch")) {
            return Roles.DATABASE;
        }
        if (containsAny(text, "redis", "memcached", "hazelcast")) {
            return Roles.CACHE;
        }
        if (containsAny(text, "eureka", "consul")) {
            return Roles.SERVICE_DISCOVERY;
        }
        return containsAny(text, "nginx", "haproxy", "traefik", "envoy", "caddy", "httpd", "apache") ? Roles.REVERSE_PROXY : null;
    }

    private static boolean containsAny(String text, String... names) {
        return Stream.of(names).anyMatch(text::contains);
    }

    private List<String> baseImages(ComposeService service) {
        if (service.buildContext() == null) {
            return List.of();
        }
        Path dockerfile = composeDir.resolve(service.buildContext())
            .resolve(service.dockerfile() == null ? "Dockerfile" : service.dockerfile());
        return readInsideRepo(dockerfile).stream().map(String::strip)
            .filter(line -> line.toUpperCase(Locale.ROOT).startsWith("FROM "))
            .map(line -> line.substring(5).strip().split("\\s+")[0]).toList();
    }

    public List<Path> configPaths(ComposeService service) {
        Set<Path> paths = new LinkedHashSet<>();
        service.mounts().forEach(m -> paths.add(composeDir.resolve(m).normalize()));
        if (service.buildContext() != null) {
            Path context = composeDir.resolve(service.buildContext()).normalize();
            Path own = service.dockerfile() == null ? context : context.resolve(service.dockerfile()).normalize().getParent();
            paths.add(own);
        }
        return paths.stream().filter(p -> p.startsWith(repoDir) && !p.equals(repoDir) && !composeDir.startsWith(p)
            && Files.exists(p)).toList();
    }

    private List<Path> configFiles(ComposeService service) {
        List<Path> files = new ArrayList<>();
        for (Path path : configPaths(service)) {
            try (Stream<Path> walk = Files.walk(path)) {
                walk.filter(Files::isRegularFile)
                    .filter(f -> CONFIG_FILE.matcher(f.getFileName().toString()).matches())
                    .sorted().forEach(files::add);
            } catch (IOException e) {
            }
        }
        return files;
    }

    private List<String> readInsideRepo(Path file) {
        try {
            return Files.isRegularFile(file) && file.toRealPath().startsWith(repoDir.toRealPath())
                && Files.size(file) <= MAX_CONFIG_SIZE ? Files.readAllLines(file) : List.of();
        } catch (IOException e) {
            return List.of();
        }
    }

    public List<RouteRule> routes() {
        List<RouteRule> routes = new ArrayList<>();
        for (ComposeService service : compose.services()) {
            if (!serviceIds.contains(service.name())) {
                service.environment().forEach(v -> addFromVariable(service, v, routes));
                configFiles(service).forEach(f -> addFromFile(service, f, routes));
            }
        }
        compose.services().stream().filter(this::isTraefik).findFirst().ifPresent(traefik -> compose.services().stream()
            .filter(s -> s != traefik).forEach(s -> addTraefikRoute(traefik.name(), s, routes)));
        return routes;
    }

    private void addFromVariable(ComposeService from, EnvVar variable, List<RouteRule> routes) {
        if (variable.key().toUpperCase(Locale.ROOT).contains("ADVERTISED")) {
            return;
        }
        for (ComposeService target : compose.services()) {
            boolean wholeValue = ADDRESS_VARIABLE.matcher(variable.key()).matches()
                && variable.value().equals(target.name());
            if (target != from && (wholeValue || mentions(variable.value(), target))) {
                routes.add(RouteRule.withoutPath(new Route(from.name(), null, target.name(), variable.evidence())));
            }
        }
    }

    private void addFromFile(ComposeService from, Path file, List<RouteRule> routes) {
        List<String> lines = readInsideRepo(file);
        String label = repoDir.relativize(file).toString().replace('\\', '/');
        Map<String, List<RouteRule>> upstreams = new LinkedHashMap<>();
        Set<String> usedUpstreams = new LinkedHashSet<>();
        String location = null;
        boolean rewritten = false;
        String upstream = null;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.strip().startsWith("#") || line.strip().startsWith(";")) {
                continue;
            }
            Matcher upstreamStart = NGINX_UPSTREAM.matcher(line);
            Matcher locationStart = NGINX_LOCATION.matcher(line);
            if (upstreamStart.matches()) {
                upstream = upstreamStart.group(1);
                upstreams.put(upstream, new ArrayList<>());
            } else if (locationStart.matches()) {
                location = locationStart.group(2);
                String modifier = locationStart.group(1);
                rewritten = modifier != null && modifier.contains("~") || hasRewrite(lines, i);
            }
            Matcher proxy = PROXY_TARGET.matcher(line);
            if (proxy.find() && upstreams.containsKey(proxy.group(1))) {
                String path = location;
                String targetPrefix = nginxTarget(location, proxy.group(2), rewritten);
                usedUpstreams.add(proxy.group(1));
                upstreams.get(proxy.group(1)).forEach(r -> routes.add(
                    new RouteRule(new Route(r.route().from(), path, r.route().targetHost(), r.route().evidence()), targetPrefix)));
                continue;
            }
            Matcher apache = APACHE_ROUTE.matcher(line);
            String path = null;
            String targetPrefix = null;
            if (apache.matches()) {
                path = apache.group(2);
                targetPrefix = apache.group(1) == null ? apache.group(3) : null;
            } else if (proxy.reset().find()) {
                path = location;
                targetPrefix = nginxTarget(location, proxy.group(2), rewritten);
            }
            for (ComposeService target : compose.services()) {
                if (target != from && mentions(line, target)) {
                    (upstream != null ? upstreams.get(upstream) : routes)
                        .add(new RouteRule(new Route(from.name(), path, target.name(),
                            new Evidence(label, i + 1, line.strip())), targetPrefix));
                }
            }
            if (line.contains("}")) {
                upstream = null;
            }
        }
        upstreams.forEach((name, targets) -> {
            if (!usedUpstreams.contains(name)) {
                routes.addAll(targets);
            }
        });
    }

    private static String nginxTarget(String location, String uri, boolean rewritten) {
        return rewritten || uri != null && uri.contains("$") ? null : uri == null ? location : uri;
    }

    private static boolean hasRewrite(List<String> lines, int start) {
        for (int i = start; i < lines.size() && (i == start || !NGINX_LOCATION.matcher(lines.get(i)).matches()); i++) {
            if (lines.get(i).matches("(.*[{;])?\\s*rewrite\\s.*")) {
                return true;
            }
        }
        return false;
    }

    private static boolean mentions(String text, ComposeService target) {
        return Stream.concat(Stream.of(target.name()), target.aliases().stream()).anyMatch(name -> {
            String quoted = Pattern.quote(name);
            return Pattern.compile("(?<![\\w.-])" + quoted + ":\\d{2,5}(?![\\d:])|://(?:[^\\s/@]*@)?" + quoted + "(?![\\w.-])")
                .matcher(text).find();
        });
    }

    private boolean isTraefik(ComposeService service) {
        return service.image() != null && service.image().toLowerCase(Locale.ROOT).matches("(.*/)?traefik(:.*)?");
    }

    private void addTraefikRoute(String traefik, ComposeService target, List<RouteRule> routes) {
        for (EnvVar label : target.labels()) {
            boolean rule = label.key().startsWith("traefik.") && label.key().endsWith(".rule");
            if (rule) {
                Matcher path = TRAEFIK_PATH.matcher(label.value());
                String prefix = path.find() ? path.group(1).strip() : "/";
                boolean strip = label.value().contains("Strip") || target.labels().stream().anyMatch(l ->
                    l.key().toLowerCase(Locale.ROOT).endsWith("stripprefix.prefixes") && List.of(l.value().split("\\s*,\\s*")).contains(prefix));
                routes.add(new RouteRule(new Route(traefik, prefix, target.name(), label.evidence()), strip ? "" : prefix));
            }
        }
    }
}
