package com.archdiagram.model;

/** Polaczenie miedzy dwoma elementami modelu (np. serwis -> broker), jedno z 11 oczekiwanych w projekcie testowym. */
public record Relation(String from, String to, String protocol, String label, Evidence evidence) {
}
