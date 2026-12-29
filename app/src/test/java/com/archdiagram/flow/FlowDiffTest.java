package com.archdiagram.flow;

import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.archdiagram.flow.ExpectedFlows.Start;
import com.archdiagram.flow.ExpectedFlows.Step;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Porownanie musi przepuszczac tylko te roznice, na ktore pozwala plan. */
class FlowDiffTest {

    private final ExpectedFlow order = ExpectedFlows.read("microservice-kafka").flow("K1");
    private final ExpectedFlow chat = ExpectedFlows.read("spring-petclinic-microservices").flow("P1");

    @Test
    void everyFlowIsEqualToItself() {
        for (String repository : ExpectedFlows.REPOSITORIES) {
            for (ExpectedFlow flow : ExpectedFlows.read(repository).flows()) {
                assertEquals(List.of(), FlowDiff.compare(traced(flow), flow), flow.id());
            }
        }
    }

    @Test
    void parameterNameDoesNotMatterButTheRestOfThePathDoes() {
        ExpectedFlow visit = ExpectedFlows.read("spring-petclinic-microservices").flow("P3");
        String external = visit.steps().getFirst().label();

        assertEquals(List.of(), FlowDiff.compare(
            relabel(visit, external, "POST /api/visit/owners/*/pets/{id}/visits"), visit));
        assertDifference(relabel(visit, external, "POST /api/visit/owners/{ownerId}/pets/{petId}"), visit, "brak");
        assertDifference(relabel(visit, external, "GET /api/visit/owners/{ownerId}/pets/{petId}/visits"), visit, "brak");
    }

    @Test
    void modelAttributesAndTopicConsumersMayComeInAnyOrder() {
        TracedFlow swapped = inOrderService(traced(order), steps -> {
            Collections.swap(steps, 0, 1);
            TracedStep publish = steps.removeLast();
            steps.add(withNested(publish, publish.nested().reversed()));
            return steps;
        });

        assertEquals(List.of(), FlowDiff.compare(swapped, order));
    }

    @Test
    void otherStepsMustKeepTheirOrder() {
        assertDifference(inOrderService(traced(order), steps -> {
            Collections.swap(steps, 3, 4);
            return steps;
        }), order, "zla kolejnosc");
        assertDifference(inOrderService(traced(order), steps -> {
            Collections.swap(steps, 1, 2);
            return steps;
        }), order, "zla kolejnosc");
    }

    @Test
    void reportsMissingAndExtraSteps() {
        assertDifference(inOrderService(traced(order), steps -> {
            steps.remove(2);
            return steps;
        }), order, "brak order -> order INTERNAL (sprawdzenie");
        assertDifference(inOrderService(traced(order), steps -> {
            steps.add(steps.getFirst());
            return steps;
        }), order, "nadmiarowe order -> postgres DATABASE");
    }

    @Test
    void onlyADescriptiveInternalStepMayBeAdded() {
        TracedStep note = new TracedStep("x", "order", "order", StepKind.INTERNAL, "ustawienie daty", null,
            Certainty.CERTAIN, null, null, List.of());

        assertEquals(List.of(), FlowDiff.compare(inOrderService(traced(order), steps -> {
            steps.add(note);
            return steps;
        }), order));
        assertDifference(inOrderService(traced(order), steps -> {
            steps.add(withNested(note, List.of(steps.getFirst())));
            return steps;
        }), order, "nadmiarowe order -> order INTERNAL");
    }

    @Test
    void conditionEvidenceAndCallSiteAreChecked() {
        ExpectedFlow line = ExpectedFlows.read("ewolff-microservice").flow("E3");
        assertDifference(mapSteps(traced(line), s -> new TracedStep(s.id(), s.from(), s.to(), s.kind(), s.label(),
            s.condition(), s.certainty(), s.evidence(), null, s.nested())), line, "brak");
        assertDifference(mapSteps(traced(order), s -> new TracedStep(s.id(), s.from(), s.to(), s.kind(), s.label(),
            null, s.certainty(), s.evidence(), s.callSite(), s.nested())), order, "[warunkowo]");
        assertDifference(mapSteps(traced(order), s -> new TracedStep(s.id(), s.from(), s.to(), s.kind(), s.label(),
            s.condition(), s.certainty(), new Evidence(s.evidence().file(), s.evidence().line() + 1, ""),
            s.callSite(), s.nested())), order, "brak");
    }

    @Test
    void groupsMustNotBeMixed() {
        TracedFlow flow = traced(chat);
        List<TracedStep> all = new ArrayList<>(flow.steps());
        all.addAll(flow.uncertain());
        assertDifference(new TracedFlow(flow.start(), all, List.of(), flow.outside()), chat, "nadmiarowe genai-service");
        assertDifference(new TracedFlow(flow.start(), flow.steps(), flow.uncertain(), List.of()), chat,
            "poza przeplywem: brak genai-service GET /vets VectorStoreController.java:71");
        assertDifference(new TracedFlow(flow.start(), flow.steps(), flow.uncertain(),
            Collections.nCopies(4, flow.outside().getFirst())), chat, "poza przeplywem: nadmiarowe");
        assertEquals(List.of(), FlowDiff.compare(new TracedFlow(flow.start(), flow.steps(),
            flow.uncertain().reversed(), flow.outside().reversed()), chat));
    }

    @Test
    void startIsChecked() {
        FlowStart start = traced(chat).start();
        TracedFlow flow = traced(chat);
        assertDifference(new TracedFlow(new FlowStart(start.id(), start.serviceId(), start.kind(), start.method(),
            start.path(), "/chatclient", start.javaMethod(), start.evidence()), flow.steps(), flow.uncertain(),
            flow.outside()), chat, "poczatek");
    }

    private static void assertDifference(TracedFlow actual, ExpectedFlow expected, String fragment) {
        List<String> differences = FlowDiff.compare(actual, expected);
        assertTrue(differences.stream().anyMatch(d -> d.contains(fragment)), "Oczekiwano \"" + fragment + "\", jest: " + differences);
    }

    private static TracedFlow traced(ExpectedFlow flow) {
        Start s = flow.start();
        return new TracedFlow(
            new FlowStart(flow.id(), s.serviceId(), s.kind(), s.method(), s.path(), s.externalPath(), "metoda", s.evidence()),
            traced(flow.steps(), Certainty.CERTAIN), traced(flow.uncertain(), Certainty.UNCERTAIN),
            flow.outside().stream().map(o -> new OutsideCall(o.serviceId(), o.label(), o.startedBy(), o.evidence())).toList());
    }

    private static List<TracedStep> traced(List<Step> steps, Certainty certainty) {
        return steps.stream().map(s -> new TracedStep("id", s.from(), s.to(), s.kind(), s.label(),
            s.conditional() ? "warunek" : null, certainty, s.evidence().getFirst(),
            s.evidence().size() > 1 ? s.evidence().get(1) : null, traced(s.nested(), certainty))).toList();
    }

    private static TracedFlow inOrderService(TracedFlow flow, UnaryOperator<List<TracedStep>> change) {
        TracedStep proxy = flow.steps().getFirst();
        TracedStep service = proxy.nested().getFirst();
        TracedStep changed = withNested(service, change.apply(new ArrayList<>(service.nested())));
        return new TracedFlow(flow.start(), List.of(withNested(proxy, List.of(changed))), flow.uncertain(), flow.outside());
    }

    private static TracedFlow relabel(ExpectedFlow flow, String from, String to) {
        return mapSteps(traced(flow), s -> new TracedStep(s.id(), s.from(), s.to(), s.kind(),
            from.equals(s.label()) ? to : s.label(), s.condition(), s.certainty(), s.evidence(), s.callSite(), s.nested()));
    }

    private static TracedFlow mapSteps(TracedFlow flow, UnaryOperator<TracedStep> change) {
        return new TracedFlow(flow.start(), mapSteps(flow.steps(), change), flow.uncertain(), flow.outside());
    }

    private static List<TracedStep> mapSteps(List<TracedStep> steps, UnaryOperator<TracedStep> change) {
        return steps.stream().map(change).map(s -> withNested(s, mapSteps(s.nested(), change))).toList();
    }

    private static TracedStep withNested(TracedStep s, List<TracedStep> nested) {
        return new TracedStep(s.id(), s.from(), s.to(), s.kind(), s.label(), s.condition(), s.certainty(),
            s.evidence(), s.callSite(), nested);
    }
}
