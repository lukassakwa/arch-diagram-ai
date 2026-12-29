package com.archdiagram.model;

/** Dowod na istnienie faktu: plik, linia i fragment kodu/konfiguracji, z ktorego fakt wynika. */
public record Evidence(String file, int line, String snippet) {
}
