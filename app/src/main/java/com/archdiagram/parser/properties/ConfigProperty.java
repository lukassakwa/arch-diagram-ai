package com.archdiagram.parser.properties;

import com.archdiagram.model.Evidence;

/** Jeden wpis konfiguracji Springa. */
public record ConfigProperty(String key, String value, Evidence evidence) {
}
