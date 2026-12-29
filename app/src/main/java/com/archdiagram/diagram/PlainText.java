package com.archdiagram.diagram;

/**
 * Tekst propozycji (od LLM albo z pliku) jako zwykly podpis: bez znakow, ktore w PlantUML znacza formatowanie albo
 * koniec napisu.
 */
public final class PlainText {

    private PlainText() {
    }

    public static String of(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.strip().replaceAll("\\s+", " ")
            .replace('"', '\'').replace('\\', '/').replace('~', '-').replace('<', '‹').replace('>', '›')
            .replaceAll("([*_/\\-\\[\\]'=])\\1+", "$1");
    }
}
