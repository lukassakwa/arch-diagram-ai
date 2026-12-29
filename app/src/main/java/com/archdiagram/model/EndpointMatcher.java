package com.archdiagram.model;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Dopasowuje wywolanie HTTP do endpointu tak jak Spring: {@code /orders/5} pasuje do {@code /orders/{id}}. */
public final class EndpointMatcher {

    private static final Pattern VARIABLE = Pattern.compile("\\{(?:[^{}]|\\{[^{}]*})*}|\\*+");

    private EndpointMatcher() {
    }

    public static boolean matches(HttpCall call, Endpoint endpoint) {
        return matches(call.method(), call.path(), endpoint.method(), endpoint.path());
    }

    public static boolean matches(String method, String path, String endpointMethod, String endpointPath) {
        return method != null && path != null
            && (method.equalsIgnoreCase(endpointMethod) || Endpoint.ANY_METHOD.equals(endpointMethod))
            && matches(segments(path), segments(endpointPath));
    }

    public static int specificity(String path, String endpointPath) {
        List<String> actual = segments(path);
        List<String> pattern = segments(endpointPath);
        int score = 0;
        for (int i = 0; i < Math.min(actual.size(), pattern.size()) && !pattern.get(i).equals("**"); i++) {
            score += closeness(actual.get(i), pattern.get(i));
        }
        return score;
    }

    private static int closeness(String segment, String pattern) {
        if (!isVariable(segment)) {
            return segment.equals(pattern) ? 3 : isVariable(pattern) && !fixedText(pattern).isEmpty() ? 1 : 0;
        }
        if (!isVariable(pattern)) {
            return 0;
        }
        return fixedText(segment).equals(fixedText(pattern)) ? 2 : fixedText(pattern).isEmpty() ? 0 : 1;
    }

    private static boolean matches(List<String> path, List<String> pattern) {
        for (int i = 0; i < pattern.size(); i++) {
            if (pattern.get(i).equals("**")) {
                return true;
            }
            if (i >= path.size() || !segmentMatches(path.get(i), pattern.get(i))) {
                return false;
            }
        }
        return path.size() == pattern.size();
    }

    private static boolean segmentMatches(String segment, String pattern) {
        if (segment.equals(pattern)) {
            return true;
        }
        if (isVariable(segment) && isVariable(pattern)) {
            String before = beforeVariable(segment);
            String after = afterVariable(segment);
            String patternBefore = beforeVariable(pattern);
            String patternAfter = afterVariable(pattern);
            return (before.startsWith(patternBefore) || patternBefore.startsWith(before))
                && (after.endsWith(patternAfter) || patternAfter.endsWith(after));
        }
        return isVariable(pattern) ? asRegex(pattern).matcher(segment).matches()
            : isVariable(segment) && asRegex(segment).matcher(pattern).matches();
    }

    private static boolean isVariable(String segment) {
        return VARIABLE.matcher(segment).find();
    }

    private static String fixedText(String segment) {
        return VARIABLE.matcher(segment).replaceAll("");
    }

    private static String beforeVariable(String segment) {
        return VARIABLE.split(segment, -1)[0];
    }

    private static String afterVariable(String segment) {
        String[] texts = VARIABLE.split(segment, -1);
        return texts[texts.length - 1];
    }

    private static Pattern asRegex(String segment) {
        StringBuilder regex = new StringBuilder();
        Matcher variable = VARIABLE.matcher(segment);
        int end = 0;
        while (variable.find()) {
            regex.append(Pattern.quote(segment.substring(end, variable.start()))).append(".*");
            end = variable.end();
        }
        return Pattern.compile(regex.append(Pattern.quote(segment.substring(end))).toString());
    }

    private static List<String> segments(String path) {
        return Arrays.stream(path.replaceFirst("[?#].*$", "").split("/")).filter(s -> !s.isEmpty()).toList();
    }
}
