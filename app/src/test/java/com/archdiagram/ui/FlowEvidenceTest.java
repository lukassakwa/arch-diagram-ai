package com.archdiagram.ui;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.flow.OutsideCall;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FlowEvidenceTest {

    private static final Path REPO = Path.of("src/test/resources/fixtures/spring-petclinic-microservices");

    @TempDir
    Path dir;

    private FlowService flows;

    @BeforeEach
    void analyze() {
        AnalysisResult result = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(REPO, "test", dir, false, (step, status, detail) -> { });
        flows = result.flows();
    }

    private DrawnFlow draw(String name) {
        return flows.draw(flows.find(name).getFirst());
    }

    @Test
    void everyArrowLeadsToAnExistingLineOfCode() throws IOException {
        DrawnFlow drawn = draw("POST /api/genai/chatclient");
        for (int i = 0; i < drawn.diagram().messages().size(); i++) {
            List<EvidenceItem> items = FlowEvidence.forArrow(drawn, i);
            assertTrue(items.getFirst().title().endsWith(drawn.diagram().messages().get(i).label()));
            assertEquals(i, FlowEvidence.arrowOf(drawn, drawn.diagram().messages().get(i).stepId()));
            for (EvidenceItem item : items) {
                Evidence e = item.evidence();
                assertTrue(SourceFile.read(REPO, e.file()).get(e.line() - 1).contains(e.snippet().strip()), e.toString());
            }
        }
        assertEquals(-1, FlowEvidence.arrowOf(drawn, null));
    }

    @Test
    void checkedCallShowsTheProofsOfTheAgent() {
        DrawnFlow drawn = draw("POST /api/genai/chatclient");
        TracedStep step = drawn.flow().uncertain().getFirst();
        Evidence proof = new Evidence("a.html", 3, "  @client.get()");
        DrawnFlow checked = new DrawnFlow(drawn.flow(), Map.of(step.id(), "lista właścicieli"),
            Map.of(step.id(), new CheckAnswer("", List.of(), "", Verdict.BELONGS, "", List.of(proof))), Map.of(), null, drawn.diagram());
        List<EvidenceItem> items = FlowEvidence.forUncertain(checked, step);

        assertTrue(items.getFirst().title().startsWith("genai-service → customers-service: lista właścicieli (GET /owners), gdy: "));
        assertEquals(new EvidenceItem("Dowód agenta: @client.get()", proof), items.getLast());
    }

    @Test
    void outsideCallSaysWhereItBelongs() {
        Evidence e = new Evidence("A.java", 1, "x");
        assertEquals("a: GET /x – należy do: a POST /", FlowEvidence.title(new OutsideCall("a", "GET /x", "a POST /", e)));
        assertEquals("a: GET /x – nieużywana metoda klienta", FlowEvidence.title(new OutsideCall("a", "GET /x", null, e)));
        assertEquals("a: GET /x – odrzucone przez agenta: powód", FlowEvidence.title(new OutsideCall("a", "GET /x", null, e, "powód")));
        assertEquals("a: GET /x – podane przez architekta: nie należy do przepływu",
            FlowEvidence.title(new OutsideCall("a", "GET /x", null, e, OutsideCall.BY_ARCHITECT)));
    }

    @Test
    void missingLlmIsReportedBeforeAnyQuestion() {
        assertEquals("bez LLM", flows.llmProblem());
    }
}
