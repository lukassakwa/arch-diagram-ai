package com.archdiagram.parser.infra;

import com.archdiagram.model.Roles;
import com.archdiagram.model.RouteRule;
import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.DockerComposeParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class InfraFactsParserTest {

    @TempDir
    Path repo;

    private ComposeFile compose;

    private InfraFactsParser parser(String composeText, Set<String> services) throws IOException {
        Path file = repo.resolve("deploy/compose.yaml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, composeText);
        compose = new DockerComposeParser().parseInRepo(repo, file);
        return new InfraFactsParser(repo, file.getParent(), compose, services);
    }

    private static List<String> texts(List<RouteRule> routes) {
        return routes.stream().map(RouteRule::route).map(r -> r.from() + " " + r.pathPrefix() + " " + r.targetHost() + " "
            + r.evidence().file() + ":" + r.evidence().line()).toList();
    }

    @Test
    void nginxConfigurationMountedFromAnotherDirectory() throws IOException {
        Files.createDirectories(repo.resolve("config"));
        Files.writeString(repo.resolve("config/nginx.conf"), """
            upstream orders {
              server order-1:8080;
              server order-2:8080;
            }
            server {
              location /orders/ {
                proxy_pass http://orders;
              }
              # proxy_pass http://old:8080;
              location /stock { proxy_pass http://stock:8080/; }
            }
            """);
        InfraFactsParser parser = parser("""
            services:
              lb:
                image: nginx:1.27
                volumes: ["../config/nginx.conf:/etc/nginx/nginx.conf:ro"]
              order-1: {image: order}
              order-2: {image: order}
              stock: {image: stock}
              old: {image: old}
            """, Set.of("order-1", "order-2", "stock"));

        assertEquals(List.of("lb /orders/ order-1 config/nginx.conf:2", "lb /orders/ order-2 config/nginx.conf:3",
            "lb /stock stock config/nginx.conf:10"), texts(parser.routes()));
        assertEquals(Roles.REVERSE_PROXY, parser.role(compose.service("lb")));
    }

    @Test
    void traefikLabelsAndAddressesInVariables() throws IOException {
        InfraFactsParser parser = parser("""
            x-common: &common
              labels: ["traefik.http.routers.o.rule=PathPrefix(`/orders`)"]
            services:
              traefik: {image: "traefik:v3"}
              order:
                <<: *common
                image: order
              kafka:
                image: apache/kafka:3.9
                environment:
                  TOPICS: "order:5:1"
                  KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
              ui:
                image: provectuslabs/kafka-ui
                environment: ["KAFKA_CLUSTERS_0_BOOTSTRAPSERVERS=kafka:9092"]
            """, Set.of("order"));

        assertEquals(List.of("ui null kafka deploy/compose.yaml:15", "traefik /orders order deploy/compose.yaml:2"),
            texts(parser.routes()));
        assertEquals(Roles.BROKER, parser.role(compose.service("kafka")));
        assertEquals(Roles.MONITORING, parser.role(compose.service("ui")));
        assertNull(parser.role(compose.service("order")));
    }

    @Test
    void readsHowTheProxyChangesThePath() throws IOException {
        Files.createDirectories(repo.resolve("config"));
        Files.writeString(repo.resolve("config/nginx.conf"), """
            upstream shop { server order:8080; }
            location /same/ { proxy_pass http://order:8080; }
            location /cut/ { proxy_pass http://order:8080/; }
            location /changed { proxy_pass http://shop/api; }
            location ~ ^/regex/(.*)$ { proxy_pass http://order:8080/$1; }
            location /rewritten/ {
              rewrite ^/rewritten/(.*) /$1 break;
              proxy_pass http://order:8080;
            }
            """);
        Files.writeString(repo.resolve("config/apache.conf"), """
            ProxyPass /a http://order:8080/
            ProxyPass /b http://order:8080
            ProxyPassMatch ^/c/(.*)$ http://order:8080/$1
            """);
        InfraFactsParser parser = parser("""
            services:
              lb: {image: nginx, volumes: ["../config:/etc/nginx"]}
              traefik: {image: "traefik:v3"}
              order:
                image: order
                labels:
                  - "traefik.http.routers.o.rule=PathPrefix(`/orders`)"
                  - "traefik.http.middlewares.o.stripprefix.prefixes=/orders"
              stock: {image: stock, labels: ["traefik.http.routers.s.rule=PathPrefix(`/stock`)"]}
            """, Set.of("order", "stock"));

        assertEquals(List.of("/a -> /", "/b -> ", "^/c/(.*)$ -> null", "/same/ -> /same/", "/cut/ -> /", "/changed -> /api",
                "^/regex/(.*)$ -> null", "/rewritten/ -> null", "/orders -> ", "/stock -> /stock"),
            parser.routes().stream().map(r -> r.route().pathPrefix() + " -> " + r.targetPrefix()).toList());
    }

    @Test
    void unusualComposeEntriesDoNotStopTheAnalysis() throws IOException {
        parser("""
            services:
              web:
                build: {context: .., dockerfile: web/Dockerfile}
                container_name: frontend
                ports:
                  - "127.0.0.1:8080:80"
                  - "${WEB_PORT:-8443}:443"
                  - target: 90
                    published: 9090
                  - "3000"
                environment:
              networks:
                front: {driver: bridge}
            """, Set.of());

        assertEquals(List.of("web"), compose.services().stream().map(s -> s.name()).toList());
        assertEquals(List.of("127.0.0.1:8080>80", "${WEB_PORT:-8443}>443", "9090>90", "null>3000"),
            compose.service("web").ports().stream().map(p -> p.hostPort() + ">" + p.containerPort()).toList());
        assertEquals(List.of("frontend"), compose.service("web").aliases());
    }
}
