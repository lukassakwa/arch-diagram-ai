package com.archdiagram.model;

import java.util.List;

/** Jedyne zrodlo dla wszystkich diagramow (HLD i LLD). */
public record ArchitectureModel(
    String system,
    List<ServiceContract> services,
    List<InfraNode> infra,
    List<Relation> relations,
    List<String> warnings) {
}
