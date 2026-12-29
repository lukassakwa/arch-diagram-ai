package com.archdiagram.chat;

import com.archdiagram.agent.ServiceExperts;
import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.change.ChangeImpact;
import com.archdiagram.change.ChangeImpact.AffectedFlow;
import com.archdiagram.change.ChangeService;
import com.archdiagram.flow.Certainty;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.OutsideCall;
import com.archdiagram.flow.StepKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Relation;
import com.archdiagram.secrets.SecretMasker;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Narzedzia agenta prowadzacego na czas jednej wiadomosci. */
final class LeadTools {

    static final String MODEL = "model";
    private static final int MAX_QUESTIONS = 8;
    private static final int MAX_FLOWS = 8;
    private static final int MAX_STEPS = 60;

    private final ArchitectureModel model;
    private final FlowService flows;
    private final ChangeService changes;
    private final Supplier<ServiceExperts> experts;
    private final FactBook facts;
    private final ChatListener listener;
    private final List<OwnerAnswer> answers = new ArrayList<>();
    private int questions;

    LeadTools(ArchitectureModel model, FlowService flows, ChangeService changes, Supplier<ServiceExperts> experts,
              FactBook facts, ChatListener listener) {
        this.model = model;
        this.flows = flows;
        this.changes = changes;
        this.experts = experts;
        this.facts = facts;
        this.listener = listener;
    }

    synchronized boolean askedAnyone() {
        return questions > 0;
    }

    synchronized List<OwnerAnswer> answers() {
        return List.copyOf(answers);
    }

    @Tool("Pyta wlasciciela jednego serwisu albo infrastruktury o to, jak jest dzis w jego kodzie. Zwraca fakty z numerami "
        + "i to, czego nie widac w kodzie.")
    public String askOwner(@P("Nazwa wlasciciela z listy \"Kogo mozna zapytac\"") String owner,
                           @P("Konkretne pytanie po polsku, zrozumiale bez znajomosci rozmowy") String question) {
        synchronized (this) {
            if (++questions > MAX_QUESTIONS) {
                return "LIMIT: w tej wiadomosci nie mozna juz pytac wlascicieli. Odpowiedz na podstawie tego, co wiesz.";
            }
        }
        listener.asking(owner, question);
        OwnerAnswer answer;
        try {
            answer = experts.get().ask(owner, question);
        } catch (RuntimeException e) {
            return "BLAD: wlasciciel " + owner + " nie odpowiedzial (" + AnalysisService.rootMessage(e)
                + "). Nie zgaduj, co by odpowiedzial.";
        }
        synchronized (this) {
            answers.add(answer);
        }
        List<String> lines = new ArrayList<>();
        answer.facts().forEach(f -> lines.add(facts.add(owner, f.text(), f.evidence(), true).line()));
        answer.notInCode().forEach(t -> {
            facts.addUnknown(owner, t);
            lines.add("Nie widac w kodzie: " + t);
        });
        answer.unproven().forEach(t -> lines.add("Bez dowodu, nie uzywaj jako faktu: " + t));
        return String.join("\n", lines);
    }

    @Tool("Mowi, kto dzis korzysta z elementu systemu i jakie przeplywy przez niego przechodza.")
    public String whoUses(@P("Nazwa elementu z modelu systemu") String element) {
        ChangeImpact impact;
        try {
            impact = changes.usersOf(element);
        } catch (IllegalArgumentException e) {
            return "BLAD: " + e.getMessage();
        }
        List<Relation> incoming = model.relations().stream().filter(r -> r.to().equals(element)).toList();
        List<String> lines = new ArrayList<>();
        lines.add("Kto korzysta z " + element + ":");
        incoming.forEach(r -> lines.add("- " + relation(facts, r)));
        lines.add("Dokad prowadzi " + element + ":");
        model.relations().stream().filter(r -> r.from().equals(element)).forEach(r -> lines.add("- " + relation(facts, r)));
        lines.add("Przeplywy przez " + element + ": " + flowList(impact, element));
        if (impact.technical()) {
            lines.add("To element techniczny: nie jest krokiem przeplywu, ale moze byc potrzebny do dzialania. Pusta lista "
                + "nie znaczy, ze mozna go bezpiecznie usunac. Posrednio zaleza od niego:");
            incoming.stream().map(Relation::from).distinct()
                .forEach(user -> lines.add("- przez " + user + ": " + flowList(changes.usersOf(user), user)));
        }
        return String.join("\n", lines);
    }

    @Tool("Pokazuje kroki jednego przeplywu przez serwisy, bazy i topiki, odczytane z kodu.")
    public String traceFlow(@P("Nazwa poczatku przeplywu z modelu systemu, np. \"school POST /grades\"") String start) {
        return withStart(start, found -> {
            listener.asking("śledzenie przepływu", found.id());
            TracedFlow flow = flows.draw(found).flow();
            List<String> lines = new ArrayList<>(List.of("Przeplyw " + found.id() + ":"));
            List<TracedStep> steps = flatten(flow.steps()).toList();
            steps.stream().limit(MAX_STEPS).forEach(s -> lines.add("- " + step(s, "")));
            if (steps.size() > MAX_STEPS) {
                lines.add("- i " + (steps.size() - MAX_STEPS) + " dalszych krokow");
            }
            flow.uncertain().stream().limit(MAX_STEPS).forEach(s -> lines.add("- niepewny " + s.id() + ": " + step(s, "nie wiadomo, czy należy do przepływu: ")));
            flow.outside().stream().filter(o -> OutsideCall.BY_ARCHITECT.equals(o.reason())).forEach(o -> lines.add(
                "- wedlug architekta nie nalezy do przeplywu: " + o.serviceId() + " " + mask(o.label())));
            flow.unrecognized().forEach(u -> lines.add("- " + u.serviceId() + " wysyla cos, ale z kodu nie wiadomo dokad: " + mask(u.label())));
            steps.stream().filter(s -> s.kind() == StepKind.HTTP).map(TracedStep::to).distinct()
                .filter(id -> !id.equals(found.serviceId()) && model.services().stream().anyMatch(s -> s.serviceId().equals(id)))
                .forEach(id -> lines.add("Kto jeszcze uzywa " + id + ", przeplywy: " + flowList(changes.usersOf(id), id)));
            List<FlowStart> own = flows.ownInsteadOf(found);
            if (!own.isEmpty()) {
                lines.add("UWAGA: to wbudowany endpoint Spring Data REST, ktory omija kod serwisu. Nie wnioskuj z niego, jak "
                    + "dziala funkcja serwisu. Wlasne metody serwisu: "
                    + own.stream().map(FlowService::summary).collect(Collectors.joining("; ")) + ". Sprawdz te, ktora ja wykonuje.");
            }
            return String.join("\n", lines);
        });
    }

    @Tool("Prosi wlasciciela o rozstrzygniecie, czy niepewny krok nalezy do przeplywu.")
    public String checkUncertain(@P("Nazwa poczatku przeplywu") String start, @P("Numer niepewnego kroku, np. n1") String stepId) {
        return withStart(start, found -> {
            DrawnFlow drawn = flows.draw(found);
            TracedStep step = drawn.flow().uncertain().stream().filter(s -> s.id().equals(stepId)).findFirst().orElse(null);
            if (step == null) {
                return "BLAD: ten przeplyw nie ma niepewnego kroku " + stepId;
            }
            listener.asking(step.from(), "czy \"" + step.label() + "\" należy do przepływu " + found.id());
            CheckAnswer answer;
            try {
                answer = flows.check(drawn, stepId).checks().get(stepId);
            } catch (RuntimeException e) {
                return "BLAD: nie udalo sie sprawdzic (" + AnalysisService.rootMessage(e) + ")";
            }
            String result = step.from() + " → " + step.to() + " " + mask(step.label()) + ": " + switch (answer.verdict()) {
                case BELONGS -> "należy do przepływu ";
                case NOT_IN_FLOW -> "nie należy do przepływu ";
                case UNDECIDABLE -> "nie da się rozstrzygnąć, czy należy do przepływu ";
            } + found.id() + (answer.reason().isEmpty() ? "" : "; " + answer.reason());
            return answer.evidence().isEmpty() ? result : facts.add(step.from(), result, answer.evidence(), true).line();
        });
    }

    private String withStart(String name, java.util.function.Function<FlowStart, String> work) {
        List<FlowStart> found = flows.find(name);
        if (found.size() == 1) {
            return work.apply(found.getFirst());
        }
        return found.isEmpty() ? "BLAD: nie ma przeplywu \"" + name + "\". Uzyj nazwy z modelu systemu."
            : "BLAD: pasuje kilka, podaj jeden: " + found.stream().map(FlowStart::id).collect(Collectors.joining("; "));
    }

    private String step(TracedStep s, String prefix) {
        String text = prefix + s.from() + " → " + s.to() + " " + s.kind() + " " + mask(s.label())
            + (s.condition() == null ? "" : ", gdy: " + mask(s.condition())) + (s.note() == null ? "" : " (" + s.note() + ")")
            + (s.certainty() == Certainty.CONFIRMED_BY_ARCHITECT ? " (należy do przepływu według architekta, a nie z kodu)" : "");
        return s.evidence() == null ? text : facts.add("przepływ", text,
            Stream.of(s.evidence(), s.callSite()).filter(e -> e != null).toList(), false).line();
    }

    static String relation(FactBook facts, Relation r) {
        String text = r.from() + " → " + r.to() + " (" + mask(r.label()) + ")";
        return r.evidence() == null ? text + ", bez dowodu" : facts.add(MODEL, text, List.of(r.evidence()), false).line();
    }

    private static String flowList(ChangeImpact impact, String element) {
        List<AffectedFlow> others = impact.flows().stream().filter(f -> !f.start().serviceId().equals(element)).toList();
        int own = impact.flows().size() - others.size();
        String ownText = own == 0 ? "" : "; wlasnych, zaczetych w " + element + ": " + own;
        if (others.isEmpty()) {
            return "zaden znany" + (own == 0 ? "" : " z innego serwisu" + ownText);
        }
        String list = Stream.of(true, false).flatMap(certain -> others.stream().filter(f -> f.certain() == certain))
            .limit(MAX_FLOWS).map(LeadTools::flowName).collect(Collectors.joining("; "));
        int more = others.size() - MAX_FLOWS;
        return others.size() + ": " + list + (more > 0 ? "; i " + more + " innych" : "") + ownText;
    }

    private static String flowName(AffectedFlow f) {
        return f.start().id() + (f.certain() ? "" : " (mozliwe)");
    }

    private static Stream<TracedStep> flatten(List<TracedStep> steps) {
        return steps.stream().flatMap(s -> Stream.concat(Stream.of(s), flatten(s.nested())));
    }

    static String mask(String text) {
        return text == null ? "" : SecretMasker.maskLine("x.java", text);
    }
}
