package com.archdiagram.model;

import java.util.Arrays;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Trasa razem z regula zamiany sciezki. */
public record RouteRule(Route route, String targetPrefix) {

    public static RouteRule withoutPath(Route route) {
        return new RouteRule(route, null);
    }

    public Optional<String> externalPath(String servicePath) {
        if (route.pathPrefix() == null || targetPrefix == null || !servicePath.startsWith(targetPrefix)) {
            return Optional.empty();
        }
        String rest = servicePath.substring(targetPrefix.length());
        if (rest.isEmpty()) {
            return Optional.of(route.pathPrefix());
        }
        if (!rest.startsWith("/") && !targetPrefix.endsWith("/")) {
            return Optional.empty();
        }
        String prefix = route.pathPrefix().replaceFirst("/$", "");
        return Optional.of(prefix + (rest.startsWith("/") ? rest : "/" + rest));
    }

    public Optional<String> servicePath(String requestPath) {
        if (route.pathPrefix() == null || targetPrefix == null) {
            return Optional.empty();
        }
        String prefix = Arrays.stream(route.pathPrefix().replaceFirst("/$", "").split("/", -1))
            .map(part -> part.equals("*") ? "[^/?]+" : Pattern.quote(part)).collect(Collectors.joining("/"));
        Matcher request = Pattern.compile(prefix + "(/[^?]*)?(\\?.*)?").matcher(requestPath);
        if (!request.matches()) {
            return Optional.empty();
        }
        String path = targetPrefix.replaceFirst("/$", "") + (request.group(1) == null ? "" : request.group(1));
        return Optional.of((path.isEmpty() ? "/" : path) + (request.group(2) == null ? "" : request.group(2)));
    }
}
