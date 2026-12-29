package com.archdiagram.flow;

import com.archdiagram.model.Evidence;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Poczatek przeplywu. */
public record FlowStart(String id, String serviceId, StartKind kind, String method, String path,
    String externalPath, String javaMethod, Evidence evidence,
    @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean pattern) {

    public FlowStart(String id, String serviceId, StartKind kind, String method, String path, String externalPath,
                     String javaMethod, Evidence evidence) {
        this(id, serviceId, kind, method, path, externalPath, javaMethod, evidence, false);
    }
}
