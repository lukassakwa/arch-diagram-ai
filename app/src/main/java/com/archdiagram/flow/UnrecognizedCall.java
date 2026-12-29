package com.archdiagram.flow;

import com.archdiagram.model.Evidence;

/**
 * Miejsce, w ktorym serwis na pewno cos wysyla, ale z kodu nie da sie odczytac dokad, np. adres sklada sie dopiero w
 * trakcie dzialania.
 */
public record UnrecognizedCall(String serviceId, String label, String condition, Evidence evidence) {
}
