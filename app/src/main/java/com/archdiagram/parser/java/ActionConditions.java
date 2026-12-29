package com.archdiagram.parser.java;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Warunki, pod ktorymi wykonuje sie biezace miejsce metody: galezie, w ktorych stoi, i wczesniejsze wyjscia, np. po
 * {@code if (jest) return;} dalszy kod dziala tylko przy {@code !jest}.
 */
final class ActionConditions {

    private final List<String> inherited;
    private final List<String> branches = new ArrayList<>();
    private List<String> afterReturn = new ArrayList<>();
    private List<String> afterBreak = new ArrayList<>();

    ActionConditions(List<String> inherited) {
        this.inherited = inherited;
    }

    void inBranch(String condition, Runnable body) {
        if (condition == null) {
            body.run();
            return;
        }
        branches.add(condition);
        body.run();
        branches.removeLast();
    }

    void inLoop(Runnable body) {
        List<String> before = afterBreak;
        afterBreak = new ArrayList<>(before);
        body.run();
        afterBreak = before;
    }

    void returned() {
        exit(afterReturn);
    }

    void brokeOut() {
        exit(afterBreak);
    }

    private void exit(List<String> exits) {
        if (!branches.isEmpty()) {
            exits.add(not(and(branches)));
        }
    }

    List<String> current() {
        Set<String> all = new LinkedHashSet<>(inherited);
        all.addAll(afterReturn);
        all.addAll(afterBreak);
        all.addAll(branches);
        return List.copyOf(all);
    }

    static String and(List<String> conditions) {
        return conditions.size() == 1 ? conditions.getFirst()
            : String.join(" && ", conditions.stream().map(c -> c.matches("(?s).*(\\|\\||\\?).*") ? "(" + c + ")" : c).toList());
    }

    static String not(String condition) {
        String simple = "[\\w.]+(\\([^()]*\\))?";
        if (condition.matches("!" + simple)) {
            return condition.substring(1);
        }
        return condition.matches(simple) ? "!" + condition : "!(" + condition + ")";
    }
}
