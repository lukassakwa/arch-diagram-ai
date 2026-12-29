package com.archdiagram.agent;

import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.llm.LlmConfig;
import com.archdiagram.model.Evidence;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Pytania do wlascicieli na prawdziwym modelu, uruchamiane tylko z {@code -Dllm.runs}. */
@EnabledIfSystemProperty(named = "llm.runs", matches = "\\d+")
class OwnerQuestionsLiveTest {

    private record Question(String id, String repository, String owner, String question, List<List<String>> evidence,
        boolean notInCode) {
    }

    @Test
    void answersPointToTheExpectedCode(@TempDir Path dir) throws Exception {
        Question[] questions = new ObjectMapper().readValue(Path.of("src/test/resources/owner-questions.json").toFile(), Question[].class);
        LlmConfig config = LlmConfig.fromEnvironment();
        Map<String, ServiceExperts> experts = new ConcurrentHashMap<>();
        for (Question q : questions) {
            experts.computeIfAbsent(q.repository(), r -> experts(r, config, dir.resolve(r)));
        }
        List<Future<String>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int run = 1; run <= Integer.getInteger("llm.runs"); run++) {
                for (Question q : questions) {
                    String name = q.id() + " #" + run;
                    answers.add(pool.submit(() -> describe(name, q, experts.get(q.repository()).ask(q.owner(), q.question()))));
                }
            }
        }
        StringBuilder report = new StringBuilder();
        long failed = 0;
        for (Future<String> answer : answers) {
            String text;
            try {
                text = answer.get();
            } catch (Exception e) {
                text = "ZLE wyjatek: " + e.getCause() + "\n";
            }
            failed += text.startsWith("ZLE") ? 1 : 0;
            report.append(text).append('\n');
        }
        Files.writeString(Path.of("target/owner-answers.txt"), report);
        assertEquals(0, failed, "z " + answers.size() + ", szczegoly w target/owner-answers.txt");
    }

    private static ServiceExperts experts(String repository, LlmConfig config, Path dir) {
        Path repo = Path.of("src/test/resources/fixtures", repository);
        AnalysisResult[] result = new AnalysisResult[1];
        boolean[] analyzed = new boolean[1];
        result[0] = new AnalysisService(() -> {
            if (!analyzed[0]) {
                throw new IllegalStateException("bez LLM");
            }
            return AnalysisService.Llm.of(config);
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(repo, repository, dir, false, (step, status, detail) -> { });
        analyzed[0] = true;
        return result[0].experts().get();
    }

    private static String describe(String name, Question q, OwnerAnswer answer) {
        List<Evidence> evidence = answer.facts().stream().flatMap(f -> f.evidence().stream()).toList();
        List<List<String>> missing = q.evidence().stream()
            .filter(group -> group.stream().noneMatch(range -> evidence.stream().anyMatch(e -> covers(range, e)))).toList();
        boolean ok = missing.isEmpty() && (!q.notInCode() || !answer.notInCode().isEmpty());
        StringBuilder text = new StringBuilder(ok ? "OK " : "ZLE ").append(name).append(" [").append(q.owner()).append("] ")
            .append(q.question()).append('\n');
        answer.facts().forEach(f -> {
            text.append("  - ").append(f.text());
            f.evidence().forEach(e -> text.append(" [").append(e.file().replaceFirst("^.*/", "")).append(':').append(e.line()).append(']'));
            text.append('\n');
        });
        answer.notInCode().forEach(t -> text.append("  ? ").append(t).append('\n'));
        answer.unproven().forEach(t -> text.append("  ! bez dowodu: ").append(t).append('\n'));
        if (!missing.isEmpty()) {
            text.append("  BRAK: ").append(missing).append('\n');
        }
        return text.toString();
    }

    private static boolean covers(String range, Evidence e) {
        String[] parts = range.split("[:-](?=\\d)");
        int from = Integer.parseInt(parts[1]);
        int to = parts.length > 2 ? Integer.parseInt(parts[2]) : from;
        return e.file().endsWith("/" + parts[0]) && e.line() >= from && e.line() <= to;
    }
}
