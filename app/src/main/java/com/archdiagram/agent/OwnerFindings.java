package com.archdiagram.agent;

import com.archdiagram.model.HttpCall;

import java.util.List;

/** Czesc {@code ServiceContract}, ktora uzupelnia agent-wlasciciel. */
public record OwnerFindings(
    String responsibility,
    List<HttpCall> calls,
    List<String> unresolved) {
}
