package com.archdiagram.cli;

import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.analysis.AnalysisRequest;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.analysis.ProgressListener;
import com.archdiagram.change.ChangeImpact;
import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ChangeService;
import com.archdiagram.change.ChangeSet;
import com.archdiagram.change.ElementChange;
import com.archdiagram.change.InvalidChangeException;
import com.archdiagram.change.PlannedArchitecture;
import com.archdiagram.change.SequenceAfter;
import com.archdiagram.change.PlannedArchitecture.PlannedRelation;
import com.archdiagram.chat.ChangeConversation;
import com.archdiagram.chat.ChangeConversation.Turn;
import com.archdiagram.chat.Finding;
import com.archdiagram.chat.Proposal;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.StartKind;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.ArchitectureModelJson;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.ModelDiff;
import com.archdiagram.model.ServiceContract;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

/** Polecenie {@code analyze <url-repo> --commit <sha> --out <katalog>}. */
@Command(name = "analyze", mixinStandardHelpOptions = true,
    description = "Klonuje repozytorium, uruchamia agentow i linkera, generuje model oraz diagramy HLD.")
public final class AnalyzeCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "URL repozytorium GitHub")
    String repoUrl;

    @Option(names = "--commit", description = "SHA commita do analizy (domyslnie najnowszy)")
    String commitSha;

    @Option(names = "--out", required = true, description = "Katalog wyjsciowy (klon repo + wynik)")
    Path outDir;

    @Option(names = "--no-cache", description = "Pyta agentow od nowa, nawet gdy kod sie nie zmienil")
    boolean noCache;

    @Option(names = "--expected", description = "Plik JSON z oczekiwanym modelem; wypisuje braki i nadmiar")
    Path expectedModel;

    @Option(names = "--starts", description = "Wypisuje poczatki przeplywow ze sciezka, ktora widzi uzytkownik")
    boolean listStarts;

    @Option(names = "--start", description = "Rysuje przeplyw od podanego poczatku, np. \"POST /order\" albo nazwa z --starts")
    String start;

    @Option(names = "--flow", description = "Szuka przeplywu pasujacego do pytania, np. \"jak sklada sie zamowienie\", "
        + "i rysuje go z opisami (wymaga LLM)")
    String question;

    @Option(names = "--check", split = ",", description = "Razem ze --start albo --flow: agent sprawdza niepewne "
        + "wywolania o podanych numerach, np. n1,n2 albo all (wymaga LLM)")
    List<String> checks = List.of();

    @Option(names = "--change", description = "Plik JSON z lista zmian architektury; sprawdza ja i rysuje jeden diagram "
        + "Container z zaznaczonymi zmianami oraz sekwencje po zmianie; ktorego przeplywu, mowi --start (bez LLM)")
    Path changeFile;

    @Option(names = "--ask", description = "Pytanie do wlasciciela serwisu albo infrastruktury, np. "
        + "\"order: co zawiera zdarzenie?\" (wymaga LLM)")
    List<String> asks = List.of();

    @Option(names = "--chat", description = "Po analizie zaczyna rozmowe o zmianie; kazda wiadomosc to jedna linia, "
        + "\"propozycja\" pokazuje liste zmian, \"zatwierdzam\" rysuje diagram, \"koniec\" konczy (wymaga LLM)")
    boolean chat;

    @Override
    public Integer call() {
        ProgressListener progress = (step, status, detail) -> System.out.println(
            "[" + status.name().toLowerCase(Locale.ROOT) + "] " + step + (detail.isEmpty() ? "" : ": " + detail));
        AnalysisResult result = AnalysisService.createDefault()
            .analyze(new AnalysisRequest(repoUrl, commitSha, outDir, !noCache), progress);

        ArchitectureModel model = result.model();
        System.out.println();
        System.out.println("Mikroserwisy (" + model.services().size() + "):");
        for (ServiceContract s : model.services()) {
            System.out.println("  - " + s.serviceId() + "  endpointy=" + s.exposes().size()
                + " publikuje=" + s.publishes().size() + " konsumuje=" + s.consumes().size() + " bazy=" + s.stores().size());
        }
        System.out.println("Infrastruktura (" + model.infra().size() + "):");
        for (InfraNode n : model.infra()) {
            System.out.println("  - " + n.id() + " (" + n.technology() + ")  [" + n.evidence().file() + ":" + n.evidence().line() + "]");
        }
        System.out.println("Relacje: " + model.relations().size());
        model.warnings().forEach(w -> System.out.println("  ! " + w));
        System.out.println("Zapisane pliki:");
        result.files().forEach(f -> System.out.println("  - " + f));
        if (listStarts) {
            printStarts(result.starts());
        }
        if (expectedModel != null) {
            System.out.println();
            System.out.println(ModelDiff.compare(model, ArchitectureModelJson.read(expectedModel)).format());
        }
        boolean drawn = (start == null || drawFromStart(result.flows())) & (question == null || answer(result.flows()));
        boolean planned = changeFile == null || drawChange(result.changes());
        boolean answered = true;
        for (String ask : asks) {
            answered &= ask(result, ask);
        }
        boolean talked = !chat || talk(result);
        return drawn && planned && answered && talked ? 0 : 1;
    }

    private boolean talk(AnalysisResult result) {
        System.out.println();
        ChangeConversation conversation;
        try {
            conversation = result.conversations().apply((who, question) -> System.out.println("  ... " + who + ": " + question));
        } catch (RuntimeException e) {
            System.out.println("Nie mozna zaczac rozmowy: " + AnalysisService.rootMessage(e));
            return false;
        }
        System.out.println("Opisz zmiane. Kazda wiadomosc to jedna linia. Osobne polecenia: \"propozycja\" pokazuje liste zmian, "
            + "\"zatwierdzam\" rysuje ja na diagramie, \"koniec\" konczy rozmowe.");
        Scanner input = System.console() != null ? new Scanner(System.console().reader()) : new Scanner(System.in, StandardCharsets.UTF_8);
        while (true) {
            System.out.print("\n> ");
            System.out.flush();
            String message = input.hasNextLine() ? input.nextLine().strip() : "koniec";
            if (message.equalsIgnoreCase("koniec")) {
                return true;
            }
            if (message.equalsIgnoreCase("propozycja")) {
                propose(conversation);
            } else if (message.equalsIgnoreCase("zatwierdzam")) {
                approve(conversation, result.changes());
            } else if (!message.isEmpty()) {
                try {
                    print(conversation.say(message));
                    if (conversation.missingForProposal().isEmpty()) {
                        System.out.println("\nNapisz \"propozycja\", zeby zobaczyc liste zmian, albo rozmawiaj dalej.");
                    }
                } catch (RuntimeException e) {
                    System.out.println("Nie udalo sie odpowiedziec: " + AnalysisService.rootMessage(e) + ". Wyslij wiadomosc jeszcze raz.");
                }
            }
        }
    }

    private static void propose(ChangeConversation conversation) {
        Proposal proposal;
        try {
            proposal = conversation.propose();
        } catch (InvalidChangeException e) {
            System.out.println("Nie udalo sie ulozyc listy, ktora pasuje do modelu:");
            e.problems().forEach(p -> System.out.println("  ! " + p));
            System.out.println("Sprobuj jeszcze raz albo doprecyzuj zmiane.");
            return;
        } catch (RuntimeException e) {
            System.out.println("Nie ma propozycji: " + AnalysisService.rootMessage(e));
            return;
        }
        System.out.println();
        if (!proposal.changesAnything()) {
            System.out.println("Propozycja: bez zmian w architekturze. " + proposal.noChange());
            return;
        }
        PlannedArchitecture planned = proposal.planned();
        System.out.println("Propozycja: " + planned.change().title());
        for (ElementChange e : planned.change().elements()) {
            System.out.println("  " + name(e.kind()) + e.id() + (e.role() == null ? "" : " (" + e.role() + ")")
                + (e.description() == null ? "" : ": " + e.description()));
            System.out.println("      " + e.reason() + places(e.basedOn()));
        }
        for (PlannedRelation r : planned.relations()) {
            System.out.println("  " + name(r.kind()) + r.shown().from() + " -> " + r.shown().to() + " (" + r.shown().protocol() + ", "
                + r.shown().label() + ")");
            System.out.println("      " + r.reason());
        }
        planned.warnings().forEach(w -> System.out.println("  ! " + w));
        proposal.risks().forEach(f -> System.out.println("  RYZYKO: " + f.text() + " " + f.risk()));
        System.out.println("Przeplywy do sprawdzenia:");
        proposal.impacts().forEach(AnalyzeCommand::print);
        System.out.println("\nNapisz \"zatwierdzam\", zeby narysowac diagram, albo popros o zmiany.");
    }

    private void approve(ChangeConversation conversation, ChangeService changes) {
        try {
            DrawnChange drawn = conversation.approve();
            System.out.println("Zatwierdzono: " + drawn.planned().change().title());
            changes.write(drawn, outDir.resolve("changes")).forEach(f -> System.out.println("  - " + f));
            writeSequence(changes, drawn.planned());
        } catch (RuntimeException e) {
            System.out.println("Nie narysowano diagramu: " + AnalysisService.rootMessage(e)
                + ". Liste zmian do zatwierdzenia pokazuje \"propozycja\".");
        }
    }

    private static void print(Turn turn) {
        System.out.println();
        System.out.println(turn.message());
        if (!turn.objections().isEmpty()) {
            System.out.println("\nSprzeciw:");
            turn.objections().forEach(o -> System.out.println("  ! \"" + o.claim() + "\": " + o.explanation() + places(o.evidence())));
        }
        System.out.println("\nUstalenia:");
        for (Finding.Kind kind : Finding.Kind.values()) {
            List<Finding> found = turn.findings().stream().filter(f -> f.kind() == kind).toList();
            if (!found.isEmpty()) {
                System.out.println("  " + switch (kind) {
                    case FACT -> "Fakty z kodu:";
                    case REQUIREMENT -> "Wymagania:";
                    case DECISION -> "Decyzje architekta:";
                    case ASSUMPTION -> "Zalozenia systemu:";
                    case QUESTION -> "Otwarte pytania:";
                    case GENERAL_KNOWLEDGE -> "Wiedza ogolna, nie z kodu:";
                });
                found.forEach(f -> System.out.println("    - " + f.text() + places(f.evidence())
                    + (f.risk().isEmpty() ? "" : "  RYZYKO: " + f.risk())));
            }
        }
        if (!turn.recommendation().isEmpty()) {
            System.out.println("\nRekomendacja: " + turn.recommendation());
        }
    }

    private static String places(List<Evidence> evidence) {
        return evidence.stream().map(AnalyzeCommand::place).distinct().collect(Collectors.joining());
    }

    private static boolean ask(AnalysisResult result, String ask) {
        String[] parts = ask.split(":", 2);
        System.out.println();
        if (parts.length < 2 || parts[1].isBlank()) {
            System.out.println("Podaj pytanie jako \"serwis: pytanie\".");
            return false;
        }
        OwnerAnswer answer;
        try {
            answer = result.experts().get().ask(parts[0].strip(), parts[1]);
        } catch (RuntimeException e) {
            System.out.println("Nie mozna zadac pytania: " + AnalysisService.rootMessage(e));
            return false;
        }
        System.out.println(answer.owner() + ": " + answer.question());
        answer.facts().forEach(f -> System.out.println("  - " + f.text()
            + places(f.evidence())));
        answer.notInCode().forEach(t -> System.out.println("  ? nie widac w kodzie: " + t));
        answer.unproven().forEach(t -> System.out.println("  ! bez dowodu: " + t));
        return true;
    }

    private boolean drawChange(ChangeService changes) {
        System.out.println();
        DrawnChange drawn;
        try {
            drawn = changes.draw(ChangeSet.read(changeFile));
        } catch (InvalidChangeException e) {
            System.out.println("Lista zmian nie pasuje do modelu (" + e.problems().size() + "):");
            e.problems().forEach(p -> System.out.println("  ! " + p));
            return false;
        } catch (UncheckedIOException e) {
            System.out.println("Nie mozna odczytac pliku ze zmianami: " + AnalysisService.rootMessage(e));
            return false;
        }
        System.out.println("Zmiana: " + drawn.planned().change().title());
        changes.write(drawn, outDir.resolve("changes")).forEach(f -> System.out.println("  - " + f));
        drawn.planned().warnings().forEach(w -> System.out.println("  ! " + w));
        System.out.println("Przeplywy do sprawdzenia:");
        changes.impacts(drawn.planned()).forEach(AnalyzeCommand::print);
        writeSequence(changes, drawn.planned());
        return true;
    }

    private void writeSequence(ChangeService changes, PlannedArchitecture planned) {
        List<SequenceAfter> sequences = changes.sequences(planned);
        if (sequences.isEmpty()) {
            System.out.println("Sekwencja po zmianie: zmiana nie dotyczy krokow zadnego przeplywu.");
            return;
        }
        SequenceAfter chosen = sequences.stream().filter(s -> s.start() != null && s.start().id().equals(start))
            .findFirst().orElse(sequences.getFirst());
        System.out.println("Sekwencja po zmianie: " + chosen.diagram().title());
        System.out.println("  - " + changes.write(planned, chosen, outDir.resolve("changes")));
        chosen.unsureCallers().forEach(c -> System.out.println("  ! nie wiadomo, czy nowe wywolanie z " + c + " nalezy do tego przeplywu"));
        chosen.notShown().forEach(n -> System.out.println("  ! nie ma na tej sekwencji: " + name(n.kind()) + n.subject()));
        sequences.stream().filter(s -> s != chosen).forEach(s -> System.out.println("  inna mozliwosc: "
            + (s.start() == null ? "tylko nowe kroki" : s.start().id())));
    }

    private static void print(ChangeImpact impact) {
        System.out.println("  " + name(impact.kind()) + impact.subject());
        if (impact.flows().isEmpty()) {
            System.out.println(impact.technical()
                ? "    nie jest krokiem zadnego przeplywu, ale serwisy moga tego potrzebowac do dzialania"
                : "    zaden znany przeplyw");
        }
        impact.flows().forEach(f -> System.out.println("    " + (f.certain() ? "- " : "? mozliwe: ") + f.start().id()
            + (f.step() == null ? "" : "  przez " + f.step().from() + " -> " + f.step().to() + " " + f.step().label()
                + place(f.step().evidence()))));
    }

    private static String name(ChangeKind kind) {
        return switch (kind) {
            case ADDED -> "dodane: ";
            case CHANGED -> "zmienione: ";
            case REMOVED -> "usuniete: ";
        };
    }

    private boolean drawFromStart(FlowService flows) {
        List<FlowStart> found = flows.find(start);
        System.out.println();
        if (found.isEmpty()) {
            System.out.println("Nie znaleziono poczatku \"" + start + "\". Liste wypisuje --starts.");
            return false;
        }
        if (found.size() > 1) {
            System.out.println("Do \"" + start + "\" pasuje kilka poczatkow. Podaj nazwe jednego z nich:");
            found.forEach(s -> System.out.println("  - " + s.id()));
            return false;
        }
        print(flows, flows.draw(found.getFirst()));
        return true;
    }

    private boolean answer(FlowService flows) {
        System.out.println();
        List<FlowStart> found;
        try {
            found = flows.match(question);
        } catch (RuntimeException e) {
            System.out.println("Nie mozna dopasowac pytania: " + AnalysisService.rootMessage(e));
            System.out.println("Wybierz poczatek z listy --starts i podaj go w --start.");
            return false;
        }
        if (found.isEmpty()) {
            System.out.println("Nie znaleziono przeplywu, ktory pasuje do pytania \"" + question + "\".");
            return false;
        }
        if (found.size() > 1) {
            System.out.println("Pytanie \"" + question + "\" pasuje do kilku przeplywow. Podaj jeden z nich w --flow:");
            found.forEach(s -> System.out.println("  - " + s.id()));
            return false;
        }
        print(flows, flows.drawDescribed(found.getFirst()));
        return true;
    }

    private void print(FlowService flows, FlowService.DrawnFlow traced) {
        FlowService.DrawnFlow drawn = check(flows, traced);
        TracedFlow flow = drawn.flow();
        System.out.println("Przeplyw: " + drawn.diagram().title());
        flows.write(drawn, outDir.resolve("flows")).forEach(f -> System.out.println("  - " + f));
        if (drawn.problem() != null) {
            System.out.println("  ! Bez opisow krokow: " + drawn.problem());
        }
        System.out.println("Niepewne (" + flow.uncertain().size() + "):");
        flow.uncertain().forEach(s -> System.out.println("  ? " + s.id() + "  " + s.from() + " -> " + s.to() + "  " + s.label()
            + (s.condition() == null ? "" : "  gdy: " + s.condition()) + (s.note() == null ? "" : "  (" + s.note() + ")") + place(s.evidence())));
        System.out.println("Poza przeplywem (" + flow.outside().size() + "):");
        flow.outside().forEach(o -> System.out.println("  - " + o.serviceId() + "  " + o.label() + "  <- "
            + (o.reason() != null ? "sprawdzone przez agenta" : o.startedBy() == null ? "nieuzywana metoda klienta" : o.startedBy()) + place(o.evidence())));
        if (!flow.unrecognized().isEmpty()) {
            System.out.println("Nierozpoznane (" + flow.unrecognized().size() + "):");
            flow.unrecognized().forEach(u -> System.out.println("  ! " + u.serviceId() + "  " + u.label()
                + (u.condition() == null ? "" : "  gdy: " + u.condition()) + place(u.evidence())));
        }
        if (!flow.shortened().isEmpty()) {
            System.out.println("Przeplyw jest bardzo dlugi, wiec powtorzone wywolania tych metod nie sa rozwiniete ponownie:");
            flow.shortened().forEach(m -> System.out.println("  - " + m));
        }
    }

    private FlowService.DrawnFlow check(FlowService flows, FlowService.DrawnFlow drawn) {
        List<String> ids = checks.contains("all") ? drawn.flow().uncertain().stream().map(TracedStep::id).toList() : checks;
        for (String id : ids) {
            System.out.print("Sprawdzenie " + id + ": ");
            try {
                drawn = flows.check(drawn, id);
                CheckAnswer answer = drawn.checks().get(id);
                System.out.println(switch (answer.verdict()) {
                    case BELONGS -> "potwierdzone";
                    case NOT_IN_FLOW -> "nie nalezy do przeplywu";
                    case UNDECIDABLE -> "nie da sie rozstrzygnac";
                } + (answer.reason().isEmpty() ? "" : "; " + answer.reason()));
                answer.evidence().forEach(e -> System.out.println("    " + e.snippet().strip() + place(e)));
            } catch (RuntimeException e) {
                System.out.println("nie udalo sie: " + AnalysisService.rootMessage(e));
            }
        }
        return drawn;
    }

    private static String place(Evidence evidence) {
        return "  [" + evidence.file().replaceFirst("^.*/", "") + ":" + evidence.line() + "]";
    }

    private static void printStarts(List<FlowStart> starts) {
        System.out.println();
        System.out.println("Poczatki przeplywow (" + starts.size() + "):");
        for (FlowStart s : starts) {
            String external = s.kind() != StartKind.HTTP ? ""
                : s.externalPath() == null ? "  <- niedostepny z zewnatrz" : "  <- " + s.method() + " " + s.externalPath();
            System.out.println("  - " + s.id() + external + place(s.evidence()));
        }
    }
}
