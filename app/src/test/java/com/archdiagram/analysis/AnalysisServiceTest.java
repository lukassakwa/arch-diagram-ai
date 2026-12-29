package com.archdiagram.analysis;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.ProgressListener.Status;
import com.archdiagram.linker.PublishedPort;
import com.archdiagram.model.Evidence;
import com.archdiagram.parser.compose.ComposeFile;
import com.archdiagram.parser.compose.DockerComposeParser;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisServiceTest {

    @Test
    void publishedPortsHaveEvidenceRelativeToTheRepository() {
        Path repo = Path.of("src/test/resources/fixtures/microservice-kafka");
        ComposeFile compose = new DockerComposeParser().parseInRepo(repo, repo.resolve("docker/docker-compose.yml"));

        assertEquals(List.of(new PublishedPort("apache", "8080:80",
            new Evidence("docker/docker-compose.yml", 21, "8080:80"))), AnalysisService.publishedPorts(compose));
    }

    @Test
    void systemNameIsTheReadableRepositoryNameNotAFilePath() {
        String expected = "ewolff/microservice-kafka @ abc";
        assertEquals(expected, AnalysisService.systemName("https://github.com/ewolff/microservice-kafka", "abc"));
        assertEquals(expected, AnalysisService.systemName("https://github.com/ewolff/microservice-kafka.git", "abc"));
        assertEquals(expected, AnalysisService.systemName("git@github.com:ewolff/microservice-kafka.git", "abc"));
    }

    @Test
    void withoutLlmTheModelComesFromParserFactsAndSaysWhy(@TempDir Path tempDir) {
        AnalysisResult result = analyze(tempDir, () -> {
            throw new IllegalStateException("Brak klucza API");
        });

        assertEquals(Set.of("uzytkownik->apache", "apache->order", "apache->shipping", "apache->invoicing",
            "kafka->zookeeper", "order->kafka", "kafka->shipping", "kafka->invoicing",
            "order->postgres", "shipping->postgres", "invoicing->postgres"), relationsOf(result));
        assertTrue(result.model().warnings().get(0).contains("Brak klucza API"), result.model().warnings().toString());
        assertTrue(result.files().stream().allMatch(Files::isRegularFile));
        assertEquals(Set.of("architecture-model.json", "context.puml", "containers.puml", "deployment.puml"),
            result.files().stream().map(f -> f.getFileName().toString()).collect(Collectors.toSet()));
        assertEquals(Status.SKIPPED, statuses.get("Agent order"));
        assertEquals(Status.DONE, statuses.get("Diagramy"));
    }

    @Test
    void failingAgentsDoNotStopTheAnalysisAndSecretsNeverReachTheModel(@TempDir Path tempDir) {
        List<String> sent = Collections.synchronizedList(new ArrayList<>());
        ChatModel failing = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                sent.add(request.messages().toString());
                throw new IllegalStateException("limit zapytan");
            }
        };

        AnalysisResult result = analyze(tempDir, () -> new AnalysisService.Llm("test", failing));

        assertEquals(11, result.model().relations().size());
        assertEquals(Status.FAILED, statuses.get("Agent infra"));
        assertEquals(8, sent.size(), "4 agentow po 2 proby");
        assertTrue(sent.stream().anyMatch(m -> m.contains("POSTGRES_PASSWORD")));
        assertTrue(sent.stream().noneMatch(m -> m.contains("dbpass")), "haslo wyslane do LLM");
    }

    private final Map<String, Status> statuses = new ConcurrentHashMap<>();

    private AnalysisResult analyze(Path tempDir, Supplier<AnalysisService.Llm> llm) {
        return new AnalysisService(llm, new AgentCache(tempDir.resolve("cache"))).analyzeRepository(
            Path.of("src/test/resources/fixtures/microservice-kafka"), "test", tempDir, true,
            (step, status, detail) -> statuses.put(step, status));
    }

    private static Set<String> relationsOf(AnalysisResult result) {
        return result.model().relations().stream().map(r -> r.from() + "->" + r.to()).collect(Collectors.toSet());
    }
}
