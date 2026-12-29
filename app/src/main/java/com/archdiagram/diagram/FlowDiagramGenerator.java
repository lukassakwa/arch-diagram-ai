package com.archdiagram.diagram;

import com.archdiagram.change.ChangeKind;
import com.archdiagram.flow.Certainty;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.FlowTracer;
import com.archdiagram.flow.StepKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Roles;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Diagram sekwencji Mermaid z {@link TracedFlow}. */
public final class FlowDiagramGenerator {

    private static final int MAX_CONDITION = 80;

    private static final Pattern TOOL = Pattern.compile(
        "^(.*?" + Pattern.quote(FlowTracer.TOOL_CONDITION) + "\\w+)(?: && (.*))?$", Pattern.DOTALL);

    private static final Pattern SIMPLE_ID = Pattern.compile("\\w+(?:-\\w+)*");
    private static final Set<String> KEYWORDS = Set.of("acc", "activate", "actor", "alt", "and", "as", "autonumber", "box",
        "break", "create", "critical", "deactivate", "destroy", "details", "else", "end", "left", "link", "links", "loop",
        "note", "off", "opt", "option", "or", "over", "par", "par_over", "participant", "properties", "rect", "right",
        "sequencediagram", "title");

    private static final Map<ChangeKind, String> BACKGROUNDS = Map.of(ChangeKind.ADDED, "rgb(214, 240, 221)",
        ChangeKind.CHANGED, "rgb(255, 232, 207)", ChangeKind.REMOVED, "rgb(252, 222, 220)");
    private static final int NOTE_WIDTH = 45;
    private static final int MAX_NOTE = 220;

    public record Highlights(Map<String, ChangeKind> steps, Map<String, String> notes) {
    }

    private final Set<String> actors;

    public FlowDiagramGenerator(ArchitectureModel model) {
        actors = model.infra().stream().filter(n -> Roles.ACTOR.equalsIgnoreCase(n.role()))
            .map(InfraNode::id).collect(Collectors.toSet());
    }

    public NamedSequenceDiagram generate(String key, TracedFlow flow, Map<String, String> descriptions) {
        return new Drawing(flow.steps(), flow.uncertain(), descriptions, new Highlights(Map.of(), Map.of()))
            .draw(key, title(flow.start()), flow.start().serviceId());
    }

    public NamedSequenceDiagram generateChanged(String key, String title, String service, List<TracedStep> steps,
                                                List<TracedStep> uncertain, Highlights highlights) {
        return new Drawing(steps, uncertain, Map.of(), highlights).draw(key, title, service);
    }

    private final class Drawing {

        private final List<TracedStep> steps;
        private final List<TracedStep> uncertain;
        private final Highlights highlights;
        private final Set<String> noted = new HashSet<>();
        private final Map<String, String> descriptions;
        private final Map<String, String> participants = new LinkedHashMap<>();
        private final List<String> lines = new ArrayList<>();
        private final List<SequenceMessage> messages = new ArrayList<>();
        private final Set<String> askedModels = new HashSet<>();

        Drawing(List<TracedStep> steps, List<TracedStep> uncertain, Map<String, String> descriptions, Highlights highlights) {
            this.steps = steps;
            this.uncertain = uncertain;
            this.highlights = highlights;
            this.descriptions = descriptions;
        }

        NamedSequenceDiagram draw(String key, String title, String service) {
            for (TracedStep step : steps) {
                step(step, step.condition(), 1, false, null);
            }
            if (service != null) {
                participant(service);
                note(service, 1);
            }
            StringBuilder text = new StringBuilder("sequenceDiagram\n  title ").append(escape(title)).append('\n');
            participants.forEach((id, name) -> text.append(actors.contains(id) ? "  actor " : "  participant ")
                .append(name).append(name.equals(id) ? "" : " as " + escape(id)).append('\n'));
            lines.forEach(l -> text.append(l).append('\n'));
            return new NamedSequenceDiagram(key, title, text.toString(), List.copyOf(messages));
        }

        private void step(TracedStep step, String condition, int depth, boolean marked, ChangeKind outer) {
            ChangeKind own = highlights.steps().get(step.id());
            ChangeKind change = own != null ? own : outer;
            boolean framed = own != null && own != outer;
            ChangeKind inherited = change == ChangeKind.CHANGED ? null : change;
            note(step.from(), depth);
            if (framed) {
                line(depth, "rect " + BACKGROUNDS.get(own));
            }
            int inside = framed ? depth + 1 : depth;
            boolean byArchitect = step.certainty() == Certainty.CONFIRMED_BY_ARCHITECT;
            boolean confirmed = byArchitect || step.certainty() == Certainty.CONFIRMED_BY_AGENT;
            String label = (own == null ? "" : prefix(own)) + label(step, descriptions.get(step.id())) + (condition == null ? "" : " [" + shorten(condition) + "]")
                + (!confirmed || marked ? "" : byArchitect ? " – podane przez architekta" : " – potwierdzone przez agenta")
                + (step.note() == null ? "" : " – " + step.note());
            String arrow = (change == ChangeKind.REMOVED ? "-" : "")
                + (step.kind() == StepKind.PUBLISH || step.kind() == StepKind.CONSUME ? "-)" : "->>");
            line(inside, participant(step.from()) + arrow + participant(step.to()) + ": " + escape(label));
            messages.add(new SequenceMessage(step.from(), step.to(), label, step.evidence(), step.id()));
            if (framed && own == ChangeKind.CHANGED) {
                line(depth, "end");
                inside = depth;
            }
            if (change != ChangeKind.REMOVED) {
                note(step.to(), inside);
            }

            int next = inside;
            if (step.kind() == StepKind.PUBLISH && step.nested().size() > 1) {
                consumers(step.nested(), next, confirmed, inherited);
            } else {
                step.nested().forEach(s -> step(s, s.condition(), next, confirmed, inherited));
            }
            if (step.kind() == StepKind.INTERNAL && step.label().equals(FlowTracer.MODEL_QUESTION)
                && askedModels.add(step.from())) {
                tools(step.from(), next);
            }
            if (framed && own != ChangeKind.CHANGED) {
                line(depth, "end");
            }
        }

        private void note(String element, int depth) {
            String text = highlights.notes().get(element);
            if (text != null && noted.add(element)) {
                line(depth, "rect " + BACKGROUNDS.get(ChangeKind.CHANGED));
                line(depth + 1, "Note over " + participant(element) + ": " + wrapped("Zmiana: " + text));
                line(depth, "end");
            }
        }

        private void consumers(List<TracedStep> consumers, int depth, boolean marked, ChangeKind outer) {
            for (int i = 0; i < consumers.size(); i++) {
                line(depth, (i == 0 ? "par " : "and ") + escape(consumers.get(i).to()));
                step(consumers.get(i), consumers.get(i).condition(), depth + 1, marked, outer);
            }
            line(depth, "end");
        }

        private void tools(String service, int depth) {
            Map<String, List<TracedStep>> byTool = new LinkedHashMap<>();
            for (TracedStep step : uncertain) {
                Matcher tool = tool(step);
                if (tool != null && step.from().equals(service)) {
                    byTool.computeIfAbsent(tool.group(1), t -> new ArrayList<>()).add(step);
                }
            }
            byTool.forEach((tool, steps) -> {
                line(depth, "opt " + escape("jeśli " + tool));
                steps.forEach(s -> step(s, tool(s).group(2), depth + 1, false, null));
                line(depth, "end");
            });
        }

        private void line(int depth, String text) {
            lines.add("  ".repeat(depth) + text);
        }

        private String participant(String id) {
            return participants.computeIfAbsent(id, i -> isSafe(i) ? i : "element_" + (participants.size() + 1));
        }
    }

    private static String label(TracedStep step, String description) {
        boolean connection = step.kind() != StepKind.DATABASE && step.kind() != StepKind.INTERNAL;
        if (description != null) {
            return connection ? description + " (" + step.label() + ")" : description;
        }
        return step.kind() == StepKind.DATABASE ? "operacja na bazie: " + step.label() : step.label();
    }

    private static Matcher tool(TracedStep step) {
        Matcher matcher = TOOL.matcher(step.condition() == null ? "" : step.condition());
        return matcher.matches() ? matcher : null;
    }

    private static String prefix(ChangeKind kind) {
        return switch (kind) {
            case ADDED -> "nowe: ";
            case CHANGED -> "zmienione: ";
            case REMOVED -> "usunięte: ";
        };
    }

    private static String wrapped(String text) {
        String line = text.replaceAll("\\s+", " ").strip();
        StringBuilder result = new StringBuilder();
        int width = 0;
        for (String word : (line.length() <= MAX_NOTE ? line : line.substring(0, MAX_NOTE - 1).strip() + "…").split(" ")) {
            boolean fits = width == 0 || width + 1 + word.length() <= NOTE_WIDTH;
            result.append(width == 0 ? "" : fits ? " " : "<br/>").append(escape(word));
            width = fits ? width + 1 + word.length() : word.length();
        }
        return result.toString();
    }

    public static String title(FlowStart start) {
        return start.externalPath() == null ? start.id() : start.method() + " " + start.externalPath();
    }

    private static boolean isSafe(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        return SIMPLE_ID.matcher(id).matches() && !lower.contains("-x") && !lower.startsWith("element_")
            && !KEYWORDS.contains(lower.replaceFirst("-.*$", ""));
    }

    private static String shorten(String text) {
        String line = text.replaceAll("\\s+", " ").strip();
        return line.length() <= MAX_CONDITION ? line : line.substring(0, MAX_CONDITION - 1).strip() + "…";
    }

    private static String escape(String text) {
        StringBuilder result = new StringBuilder();
        for (char c : text.replaceAll("\\s+", " ").strip().toCharArray()) {
            result.append(switch (c) {
                case '#', ';', '<', '>', '$', '%' -> "#" + (int) c + ";";
                default -> String.valueOf(c);
            });
        }
        return result.toString();
    }
}
