package com.archdiagram.diagram;

import com.archdiagram.flow.Certainty;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.flow.StartKind;
import com.archdiagram.flow.StepKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.InfraNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FlowDiagramGeneratorTest {

    private static final Evidence PLACE = new Evidence("A.java", 1, "x");
    private static final ArchitectureModel MODEL = new ArchitectureModel("test", List.of(),
        List.of(new InfraNode("uzytkownik", "actor", "", PLACE)), List.of(), List.of());

    private static TracedStep step(String from, String to, StepKind kind, String label, String condition, TracedStep... nested) {
        return new TracedStep("1", from, to, kind, label, condition, Certainty.CERTAIN, PLACE, null, List.of(nested));
    }

    private static NamedSequenceDiagram draw(List<TracedStep> steps, List<TracedStep> uncertain) {
        return draw(steps, uncertain, Map.of());
    }

    private static NamedSequenceDiagram draw(List<TracedStep> steps, List<TracedStep> uncertain, Map<String, String> descriptions) {
        FlowStart start = new FlowStart("order POST /", "order", StartKind.HTTP, "POST", "/", "/order", "C.add", PLACE);
        return new FlowDiagramGenerator(MODEL).generate("k", new TracedFlow(start, steps, uncertain, List.of()), descriptions);
    }

    @Test
    void severalConsumersAreParallel() {
        NamedSequenceDiagram diagram = draw(List.of(step("uzytkownik", "order", StepKind.HTTP, "POST /order", null,
            step("order", "kafka", StepKind.PUBLISH, "order", null,
                step("kafka", "shipping", StepKind.CONSUME, "order", null,
                    step("shipping", "shipping", StepKind.DATABASE, "Repo.save", "isNew")),
                step("kafka", "invoicing", StepKind.CONSUME, "order", null)))), List.of());

        assertEquals("""
            sequenceDiagram
              title POST /order
              actor uzytkownik
              participant order
              participant kafka
              participant shipping
              participant invoicing
              uzytkownik->>order: POST /order
              order-)kafka: order
              par shipping
                kafka-)shipping: order
                shipping->>shipping: operacja na bazie: Repo.save [isNew]
              and invoicing
                kafka-)invoicing: order
              end
            """, diagram.mermaidText());
        assertEquals(List.of("order", "kafka", "shipping", "shipping", "invoicing"),
            diagram.messages().stream().map(SequenceMessage::to).toList());
    }

    @Test
    void missingContinuationIsExplainedOnTheArrow() {
        TracedStep call = new TracedStep("1", "order", "a", StepKind.HTTP, "GET /x", null, Certainty.CERTAIN, PLACE, null,
            List.of(), "nie znaleziono endpointu");

        assertEquals("pobranie (GET /x) – nie znaleziono endpointu",
            draw(List.of(call), List.of(), Map.of("1", "pobranie")).messages().getFirst().label());
    }

    @Test
    void toolCallsAreOptionalAndOtherUncertainStepsAreNotDrawn() {
        String tool = FlowTracer.TOOL_CONDITION;
        NamedSequenceDiagram diagram = draw(
            List.of(step("order", "order", StepKind.INTERNAL, FlowTracer.MODEL_QUESTION, null),
                step("order", "a", StepKind.HTTP, "GET /after", null)),
            List.of(step("order", "a", StepKind.HTTP, "GET /a", tool + "find"),
                step("order", "b", StepKind.HTTP, "GET /b", null),
                step("order", "a", StepKind.HTTP, "GET /c", tool + "find && x > 1"),
                step("order", "a", StepKind.HTTP, "POST /a", tool + "add")));

        assertEquals("""
            sequenceDiagram
              title POST /order
              participant order
              participant a
              order->>order: pytanie do modelu językowego
              opt jeśli model wybierze narzędzie find
                order->>a: GET /a
                order->>a: GET /c [x #62; 1]
              end
              opt jeśli model wybierze narzędzie add
                order->>a: POST /a
              end
              order->>a: GET /after
            """, diagram.mermaidText());
    }

    @Test
    void namesAndConditionsCannotBreakTheSyntax() {
        NamedSequenceDiagram diagram = draw(List.of(
            step("order", "localhost:8080", StepKind.HTTP, "GET /a;b#c", "a <\n b"),
            step("order", "link-service", StepKind.HTTP, "GET /", "x".repeat(100)),
            step("order", "docs-xml", StepKind.HTTP, "GET /", null)), List.of());

        assertEquals("""
            sequenceDiagram
              title POST /order
              participant order
              participant element_2 as localhost:8080
              participant element_3 as link-service
              participant element_4 as docs-xml
              order->>element_2: GET /a#59;b#35;c [a #60; b]
              order->>element_3: GET / [%s…]
              order->>element_4: GET /
            """.formatted("x".repeat(79)), diagram.mermaidText());
    }

    @Test
    void descriptionKeepsTheAddressAndTheCondition() {
        List<TracedStep> steps = List.of(step("order", "a", StepKind.HTTP, "GET /a", "x"),
            step("order", "order", StepKind.DATABASE, "Repo.save", "y"));

        assertEquals("""
            sequenceDiagram
              title POST /order
              participant order
              participant a
              order->>a: pobranie listy (GET /a) [x]
              order->>order: pobranie listy [y]
            """, draw(steps, List.of(), Map.of("1", "pobranie listy")).mermaidText());
    }

    @Test
    void flowWithoutStepsStillShowsItsService() {
        assertEquals("sequenceDiagram\n  title POST /order\n  participant order\n", draw(List.of(), List.of()).mermaidText());
    }
}
