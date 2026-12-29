package com.archdiagram.parser.spring;

import com.archdiagram.model.Route;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.compose.EnvVar;
import com.archdiagram.parser.java.JavaFacts;
import com.archdiagram.parser.java.JavaFactsParser;
import com.archdiagram.parser.properties.SpringConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Sciezka w serwisie zamieniona na te, ktora widzi uzytkownik przed brama. */
class GatewayFiltersTest {

    @TempDir
    Path repo;

    private static String external(String prefix, String servicePath, String... filters) {
        GatewayFilters.Rewrite rewrite = GatewayFilters.apply(prefix, List.of(filters));
        return new RouteRule(new Route("gateway", rewrite.prefix(), "a", null), rewrite.targetPrefix())
            .externalPath(servicePath).orElse(null);
    }

    @Test
    void filtersThatChangeThePath() {
        assertEquals("/api/a/x", external("/api/a", "/x", "Retry=1", "StripPrefix=2"));
        assertEquals("/api/a/x", external("/api/a", "/a/x", "StripPrefix=1"));
        assertEquals("/api/*/x", external("/api", "/x", "StripPrefix=2"));
        assertEquals("/a/x", external("/a", "/v1/a/x", "PrefixPath=/v1"));
        assertEquals("/api/x", external("/api", "/x", "RewritePath=/api/(?<segment>.*), /$\\{segment}"));
        assertEquals("/api/x", external("/api", "/v1/x", "RewritePath=/api/?(?<rest>.*), /v1/${rest}"));
        assertEquals("/x", external("/", "/x"));
        assertEquals("/", external("/", "/"));
    }

    @Test
    void unknownRuleOrUnreachablePathGivesNoAddress() {
        assertEquals(null, external("/a", "/x", "RewritePath=/a/(\\d+), /x/$1"));
        assertEquals(null, external("/a", "/x", "SetPath=/x"));
        assertEquals(null, external("/a", "/x"));
        assertEquals(null, external("/a", "/abc"));
    }

    @Test
    void readsBothWaysOfWritingAFilter() throws IOException {
        assertEquals(List.of("/api/a -> ", "/b -> "), rules("""
            spring.cloud.gateway.routes[0].uri=lb://a
            spring.cloud.gateway.routes[0].predicates[0]=Path=/api/a/**
            spring.cloud.gateway.routes[0].filters[0]=StripPrefix=2
            spring.cloud.gateway.routes[1].uri=lb://b
            spring.cloud.gateway.routes[1].predicates[0]=Path=/b/**
            spring.cloud.gateway.routes[1].filters[0].name=StripPrefix
            spring.cloud.gateway.routes[1].filters[0].args.parts=1
            """, "@org.springframework.stereotype.Component class A {}"));
    }

    @Test
    void zuulStripsThePrefixUnlessToldOtherwise() throws IOException {
        assertEquals(List.of("/api/a -> ", "/api/b -> /b"), rules("""
            zuul.prefix=/api
            zuul.routes.a.path=/a/**
            zuul.routes.b.path=/b/**
            zuul.routes.b.stripPrefix=false
            """, "@EnableZuulProxy class A {}"));
    }

    private List<String> rules(String properties, String code) throws IOException {
        Path module = repo.resolve("gateway");
        Files.createDirectories(module.resolve("src/main/java"));
        Files.createDirectories(module.resolve("src/main/resources"));
        Files.writeString(module.resolve("src/main/java/A.java"), code);
        Files.writeString(module.resolve("src/main/resources/application.properties"), properties);
        Files.writeString(module.resolve("pom.xml"), """
            <project><dependencies><dependency><groupId>org.springframework.cloud</groupId>
            <artifactId>spring-cloud-starter-gateway</artifactId></dependency></dependencies></project>
            """);
        SpringConfig config = SpringConfig.load(repo, module, List.<EnvVar>of());
        JavaFacts java = new JavaFactsParser().parse(repo, module, config);
        return new SpringCloudParser().parse("gateway", repo, module, config, java).routes().stream()
            .map(r -> r.route().pathPrefix() + " -> " + r.targetPrefix()).toList();
    }
}
