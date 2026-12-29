package com.archdiagram.agent;

import com.archdiagram.agent.ServiceExpert.ExpertAnswer;
import com.archdiagram.agent.ServiceExpert.Fact;
import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Kazda odpowiedz wlasciciela ma sprawdzony dowod albo mowi, ze czegos nie widac w kodzie. */
class ServiceExpertsTest {

    @TempDir
    Path dir;

    @BeforeEach
    void files() throws IOException {
        Files.createDirectories(dir.resolve("svc"));
        Files.createDirectories(dir.resolve("docker"));
        Files.writeString(dir.resolve("svc/A.java"), "class A {\nString email;\n}\n");
        Files.writeString(dir.resolve("docker/docker-compose.yml"), "kafka:\n  image: kafka:2\n");
    }

    private ServiceExperts experts(ServiceExpert expert, boolean useCache) {
        return new ServiceExperts("m", scope -> expert, new AgentCache(dir.resolve("cache")), useCache, dir,
            Map.of("svc", dir.resolve("svc")), new ReadScope(dir, List.of(dir.resolve("docker")), List.of()));
    }

    private OwnerAnswer ask(String owner, ExpertAnswer answer) {
        return experts((o, q) -> answer, false).ask(owner, " pytanie ");
    }

    private static Fact fact(String text, Evidence... evidence) {
        return new Fact(text, Arrays.asList(evidence));
    }

    @Test
    void onlyFactsWithACheckedProofAreFacts() {
        Evidence good = new Evidence("A.java", 2, "String email;");
        OwnerAnswer answer = ask("svc", new ExpertAnswer(Arrays.asList(
            fact("Jest\n e-mail.", new Evidence("A.java", 1, "String email;"), good, null), null, fact(" ", good),
            fact("zla linia", new Evidence("A.java", 3, "String email;")), fact("bez dowodu"), new Fact("null", null),
            fact("sam nawias", new Evidence("A.java", 3, "}")),
            fact("cudzy plik", new Evidence("../docker/docker-compose.yml", 2, "image: kafka:2"))), List.of(" ruch ", "")));

        assertEquals(List.of(new Fact("Jest e-mail.", List.of(new Evidence("svc/A.java", 2, "String email;")))), answer.facts());
        assertEquals(List.of("zla linia", "bez dowodu", "null", "sam nawias", "cudzy plik"), answer.unproven());
        assertEquals(List.of("ruch"), answer.notInCode());
        assertEquals("pytanie", answer.question());
    }

    @Test
    void answerWithoutAnythingCheckedSaysThatTheCodeDoesNotShowIt() {
        assertEquals(1, ask("svc", new ExpertAnswer(null, null)).notInCode().size());
        assertEquals(1, ask("svc", new ExpertAnswer(List.of(fact("zmyslone")), List.of())).notInCode().size());
    }

    @Test
    void infrastructureSeesOnlyItsOwnFiles() {
        Fact image = fact("Wersja 2.", new Evidence("docker/docker-compose.yml", 2, "image: kafka:2"));
        Fact code = fact("Kod.", new Evidence("svc/A.java", 2, "String email;"));
        OwnerAnswer answer = ask(ServiceExperts.INFRASTRUCTURE, new ExpertAnswer(List.of(image, code), List.of()));

        assertEquals(List.of(image), answer.facts());
        assertEquals(List.of("Kod."), answer.unproven());
    }

    @Test
    void unknownOwnerIsRejectedAndSameQuestionIsAskedOnce() {
        AtomicInteger calls = new AtomicInteger();
        ServiceExpert counting = (o, q) -> new ExpertAnswer(List.of(), List.of("nr " + calls.incrementAndGet()));

        assertThrows(IllegalArgumentException.class, () -> experts(counting, true).ask("nikt", "q"));
        experts(counting, true).ask("svc", "q");
        assertEquals(List.of("nr 1"), experts(counting, true).ask("svc", "q ").notInCode());
        assertEquals(List.of("nr 2"), experts(counting, false).ask("svc", "q").notInCode());
    }
}
