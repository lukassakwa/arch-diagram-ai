package com.archdiagram.flow;

import com.archdiagram.model.Evidence;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Wzorce przeplywow z {@code src/test/resources/expected-flows}. */
record ExpectedFlows(String system, List<ExpectedFlow> flows) {

    static final List<String> REPOSITORIES =
        List.of("microservice-kafka", "ewolff-microservice", "spring-petclinic-microservices");

    static ExpectedFlows read(String repository) {
        try {
            return new ObjectMapper().readValue(
                Files.readString(Path.of("src/test/resources/expected-flows", repository + ".json")), ExpectedFlows.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Path sources(String repository) {
        return Path.of("src/test/resources/fixtures", repository);
    }

    ExpectedFlow flow(String id) {
        return flows.stream().filter(f -> f.id().equals(id)).findFirst().orElseThrow();
    }

    record ExpectedFlow(String id, String name, Start start, List<Step> steps, List<Step> uncertain, List<Outside> outside) {
    }

    record Start(String serviceId, StartKind kind, String method, String path, String externalPath, Evidence evidence) {
    }

    record Step(String from, String to, StepKind kind, String label, String note, boolean conditional,
        String anyOrder, Boolean checked, List<Evidence> evidence, List<Step> nested) {

        Step {
            checked = checked == null || checked;
            nested = nested == null ? List.of() : nested;
        }
    }

    record Outside(String serviceId, String label, String startedBy, Evidence evidence) {
    }
}
