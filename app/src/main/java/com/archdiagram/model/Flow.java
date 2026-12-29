package com.archdiagram.model;

import java.util.List;

/** Scenariusz (np. "zlozenie zamowienia"), ktory staje sie diagramem sekwencji. */
public record Flow(String trigger, List<FlowStep> steps) {
}
