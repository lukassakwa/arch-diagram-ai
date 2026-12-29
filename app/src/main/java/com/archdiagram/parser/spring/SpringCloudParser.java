package com.archdiagram.parser.spring;

import com.archdiagram.model.DeclaredLink;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Roles;
import com.archdiagram.model.Route;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.java.GatewayRoute;
import com.archdiagram.parser.java.JavaFacts;
import com.archdiagram.parser.properties.ConfigProperty;
import com.archdiagram.parser.properties.SpringConfig;
import com.archdiagram.scanner.SpringBootPomDetector;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Rozpoznaje bez LLM elementy Spring Cloud: brame (Spring Cloud Gateway, Zuul) i jej trasy, service discovery, serwer
 * konfiguracji i monitoring oraz to, ktore serwisy z nich korzystaja.
 */
public final class SpringCloudParser {

    private static final Pattern HTTP_HOST = Pattern.compile("(?:https?|lb)://([\\w.-]+)");
    private static final Pattern LOCAL_HOST = Pattern.compile("localhost|127\\..*|0\\.0\\.0\\.0");
    private static final Pattern GATEWAY_ROUTE = Pattern.compile(
        "spring\\.cloud\\.gateway(?:\\.server\\.web(?:flux|mvc)|\\.mvc)?\\.routes\\[(\\d+)]\\.(.+)");
    private static final Pattern ZUUL_ROUTE = Pattern.compile(
        "zuul\\.routes\\.([^.]+)(?:\\.(path|service-?id|url|strip-?prefix))?", Pattern.CASE_INSENSITIVE);

    private static final Pattern GATEWAY_FILTER = Pattern.compile("filters\\[(\\d+)](\\.name|\\.args\\..+)?");

    private static final String DISCOVERY_LABEL = "rejestracja i wyszukiwanie serwisów";
    private static final String CONFIG_LABEL = "pobieranie konfiguracji";
    private static final String TRACING_LABEL = "ślady żądań";

    public SpringCloudFacts parse(String serviceId, Path repoRoot, Path moduleDir, SpringConfig config, JavaFacts java) {
        Path pom = moduleDir.resolve("pom.xml");
        String role = role(repoRoot, pom, java);
        List<DeclaredLink> links = links(serviceId, role, repoRoot, pom, config, java);
        List<RouteRule> routes = Roles.GATEWAY.equals(role) ? routes(serviceId, config, java) : List.of();
        return new SpringCloudFacts(role, config.value("spring.application.name").orElse(null), links, routes,
            Roles.GATEWAY.equals(role) ? defaultRoutes(config, java) : null,
            links.stream().anyMatch(l -> l.label().equals(DISCOVERY_LABEL)));
    }

    private static String role(Path repoRoot, Path pom, JavaFacts java) {
        if (has(java, "EnableEurekaServer")) {
            return Roles.SERVICE_DISCOVERY;
        }
        if (has(java, "EnableConfigServer")) {
            return Roles.CONFIG_SERVER;
        }
        if (has(java, "EnableZuulProxy", "EnableZuulServer")
            || dependency(repoRoot, pom, "spring-cloud-starter-gateway", "spring-cloud-gateway").isPresent()) {
            return Roles.GATEWAY;
        }
        if (has(java, "EnableZipkinServer", "EnableZipkinStreamServer")) {
            return Roles.TRACING;
        }
        boolean dashboardOnly = has(java, "EnableHystrixDashboard") && java.exposes().size() <= 1;
        return has(java, "EnableAdminServer", "EnableTurbine", "EnableTurbineStream", "EnableTurbineAmqp") || dashboardOnly
            ? Roles.MONITORING : null;
    }

    private static boolean has(JavaFacts java, String... annotations) {
        return Stream.of(annotations).anyMatch(java.annotations()::containsKey);
    }

    private static Optional<Evidence> dependency(Path repoRoot, Path pom, String... fragments) {
        return Stream.of(fragments).flatMap(f -> SpringBootPomDetector.dependencyEvidence(repoRoot, pom, f).stream()).findFirst();
    }

    private static List<DeclaredLink> links(String serviceId, String role, Path repoRoot, Path pom, SpringConfig config,
                                            JavaFacts java) {
        boolean discoveryDisabled = Stream.of("eureka.client.enabled", "spring.cloud.discovery.enabled")
            .anyMatch(k -> config.value(k).filter("false"::equalsIgnoreCase).isPresent());
        List<DeclaredLink> links = new ArrayList<>();
        for (ConfigProperty property : config.all()) {
            String key = property.key().toLowerCase(Locale.ROOT).replace('_', '.');
            if (key.contains(".routes") || key.contains("datasource")) {
                continue;
            }
            Matcher host = HTTP_HOST.matcher(property.value());
            while (host.find()) {
                if (!LOCAL_HOST.matcher(host.group(1)).matches()) {
                    links.add(new DeclaredLink(serviceId, host.group(1), null, label(key, property.key()), property.evidence()));
                }
            }
            if (key.replace("-", "").equals("turbine.appconfig")) {
                for (String name : property.value().split("\\s*,\\s*")) {
                    links.add(new DeclaredLink(serviceId, name, null, "metryki Hystrix", property.evidence()));
                }
            }
        }
        if (discoveryDisabled) {
            links.removeIf(l -> l.label().equals(DISCOVERY_LABEL));
        } else {
            addByRole(links, serviceId, role, Roles.SERVICE_DISCOVERY, DISCOVERY_LABEL,
                Stream.of("EnableDiscoveryClient", "EnableEurekaClient").map(java.annotations()::get)
                    .filter(e -> e != null).findFirst()
                    .or(() -> dependency(repoRoot, pom, "eureka-client", "spring-cloud-starter-eureka", "consul-discovery")));
        }
        addByRole(links, serviceId, role, Roles.CONFIG_SERVER, CONFIG_LABEL,
            dependency(repoRoot, pom, "spring-cloud-starter-config", "spring-cloud-config-client"));
        addByRole(links, serviceId, role, Roles.TRACING, TRACING_LABEL, dependency(repoRoot, pom, "zipkin"));
        return links;
    }

    private static void addByRole(List<DeclaredLink> links, String serviceId, String ownRole, String targetRole,
                                  String label, Optional<Evidence> evidence) {
        if (!targetRole.equals(ownRole) && links.stream().noneMatch(l -> l.label().equals(label))) {
            evidence.ifPresent(e -> links.add(new DeclaredLink(serviceId, null, targetRole, label, e)));
        }
    }

    private static String label(String key, String originalKey) {
        if (key.startsWith("eureka")) {
            return DISCOVERY_LABEL;
        }
        if (key.startsWith("spring.cloud.config") || key.startsWith("spring.config.import")) {
            return CONFIG_LABEL;
        }
        if (key.contains("zipkin") || key.contains("tracing") || key.contains("otlp")) {
            return TRACING_LABEL;
        }
        return key.startsWith("spring.boot.admin") ? "monitoring" : "adres w konfiguracji: " + originalKey;
    }

    private static List<RouteRule> routes(String serviceId, SpringConfig config, JavaFacts java) {
        List<RouteRule> routes = new ArrayList<>();
        Map<String, ConfigProperty> uris = new LinkedHashMap<>();
        Map<String, String> paths = new LinkedHashMap<>();
        Map<String, Map<Integer, FilterText>> filters = new LinkedHashMap<>();
        Map<String, Map<String, ConfigProperty>> zuul = new LinkedHashMap<>();
        for (ConfigProperty property : config.all()) {
            Matcher gateway = GATEWAY_ROUTE.matcher(property.key());
            if (gateway.matches()) {
                if (gateway.group(2).equals("uri")) {
                    uris.put(gateway.group(1), property);
                } else if (gateway.group(2).startsWith("predicates") && property.value().startsWith("Path=")) {
                    paths.put(gateway.group(1), property.value().substring("Path=".length()).split(",")[0]);
                } else if (gateway.group(2).matches("predicates\\[\\d+]\\.args\\.(pattern|patterns|_genkey_0).*")) {
                    paths.putIfAbsent(gateway.group(1), property.value());
                }
                Matcher filter = GATEWAY_FILTER.matcher(gateway.group(2));
                if (filter.matches()) {
                    filters.computeIfAbsent(gateway.group(1), k -> new TreeMap<>())
                        .computeIfAbsent(Integer.valueOf(filter.group(1)), k -> new FilterText()).add(filter.group(2), property.value());
                }
            }
            Matcher zuulRoute = ZUUL_ROUTE.matcher(property.key());
            if (zuulRoute.matches()) {
                String field = zuulRoute.group(2) == null ? "path" : zuulRoute.group(2).toLowerCase(Locale.ROOT).replace("-", "");
                zuul.computeIfAbsent(zuulRoute.group(1), k -> new LinkedHashMap<>()).put(field, property);
            }
        }
        uris.forEach((index, uri) -> {
            Matcher host = HTTP_HOST.matcher(uri.value());
            if (host.find()) {
                routes.add(gatewayRule(serviceId, paths.get(index), host.group(1), uri.evidence(),
                    filters.getOrDefault(index, Map.of()).values().stream().map(FilterText::text).toList()));
            }
        });
        zuul.forEach((name, fields) -> {
            ConfigProperty target = fields.getOrDefault("url", fields.get("serviceid"));
            String host = target == null ? name : target.value();
            Matcher url = HTTP_HOST.matcher(host);
            Evidence evidence = (target == null ? fields.values().iterator().next() : target).evidence();
            boolean strip = !Optional.ofNullable(fields.get("stripprefix")).map(ConfigProperty::value).orElse("true")
                .equalsIgnoreCase("false");
            routes.add(zuulRule(serviceId, prefix(Optional.ofNullable(fields.get("path")).map(ConfigProperty::value)
                .orElse("/" + name)), url.find() ? url.group(1) : host, evidence, strip, config));
        });
        for (GatewayRoute route : java.gatewayRoutes()) {
            routes.add(gatewayRule(serviceId, route.path(), route.targetHost(), route.evidence(), route.filters()));
        }
        return routes;
    }

    private static final class FilterText {
        private String name = "";
        private final List<String> args = new ArrayList<>();

        void add(String field, String value) {
            if (field == null || field.equals(".name")) {
                name = value;
            } else {
                args.add(value);
            }
        }

        String text() {
            return args.isEmpty() ? name : name + "=" + String.join(",", args);
        }
    }

    private static RouteRule gatewayRule(String gateway, String pattern, String target, Evidence evidence, List<String> filters) {
        GatewayFilters.Rewrite rewrite = GatewayFilters.apply(prefix(pattern), filters);
        return new RouteRule(new Route(gateway, rewrite.prefix(), target, evidence), rewrite.targetPrefix());
    }

    private static RouteRule zuulRule(String gateway, String path, String target, Evidence evidence, boolean strip,
                                      SpringConfig config) {
        String common = config.value("zuul.prefix").map(SpringCloudParser::prefix).filter(p -> !p.equals("/")).orElse("");
        boolean stripCommon = !config.value("zuul.strip-prefix").or(() -> config.value("zuul.stripPrefix")).orElse("true")
            .equalsIgnoreCase("false");
        return new RouteRule(new Route(gateway, common + path, target, evidence),
            (stripCommon ? "" : common) + (strip ? "" : path));
    }

    public static RouteRule defaultRule(String gateway, SpringConfig config, String name, String target, Evidence evidence) {
        return zuulRule(gateway, "/" + name, target, evidence, true, config);
    }

    private static String prefix(String pattern) {
        String prefix = pattern == null ? "" : pattern.strip().replaceFirst("/?\\*+$", "");
        return prefix.isEmpty() ? "/" : prefix;
    }

    private static Evidence defaultRoutes(SpringConfig config, JavaFacts java) {
        Evidence zuul = java.annotations().get("EnableZuulProxy");
        if (zuul != null) {
            boolean ignored = Stream.of("zuul.ignored-services", "zuul.ignored-services[0]")
                .anyMatch(k -> config.value(k).filter(v -> v.replaceAll("['\"]", "").equals("*")).isPresent());
            return ignored ? null : zuul;
        }
        return Stream.of("spring.cloud.gateway.discovery.locator.enabled",
                "spring.cloud.gateway.server.webflux.discovery.locator.enabled")
            .flatMap(k -> config.find(k).stream()).filter(p -> p.value().equalsIgnoreCase("true"))
            .map(ConfigProperty::evidence).findFirst().orElse(null);
    }
}
