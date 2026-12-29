package com.archdiagram.parser.compose;

import java.util.List;

/** Wynik parsowania jednego pliku docker-compose.yml. */
public record ComposeFile(String file, List<ComposeService> services) {

    public ComposeService service(String name) {
        return services.stream()
            .filter(s -> s.name().equals(name))
            .findFirst()
            .orElseThrow(() -> new java.util.NoSuchElementException("Brak serwisu w docker-compose: " + name));
    }
}
