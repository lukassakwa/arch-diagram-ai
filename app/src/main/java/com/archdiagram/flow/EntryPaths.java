package com.archdiagram.flow;

import com.archdiagram.model.Evidence;
import com.archdiagram.model.RouteRule;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/** Drogi przez bramy i proxy: od uzytkownika do endpointu oraz dalej od bramy, gdy wywoluje ja inny serwis. */
public final class EntryPaths {

    public record Hop(String element, String path, Evidence route) {
    }

    private final List<RouteRule> routes;
    private final Set<String> entryPoints;
    private final Map<String, String> aliases;

    public EntryPaths(List<RouteRule> routes, Set<String> entryPoints, Map<String, String> aliases) {
        this.routes = routes;
        this.entryPoints = entryPoints;
        this.aliases = aliases;
    }

    public List<Hop> find(String service, String path) {
        Set<List<String>> visited = new HashSet<>();
        Set<String> elements = new HashSet<>(Set.of(service));
        List<List<Hop>> current = List.of(List.of(new Hop(service, path, null)));
        while (!current.isEmpty()) {
            Optional<List<Hop>> entry = current.stream().filter(p -> entryPoints.contains(p.getFirst().element())).findFirst();
            if (entry.isPresent()) {
                return entry.get();
            }
            List<List<Hop>> previous = new ArrayList<>();
            for (List<Hop> way : current) {
                Hop first = way.getFirst();
                for (RouteRule rule : routes) {
                    String from = resolve(rule.route().from());
                    if (resolve(rule.route().targetHost()).equals(first.element()) && !elements.contains(from)) {
                        rule.externalPath(first.path()).filter(p -> visited.add(List.of(from, p))).ifPresent(p -> {
                            List<Hop> longer = new ArrayList<>(List.of(new Hop(from, p, null),
                                new Hop(first.element(), first.path(), rule.route().evidence())));
                            longer.addAll(way.subList(1, way.size()));
                            previous.add(longer);
                        });
                    }
                }
            }
            previous.forEach(p -> elements.add(p.getFirst().element()));
            current = previous;
        }
        return List.of();
    }

    public List<Hop> forward(String gateway, String path) {
        List<Hop> best = List.of();
        int longest = -1;
        for (RouteRule rule : routes) {
            Optional<String> next = resolve(rule.route().from()).equals(gateway) ? rule.servicePath(path) : Optional.empty();
            if (next.isPresent() && rule.route().pathPrefix().length() >= longest) {
                Hop hop = new Hop(resolve(rule.route().targetHost()), next.get(), rule.route().evidence());
                boolean longer = rule.route().pathPrefix().length() > longest;
                longest = rule.route().pathPrefix().length();
                if (longer) {
                    best = List.of(hop);
                } else if (best.stream().noneMatch(h -> h.element().equals(hop.element()) && h.path().equals(hop.path()))) {
                    best = Stream.concat(best.stream(), Stream.of(hop)).toList();
                }
            }
        }
        return best;
    }

    private String resolve(String name) {
        return aliases.getOrDefault(name.toLowerCase(Locale.ROOT), name);
    }
}
