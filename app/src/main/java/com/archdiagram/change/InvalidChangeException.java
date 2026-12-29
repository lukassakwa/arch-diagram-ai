package com.archdiagram.change;

import java.util.List;

/** Lista zmian nie pasuje do modelu. */
public final class InvalidChangeException extends RuntimeException {

    private final List<String> problems;

    public InvalidChangeException(List<String> problems) {
        super(String.join("\n", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
