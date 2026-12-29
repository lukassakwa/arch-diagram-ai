package com.archdiagram.parser.properties;

import com.archdiagram.model.DataStore;
import com.archdiagram.model.Evidence;
import com.archdiagram.parser.compose.EnvVar;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SpringConfigTest {

    @TempDir
    Path repo;

    private SpringConfig load(String name, String text, EnvVar... environment) throws IOException {
        Path resources = Files.createDirectories(repo.resolve("src/main/resources"));
        Files.writeString(resources.resolve(name), text);
        return SpringConfig.load(repo, repo, List.of(environment));
    }

    @Test
    void yamlDocumentsAreChosenByProfile() throws IOException {
        SpringConfig config = load("application.yml", """
            app: {name: "@project.name@", list: [a, b, c]}
            url: http://localhost
            ---
            spring.config.activate.on-profile: docker
            app.list: [d]
            url: http://${DB_HOST:db}:1
            ---
            spring.config.activate.on-profile: kubernetes
            url: http://k8s
            ---
            spring: {profiles: "!docker"}
            url: http://dev
            """);

        assertEquals("http://db:1", config.value("url").orElseThrow());
        assertEquals("d", config.value("app.list[0]").orElseThrow());
        assertEquals(java.util.Optional.empty(), config.value("app.list[1]"));
        assertEquals(6, config.find("url").orElseThrow().evidence().line());
    }

    @Test
    void databasesFromYamlAndComposeVariables() throws IOException {
        Evidence compose = new Evidence("docker-compose.yml", 7, "SPRING_DATASOURCE_URL");
        String yaml = """
            spring:
              datasource.url: jdbc:h2:mem:test
              data:
                mongodb.uri: mongodb://user:pw@mongo:27017/orders?x=1
                redis.host: cache
            """;
        assertEquals(List.of("mongodb mongo orders", "redis cache "), stores(load("application.yml", yaml)));

        SpringConfig overridden = load("application.yml", yaml,
            new EnvVar("SPRING_DATASOURCE_URL", "jdbc:mysql://mysql:3306/shop?useSSL=false", compose));
        assertEquals("mysql mysql shop", stores(overridden).get(0));
        assertEquals(compose, new ApplicationPropertiesParser().parse(overridden).get(0).evidence());
    }

    @Test
    void brokenFileIsReported() throws IOException {
        assertEquals(1, load("application.yml", "a: [1, 2").problems().size());
    }

    private static List<String> stores(SpringConfig config) {
        return new ApplicationPropertiesParser().parse(config).stream()
            .map((DataStore s) -> s.type() + " " + s.host() + " " + s.database()).toList();
    }
}
