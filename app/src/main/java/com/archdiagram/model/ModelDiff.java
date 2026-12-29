package com.archdiagram.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Porownuje wynik analizy ({@code actual}) z oczekiwanym modelem ({@code expected}) i wypisuje brakujace oraz
 * nadmiarowe polaczenia i elementy.
 */
public record ModelDiff(
    List<String> missingElements,
    List<String> extraElements,
    List<Pair> missingRelations,
    List<Pair> extraRelations) {

    public record Pair(String from, String to) {
        @Override
        public String toString() {
            return from + " -> " + to;
        }
    }

    public static ModelDiff compare(ArchitectureModel actual, ArchitectureModel expected) {
        Set<String> actualElements = elementIds(actual);
        Set<String> expectedElements = elementIds(expected);

        List<String> missingElements = expectedElements.stream()
            .filter(id -> !actualElements.contains(id))
            .collect(Collectors.toCollection(ArrayList::new));
        List<String> extraElements = actualElements.stream()
            .filter(id -> !expectedElements.contains(id))
            .collect(Collectors.toCollection(ArrayList::new));

        Set<Pair> actualPairs = relationPairs(actual);
        Set<Pair> expectedPairs = relationPairs(expected);

        List<Pair> missingRelations = expectedPairs.stream()
            .filter(p -> !actualPairs.contains(p))
            .collect(Collectors.toCollection(ArrayList::new));
        List<Pair> extraRelations = actualPairs.stream()
            .filter(p -> !expectedPairs.contains(p))
            .collect(Collectors.toCollection(ArrayList::new));

        return new ModelDiff(missingElements, extraElements, missingRelations, extraRelations);
    }

    private static Set<String> elementIds(ArchitectureModel model) {
        Set<String> ids = new LinkedHashSet<>();
        model.services().forEach(s -> ids.add(s.serviceId()));
        model.infra().forEach(n -> ids.add(n.id()));
        return ids;
    }

    private static Set<Pair> relationPairs(ArchitectureModel model) {
        Set<Pair> pairs = new LinkedHashSet<>();
        model.relations().forEach(r -> pairs.add(new Pair(r.from(), r.to())));
        return pairs;
    }

    public boolean isEmpty() {
        return missingElements.isEmpty() && extraElements.isEmpty()
            && missingRelations.isEmpty() && extraRelations.isEmpty();
    }

    public String format() {
        if (isEmpty()) {
            return "Model zgodny z oczekiwanym wynikiem.";
        }
        StringBuilder sb = new StringBuilder();
        appendSection(sb, "Brakujace elementy", missingElements);
        appendSection(sb, "Nadmiarowe elementy", extraElements);
        appendSection(sb, "Brakujace polaczenia", missingRelations.stream().map(Pair::toString).toList());
        appendSection(sb, "Nadmiarowe polaczenia", extraRelations.stream().map(Pair::toString).toList());
        return sb.toString().strip();
    }

    private static void appendSection(StringBuilder sb, String title, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        sb.append(title).append(" (").append(items.size()).append("):\n");
        for (String item : items) {
            sb.append("  - ").append(item).append('\n');
        }
    }
}
