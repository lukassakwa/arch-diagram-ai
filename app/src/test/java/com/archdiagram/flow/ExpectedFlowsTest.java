package com.archdiagram.flow;

import com.archdiagram.flow.ExpectedFlows.ExpectedFlow;
import com.archdiagram.flow.ExpectedFlows.Outside;
import com.archdiagram.flow.ExpectedFlows.Step;
import com.archdiagram.linker.EvidenceValidator;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.FieldSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wzorce przeplywow sa kompletne, a kazdy ich dowod istnieje w kodzie. */
class ExpectedFlowsTest {

    static final List<String> REPOSITORIES = ExpectedFlows.REPOSITORIES;

    @ParameterizedTest
    @FieldSource("REPOSITORIES")
    void everyEvidenceExistsInTheCode(String repository) {
        EvidenceValidator validator = new EvidenceValidator(ExpectedFlows.sources(repository));
        for (ExpectedFlow flow : ExpectedFlows.read(repository).flows()) {
            List<Evidence> evidence = new ArrayList<>(List.of(flow.start().evidence()));
            allSteps(flow).forEach(step -> {
                assertFalse(step.evidence().isEmpty(), flow.id() + ": krok bez dowodu " + step);
                evidence.addAll(step.evidence());
            });
            flow.outside().forEach(call -> evidence.add(call.evidence()));
            for (Evidence e : evidence) {
                assertFalse(e.snippet().isBlank(), flow.id() + ": pusty fragment " + e);
                assertTrue(validator.isValid(e), flow.id() + ": nieprawdziwy dowod " + e);
            }
        }
    }

    @ParameterizedTest
    @FieldSource("REPOSITORIES")
    void participantsAreTheSameAsInTheArchitectureModel(String repository) {
        ArchitectureModel model = ArchitectureModelJson.read(Path.of("src/test/resources/expected", repository + ".json"));
        ExpectedFlows expected = ExpectedFlows.read(repository);
        assertEquals(model.system(), expected.system());

        Set<String> known = new HashSet<>();
        model.services().forEach(s -> known.add(s.serviceId()));
        model.infra().forEach(n -> known.add(n.id()));
        for (ExpectedFlow flow : expected.flows()) {
            Stream.of(Stream.of(flow.start().serviceId()), allSteps(flow).flatMap(s -> Stream.of(s.from(), s.to())),
                    flow.outside().stream().map(Outside::serviceId)).flatMap(s -> s)
                .forEach(id -> assertTrue(known.contains(id), flow.id() + ": nieznany element " + id));
        }
    }

    @Test
    void startedByPointsToAnotherFlowOfTheSameRepository() {
        for (String repository : REPOSITORIES) {
            ExpectedFlows expected = ExpectedFlows.read(repository);
            for (ExpectedFlow flow : expected.flows()) {
                flow.outside().stream().filter(o -> o.startedBy() != null).forEach(o -> {
                    assertFalse(o.startedBy().equals(flow.id()));
                    expected.flow(o.startedBy());
                });
            }
        }
    }

    @Test
    void numberOfConnectionsMatchesTheSummaryTable() {
        TreeMap<String, String> counts = new TreeMap<>();
        for (String repository : REPOSITORIES) {
            for (ExpectedFlow flow : ExpectedFlows.read(repository).flows()) {
                long connections = flatten(flow.steps()).filter(s -> !s.from().equals(s.to())).count();
                counts.put(flow.id(), connections + "/" + flow.uncertain().size());
            }
        }
        assertEquals("{E1=5/2, E2=2/0, E3=5/2, E4=4/2, K1=12/3, K2=3/0, K3=5/3, P1=2/3, P2=3/0, P3=2/0, P4=2/0, P5=1/0}",
            counts.toString());
    }

    private static Stream<Step> allSteps(ExpectedFlow flow) {
        return Stream.concat(flatten(flow.steps()), flatten(flow.uncertain()));
    }

    private static Stream<Step> flatten(List<Step> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }
}
