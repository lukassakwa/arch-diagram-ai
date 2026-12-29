package com.archdiagram.parser.spring;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Jak filtry trasy Spring Cloud Gateway zmieniaja poczatek sciezki. */
final class GatewayFilters {

    private static final Pattern REWRITE_FROM = Pattern.compile("\\^?((?:/[\\w.-]+)*)/?\\??\\(\\?<(\\w+)>/?\\.\\*\\)\\$?");
    private static final Pattern REWRITE_TO = Pattern.compile("((?:/[\\w.-]+)*)/?\\$\\\\?\\{(\\w+)}");

    record Rewrite(String prefix, String targetPrefix) {
    }

    private GatewayFilters() {
    }

    static Rewrite apply(String prefix, List<String> filters) {
        String external = prefix;
        String target = withoutTrailingSlash(prefix);
        for (String filter : filters) {
            int separator = filter.indexOf('=');
            String name = separator < 0 ? filter : filter.substring(0, separator).strip();
            String value = separator < 0 ? "" : filter.substring(separator + 1).strip();
            switch (name) {
                case "StripPrefix" -> {
                    if (!value.matches("\\d{1,2}")) {
                        return new Rewrite(external, null);
                    }
                    for (int i = Integer.parseInt(value); i > 0; i--) {
                        if (target.isEmpty()) {
                            external = withoutTrailingSlash(external) + "/*";
                        } else {
                            int next = target.indexOf('/', 1);
                            target = next < 0 ? "" : target.substring(next);
                        }
                    }
                }
                case "PrefixPath" -> target = withoutTrailingSlash(value) + target;
                case "RewritePath" -> {
                    int comma = value.lastIndexOf(',');
                    Matcher from = REWRITE_FROM.matcher(comma < 0 ? "" : value.substring(0, comma).strip());
                    Matcher to = REWRITE_TO.matcher(value.substring(comma + 1).strip());
                    if (!from.matches() || !to.matches() || !from.group(2).equals(to.group(2))
                        || !(target + "/").startsWith(from.group(1) + "/")) {
                        return new Rewrite(external, null);
                    }
                    target = to.group(1) + target.substring(from.group(1).length());
                }
                case "SetPath" -> {
                    return new Rewrite(external, null);
                }
                default -> { }
            }
        }
        return new Rewrite(external, target);
    }

    private static String withoutTrailingSlash(String path) {
        return path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }
}
