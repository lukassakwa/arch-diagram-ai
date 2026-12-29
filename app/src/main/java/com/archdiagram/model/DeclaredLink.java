package com.archdiagram.model;

/** Polaczenie serwisu odczytane przez parser z konfiguracji, adnotacji albo zaleznosci, np. rejestracja w Eurece. */
public record DeclaredLink(String from, String targetHost, String targetRole, String label, Evidence evidence) {
}
