package com.archdiagram.model;

/** Pojedynczy krok scenariusza (diagramu sekwencji), np. zapis do bazy albo wyslanie na topik. */
public record FlowStep(int order, String action, String target, Evidence evidence) {
}
