package com.archdiagram.model;

/** Baza danych, z ktorej korzysta serwis, np. {@code postgresql} na hoscie {@code postgres}. */
public record DataStore(String type, String host, String database, Evidence evidence) {
}
