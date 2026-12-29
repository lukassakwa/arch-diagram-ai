package com.archdiagram.parser.java;

import com.archdiagram.model.HttpCall;
import com.archdiagram.parser.java.CodeAction.Kind;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Metody jednego serwisu i to, co wywoluja. */
public final class CodeIndex {

    private final Map<String, CodeMethod> methods;
    private final Map<String, List<String>> startMethods;
    private final List<String> tools;
    private final List<CodeAction> outsideMethods;
    private final List<HttpCall> unusedClientCalls;
    private final Set<String> withCalls;
    private final Set<String> withSteps;

    CodeIndex(Map<String, CodeMethod> methods, Map<String, List<String>> startMethods, List<String> tools,
              List<CodeAction> outsideMethods, List<HttpCall> unusedClientCalls) {
        this.tools = tools;
        this.outsideMethods = outsideMethods;
        this.unusedClientCalls = unusedClientCalls;
        this.methods = methods;
        this.startMethods = startMethods;
        this.withCalls = leadingTo(EnumSet.of(Kind.HTTP, Kind.DATABASE, Kind.PUBLISH, Kind.MODEL));
        this.withSteps = leadingTo(EnumSet.complementOf(EnumSet.of(Kind.METHOD)));
    }

    static String startKey(String file, String javaMethod) {
        return file + "#" + javaMethod;
    }

    public CodeMethod method(String id) {
        return methods.get(id);
    }

    public List<String> startMethods(String file, String javaMethod) {
        return startMethods.getOrDefault(startKey(file, javaMethod), List.of());
    }

    public List<String> tools() {
        return tools;
    }

    public List<HttpCall> unusedClientCalls() {
        return unusedClientCalls;
    }

    public List<CodeAction> calls() {
        return Stream.concat(methods.values().stream().flatMap(m -> m.actions().stream()), outsideMethods.stream())
            .filter(CodeIndex::isCall).toList();
    }

    public List<CodeAction> callsFrom(List<String> start) {
        List<CodeAction> result = new ArrayList<>();
        Set<String> visited = new LinkedHashSet<>(start);
        Deque<String> waiting = new ArrayDeque<>(visited);
        while (!waiting.isEmpty()) {
            for (CodeAction action : methods.get(waiting.remove()).actions()) {
                if (isCall(action)) {
                    result.add(action);
                }
                (action.kind() == Kind.MODEL ? tools : action.targets()).stream().filter(visited::add).forEach(waiting::add);
            }
        }
        return result;
    }

    private static boolean isCall(CodeAction action) {
        return action.kind() == Kind.HTTP || action.kind() == Kind.DATABASE || action.kind() == Kind.PUBLISH
            || action.kind() == Kind.UNRECOGNIZED;
    }

    public boolean leadsToCall(String id) {
        return withCalls.contains(id);
    }

    public boolean leadsToStep(String id) {
        return withSteps.contains(id);
    }

    private Set<String> leadingTo(Set<Kind> kinds) {
        Set<String> result = new HashSet<>();
        boolean changed = true;
        while (changed) {
            changed = false;
            for (CodeMethod method : methods.values()) {
                if (!result.contains(method.id()) && method.actions().stream().anyMatch(a -> kinds.contains(a.kind())
                    || a.kind() == Kind.METHOD && a.targets().stream().anyMatch(result::contains))) {
                    result.add(method.id());
                    changed = true;
                }
            }
        }
        return result;
    }
}
