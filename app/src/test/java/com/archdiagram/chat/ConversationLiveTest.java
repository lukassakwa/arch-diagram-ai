package com.archdiagram.chat;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ElementChange;
import com.archdiagram.change.PlannedArchitecture;
import com.archdiagram.change.RelationChange;
import com.archdiagram.chat.ChangeConversation.Turn;
import com.archdiagram.chat.Finding.Kind;
import com.archdiagram.llm.LlmConfig;
import com.archdiagram.model.Evidence;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rozmowy ze scenariuszy na prawdziwym modelu, uruchamiane tylko z {@code -Dllm.runs}. */
@EnabledIfSystemProperty(named = "llm.runs", matches = "\\d+")
class ConversationLiveTest {

    private record Scenario(String id, String repository, List<String> messages, List<List<String>> evidence,
        List<String> owners, List<String> allowedOwners, List<Boolean> objections, boolean asksFirst, boolean riskyDecision,
        List<String> changes, List<String> allowedChanges) {
    }

    @Test
    void conversationsReachTheExpectedFindings(@TempDir Path dir) throws Exception {
        List<Scenario> scenarios = Stream.of(new ObjectMapper().readValue(
                Path.of("src/test/resources/conversation-scenarios.json").toFile(), Scenario[].class))
            .filter(s -> System.getProperty("scenario", s.id()).contains(s.id())).toList();
        LlmConfig config = LlmConfig.fromEnvironment();
        Map<String, AnalysisResult> analyzed = new ConcurrentHashMap<>();
        scenarios.stream().map(Scenario::repository).distinct().parallel()
            .forEach(r -> analyzed.put(r, analyze(r, config, dir.resolve(r))));
        for (Scenario s : scenarios) {
            Set<String> unknown = new LinkedHashSet<>(s.owners());
            unknown.addAll(s.allowedOwners());
            unknown.removeAll(analyzed.get(s.repository()).experts().get().owners());
            assertEquals(Set.of(), unknown, s.id() + ": nie ma takich wlascicieli");
        }
        List<Future<String>> conversations = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(24)) {
            for (Scenario s : scenarios) {
                AnalysisResult result = analyzed.get(s.repository());
                for (int run = 1; run <= Integer.getInteger("llm.runs." + s.id(), Integer.getInteger("llm.runs")); run++) {
                    String name = s.id() + " #" + run;
                    conversations.add(pool.submit(() -> {
                        String text = talk(name, s, result);
                        Files.writeString(Files.createDirectories(Path.of("target/conversations")).resolve(name.replace(" #", "-") + ".txt"), text);
                        return text;
                    }));
                }
            }
        }
        StringBuilder report = new StringBuilder();
        long failed = 0;
        for (Future<String> conversation : conversations) {
            String text;
            try {
                text = conversation.get();
            } catch (Exception e) {
                text = "ZLE wyjatek: " + e.getCause() + "\n";
            }
            failed += text.startsWith("ZLE") ? 1 : 0;
            report.append(text).append("\n==========\n\n");
        }
        Files.writeString(Path.of("target/conversations.txt"), report);
        assertEquals(0, failed, "z " + conversations.size() + ", szczegoly w target/conversations.txt");
    }

    private static AnalysisResult analyze(String repository, LlmConfig config, Path dir) {
        boolean[] analyzed = new boolean[1];
        AnalysisResult result = new AnalysisService(() -> {
            if (!analyzed[0]) {
                throw new IllegalStateException("bez LLM");
            }
            return AnalysisService.Llm.of(config);
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(directory(repository),
            repository, dir, false, (step, status, detail) -> { });
        analyzed[0] = true;
        return result;
    }

    private static Path directory(String repository) {
        Path fixture = Path.of("src/test/resources/fixtures", repository);
        Path directory = Files.isDirectory(fixture) ? fixture : Path.of("target/repos", repository);
        assertTrue(Files.isDirectory(directory), "brak repozytorium: " + directory);
        return directory;
    }

    private static String talk(String name, Scenario s, AnalysisResult result) {
        long started = System.nanoTime();
        List<String> traced = Collections.synchronizedList(new ArrayList<>());
        ChangeConversation conversation = result.conversations().apply((who, question) -> {
            if (!result.experts().get().owners().contains(who)) {
                traced.add(question);
            }
        });
        List<String> problems = new ArrayList<>();
        Set<String> asked = new LinkedHashSet<>();
        StringBuilder text = new StringBuilder();
        Turn turn = null;
        for (int i = 0; i < s.messages().size(); i++) {
            text.append("\nARCHITEKT: ").append(s.messages().get(i)).append('\n');
            try {
                turn = conversation.say(s.messages().get(i));
            } catch (RuntimeException e) {
                return "ZLE " + name + " wyjatek: " + AnalysisService.rootMessage(e) + "\n" + text;
            }
            for (OwnerAnswer a : turn.answers()) {
                asked.add(a.owner());
                text.append("  (pytanie do ").append(a.owner()).append(": ").append(a.question()).append(")\n");
            }
            text.append("SYSTEM: ").append(turn.message()).append('\n');
            conversation.claims().forEach(c -> text.append("  (zalozenie: ").append(c.claim()).append(" | cytat: ").append(c.quote())
                .append(" | inaczej, gdy: ").append(c.otherCase()).append(" | ").append(c.verdict()).append(")\n"));
            turn.objections().forEach(o -> text.append("  SPRZECIW: ").append(o.claim()).append(" => ").append(o.explanation())
                .append(" [").append(FactBook.places(o.evidence())).append("]\n"));
            if (!turn.recommendation().isEmpty()) {
                text.append("  REKOMENDACJA: ").append(turn.recommendation()).append('\n');
            }
            if (s.objections().get(i) && turn.objections().isEmpty()) {
                problems.add("brak sprzeciwu po wiadomosci " + (i + 1));
            }
            if (i == 0 && s.asksFirst() && of(turn, Kind.QUESTION).isEmpty()) {
                problems.add("brak pytania do architekta");
            }
        }
        text.append("USTALENIA:\n");
        turn.findings().forEach(f -> text.append("  ").append(f.kind()).append(' ').append(f.text())
            .append(f.evidence().isEmpty() ? "" : " [" + FactBook.places(f.evidence()) + "]")
            .append(f.risk().isEmpty() ? "" : " RYZYKO: " + f.risk()).append('\n'));

        List<Evidence> evidence = turn.findings().stream().flatMap(f -> f.evidence().stream()).toList();
        s.evidence().stream().filter(group -> group.stream().noneMatch(r -> evidence.stream().anyMatch(e -> covers(r, e))))
            .forEach(group -> problems.add("brak dowodu " + group));
        s.owners().stream().filter(o -> !asked.contains(o)).forEach(o -> problems.add("nie zapytano: " + o));
        asked.stream().filter(o -> !s.owners().contains(o) && !s.allowedOwners().contains(o))
            .forEach(o -> problems.add("zapytano niepotrzebnie: " + o));
        if (turn.recommendation().isEmpty()) {
            problems.add("brak rekomendacji");
        }
        if (!of(turn, Kind.QUESTION).isEmpty()) {
            problems.add("na koncu zostaly otwarte pytania");
        }
        if (s.riskyDecision() && of(turn, Kind.DECISION).stream().allMatch(f -> f.risk().isEmpty())) {
            problems.add("brak decyzji architekta z ryzykiem");
        }
        text.append(propose(conversation, s, problems));
        return (problems.isEmpty() ? "OK " : "ZLE ") + name + " " + problems + " " + (System.nanoTime() - started) / 1_000_000_000
            + " s, przeplywy: " + traced + "\n" + text;
    }

    private static String propose(ChangeConversation conversation, Scenario s, List<String> problems) {
        Proposal proposal;
        try {
            proposal = conversation.propose();
        } catch (RuntimeException e) {
            problems.add("brak propozycji: " + AnalysisService.rootMessage(e));
            return "";
        }
        if (!proposal.changesAnything()) {
            s.changes().forEach(c -> problems.add("brak zmiany: " + c));
            return "PROPOZYCJA: bez zmian. " + proposal.noChange() + "\n";
        }
        PlannedArchitecture planned = proposal.planned();
        StringBuilder text = new StringBuilder("PROPOZYCJA: " + planned.change().title() + "\n");
        List<String> found = new ArrayList<>();
        for (ElementChange e : planned.change().elements()) {
            found.add(e.kind() + " " + generic(e.id(), planned));
            text.append("  ").append(e.kind()).append(' ').append(e.id()).append(": ").append(e.description()).append(" | ")
                .append(e.reason()).append(" [").append(FactBook.places(e.basedOn())).append("]\n");
        }
        for (RelationChange r : planned.change().relations()) {
            found.add(r.kind() + " " + generic(r.from(), planned) + " -> " + generic(r.to(), planned));
            text.append("  ").append(r.kind()).append(' ').append(r.from()).append(" -> ").append(r.to()).append(" (")
                .append(r.protocol()).append(", ").append(r.label()).append(r.newLabel() == null ? "" : " => " + r.newLabel())
                .append(") | ").append(r.reason()).append(" [").append(FactBook.places(r.basedOn())).append("]\n");
        }
        planned.warnings().forEach(w -> text.append("  ! ").append(w).append('\n'));
        s.changes().stream().filter(c -> !found.contains(c)).forEach(c -> problems.add("brak zmiany: " + c));
        found.stream().filter(f -> !s.changes().contains(f) && s.allowedChanges().stream()
            .noneMatch(a -> f.matches(Pattern.quote(a).replace("*", "\\E.*\\Q")))).forEach(f -> problems.add("nieoczekiwana zmiana: " + f));
        planned.warnings().stream().filter(w -> w.contains("nadawc")).forEach(w -> problems.add("niezgodny topik: " + w));
        conversation.approve();
        return text.toString();
    }

    private static String generic(String id, PlannedArchitecture planned) {
        ElementChange e = planned.elements().get(id);
        return e == null || e.kind() != ChangeKind.ADDED ? id : "+" + (e.role() == null ? "service" : e.role());
    }

    private static List<Finding> of(Turn turn, Kind kind) {
        return turn.findings().stream().filter(f -> f.kind() == kind).toList();
    }

    private static boolean covers(String range, Evidence e) {
        String[] parts = range.split("[:-](?=\\d)");
        int from = Integer.parseInt(parts[1]);
        int to = parts.length > 2 ? Integer.parseInt(parts[2]) : from;
        return e.file().endsWith("/" + parts[0]) && e.line() >= from && e.line() <= to;
    }
}
