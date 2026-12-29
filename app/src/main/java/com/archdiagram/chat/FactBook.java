package com.archdiagram.chat;

import com.archdiagram.model.Evidence;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** Fakty z dowodem, ktore agent prowadzacy zobaczyl w tej rozmowie. */
final class FactBook {

    private static final Pattern REFERENCE = Pattern.compile("\\bF\\d+\\b");
    private static final Pattern RANGE = Pattern.compile("\\bF(\\d+)\\s*[-–—]\\s*F?(\\d+)\\b");
    private static final Pattern BARE_NUMBERS = Pattern.compile("\\[\\s*\\d+(?:\\s*[,–—-]\\s*\\d+)*\\s*]");
    private static final int MAX_RANGE = 10;

    record Fact(String id, String source, String text, List<Evidence> evidence, boolean lasting) {

        String place() {
            return (lasting ? source + " " : "") + places(evidence.subList(0, 1));
        }

        String line() {
            return id + " (" + source + "): " + text + " [" + places(evidence) + "]";
        }
    }

    private final Map<String, Fact> facts = new LinkedHashMap<>();
    private final List<String> unknown = new ArrayList<>();

    synchronized Fact add(String source, String text, List<Evidence> evidence, boolean lasting) {
        for (Fact known : facts.values()) {
            if (known.source().equals(source) && known.text().equals(text) && known.evidence().equals(evidence)) {
                return known;
            }
        }
        Fact fact = new Fact("F" + (facts.size() + 1), source, text, List.copyOf(evidence), lasting);
        facts.put(fact.id(), fact);
        return fact;
    }

    synchronized void addUnknown(String source, String text) {
        String line = source + ": " + text;
        if (!unknown.contains(line)) {
            unknown.add(line);
        }
    }

    synchronized Fact get(String id) {
        return facts.get(id);
    }

    synchronized List<Fact> all() {
        return List.copyOf(facts.values());
    }

    synchronized List<String> unknown() {
        return List.copyOf(unknown);
    }

    static List<String> references(String text) {
        return REFERENCE.matcher(expanded(text)).results().map(m -> m.group()).distinct().toList();
    }

    private static String expanded(String text) {
        String named = BARE_NUMBERS.matcher(text).replaceAll(m -> m.group().replaceAll("\\d+", "F$0"));
        return RANGE.matcher(named).replaceAll(m -> {
            int from = Integer.parseInt(m.group(1));
            int to = Integer.parseInt(m.group(2));
            return to < from || to - from > MAX_RANGE ? "F" + from + ", F" + to
                : IntStream.rangeClosed(from, to).mapToObj(i -> "F" + i).collect(Collectors.joining(", "));
        });
    }

    String withPlaces(String text) {
        Function<String, String> place = id -> {
            Fact fact = get(id);
            return fact == null ? "brak dowodu" : fact.place();
        };
        return REFERENCE.matcher(expanded(text)).replaceAll(m -> Matcher.quoteReplacement(place.apply(m.group())));
    }

    static List<Evidence> withoutRepeats(Stream<Evidence> evidence) {
        Map<String, Evidence> byLine = new LinkedHashMap<>();
        evidence.forEach(e -> byLine.putIfAbsent(e.file() + ":" + e.line(), e));
        return List.copyOf(byLine.values());
    }

    static String places(List<Evidence> evidence) {
        return evidence.stream().map(e -> e.file().replaceFirst("^.*/", "") + ":" + e.line()).distinct()
            .collect(Collectors.joining(", "));
    }
}
