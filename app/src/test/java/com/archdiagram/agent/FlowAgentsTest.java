package com.archdiagram.agent;

import com.archdiagram.agent.FlowMatcher.Candidate;
import com.archdiagram.agent.FlowMatcher.FlowMatch;
import com.archdiagram.agent.StepDescriber.StepDescription;
import com.archdiagram.agent.StepDescriber.StepDescriptions;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Kod nie ufa odpowiedzi LLM: zostaje z niej tylko to, co dotyczy listy od parsera. */
class FlowAgentsTest {

    @TempDir
    Path dir;

    private FlowAgents agents(FlowMatcher matcher, StepDescriber describer, boolean useCache) {
        return new FlowAgents("m", matcher, describer, null, new AgentCache(dir), useCache, dir, Map.of());
    }

    private static FlowMatch answer(Integer... numbers) {
        return new FlowMatch("", Stream.of(numbers).map(n -> new Candidate(n, "", true, true, false)).toList());
    }

    @Test
    void numbersOutsideTheListAreRejected() {
        FlowAgents agents = agents((q, s) -> answer(0, 9, 2, 2, -1, 4, 1, 3), null, false);

        assertEquals(List.of(1, 3, 0, 2), agents.match("q", List.of("a", "b", "c", "d")));
        assertEquals(List.of(), agents((q, s) -> new FlowMatch(null, null), null, false).match("q", List.of("a")));
    }

    @Test
    void startFitsOnlyWhenActionThingAndPlaceDo() {
        FlowMatch answer = new FlowMatch("", Arrays.asList(null, new Candidate(1, "", false, true, false),
            new Candidate(2, "", true, false, false), new Candidate(3, "", true, true, true), new Candidate(4, "", true, true, false)));

        assertEquals(List.of(3), agents((q, s) -> answer, null, false).match("q", List.of("a", "b", "c", "d")));
    }

    @Test
    void onlyShortDescriptionsOfKnownStepsAreKept() {
        FlowAgents agents = agents(null, (start, steps) -> new StepDescriptions(Arrays.asList(
            new StepDescription("1", " zapis\n faktury "), new StepDescription("1", "drugi opis"), null,
            new StepDescription("7", "zmyslony krok"), new StepDescription("2", " "), new StepDescription(null, "x"),
            new StepDescription("3", "x".repeat(101)))), false);

        assertEquals(Map.of("1", "zapis faktury"), agents.describe("s", "[]", Set.of("1", "2", "3")));
    }

    @Test
    void sameQuestionIsAskedOnceUnlessTheCacheIsOff() {
        AtomicInteger calls = new AtomicInteger();
        FlowMatcher counting = (q, s) -> answer(calls.incrementAndGet());
        List<String> starts = List.of("a", "b", "c");

        assertEquals(List.of(0), agents(counting, null, true).match("q", starts));
        assertEquals(List.of(0), agents(counting, null, true).match("q", starts));
        assertEquals(List.of(1), agents(counting, null, true).match("inne", starts));
        assertEquals(List.of(2), agents(counting, null, false).match("q", starts));
    }

    @Test
    void emptyAnswerIsAnErrorAndNotNoMatch() {
        assertThrows(IllegalStateException.class, () -> agents((q, s) -> null, null, true).match("q", List.of("a")));
    }

    private static final Evidence CALL = new Evidence("svc/A.java", 2, "client.get(id);");

    private CheckAnswer check(Verdict verdict, Evidence... evidence) throws IOException {
        Files.createDirectories(dir.resolve("svc"));
        Files.writeString(dir.resolve("svc/A.java"), "class A {\nclient.get(id);\n}\n");
        Files.writeString(dir.resolve("svc/v.html"), "<p>\n${@client.get(1)}\n");
        Files.writeString(dir.resolve("other.html"), "\n${@client.get(1)}\n");
        UncertaintyChecker checker = (service, start, entry, call) -> {
            assertEquals("HTTP GET /x | A.java:2: client.get(id);", call);
            return new CheckAnswer("", List.of(), "", verdict, "bo tak", evidence == null ? null : Arrays.asList(evidence));
        };
        return new FlowAgents("m", null, null, root -> checker, new AgentCache(dir.resolve("cache")), false, dir,
            Map.of("svc", dir.resolve("svc").toAbsolutePath())).check("svc", "start", "entry", "HTTP GET /x", List.of(CALL));
    }

    @Test
    void verdictNeedsAProofOtherThanTheCallItself() throws IOException {
        Evidence proof = new Evidence("v.html", 2, "${@client.get(1)}");
        CheckAnswer confirmed = check(Verdict.BELONGS, new Evidence("A.java", 2, "client.get(id);"), proof);

        assertEquals(Verdict.BELONGS, confirmed.verdict());
        assertEquals(List.of(new Evidence("svc/v.html", 2, "${@client.get(1)}")), confirmed.evidence());
        assertEquals(Verdict.NOT_IN_FLOW, check(Verdict.NOT_IN_FLOW, proof).verdict());

        assertUndecidable(new Evidence("A.java", 2, "client.get(id);"));
        assertUndecidable(new Evidence("v.html", 1, "${@client.get(1)}"));
        assertUndecidable(new Evidence("v.html", 2, ""));
        assertUndecidable(new Evidence("../other.html", 2, "${@client.get(1)}"));
        assertUndecidable(new Evidence(null, 2, "${@client.get(1)}"));
        assertUndecidable((Evidence) null);
        assertUndecidable((Evidence[]) null);
        assertUndecidable();
    }

    private void assertUndecidable(Evidence... evidence) throws IOException {
        CheckAnswer answer = check(Verdict.BELONGS, evidence);
        assertEquals(Verdict.UNDECIDABLE, answer.verdict());
        assertTrue(answer.reason().endsWith("napisał: bo tak"), answer.reason());
    }
}
