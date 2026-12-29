package com.archdiagram.scanner;

import com.archdiagram.model.Evidence;

import java.nio.file.Path;

/**
 * Mikroserwis wykryty bez LLM: katalog z {@code pom.xml} opartym na Spring Boot, dla ktorego docker-compose ma sekcje
 * {@code build} wskazujaca na ten katalog.
 */
public record DetectedService(
    String serviceId,
    Path moduleDir,
    Evidence composeEvidence,
    Evidence pomEvidence) {
}
