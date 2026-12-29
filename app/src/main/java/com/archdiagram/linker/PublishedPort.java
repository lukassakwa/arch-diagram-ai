package com.archdiagram.linker;

import com.archdiagram.model.Evidence;

/** Port kontenera wystawiony na hosta w docker-compose, odczytany przez parser (bez LLM). */
public record PublishedPort(String elementId, String mapping, Evidence evidence) {
}
