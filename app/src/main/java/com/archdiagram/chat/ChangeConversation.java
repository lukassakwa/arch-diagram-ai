package com.archdiagram.chat;

import com.archdiagram.agent.ServiceExperts;
import com.archdiagram.agent.ServiceExperts.OwnerAnswer;
import com.archdiagram.change.ChangeService;
import com.archdiagram.chat.Finding.Kind;
import com.archdiagram.chat.LeadAgent.Claim;
import com.archdiagram.chat.LeadAgent.LeadReply;
import com.archdiagram.chat.LeadAgent.Note;
import com.archdiagram.chat.LeadAgent.Verdict;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Jedna rozmowa z architektem, wspolna dla CLI i okna. */
public final class ChangeConversation {

    public record Objection(String claim, String explanation, List<Evidence> evidence) {
    }

    public record Turn(String message, List<Objection> objections, List<Finding> findings, String recommendation,
        List<OwnerAnswer> answers) {
    }

    private static final int MAX_TOOL_ROUNDS = 12;
    private static final int MAX_USERS = 10;
    private static final Set<Kind> ARCHITECTS_WORDS = Set.of(Kind.REQUIREMENT, Kind.DECISION);

    private final ArchitectureModel model;
    private final FlowService flows;
    private final ChangeService changes;
    private final Supplier<ServiceExperts> experts;
    private final Function<LeadTools, LeadAgent> agents;
    private final ChatListener listener;
    private final ProposalWriter proposals;

    private final FactBook facts = new FactBook();
    private final String system;
    private final List<String> architectSaid = new ArrayList<>();
    private final List<String> history = new ArrayList<>();
    private Set<String> cited = new LinkedHashSet<>();
    private Map<String, Finding> notes = new LinkedHashMap<>();
    private int lastNote;
    private final Set<String> objected = new LinkedHashSet<>();
    private final Set<String> scoped = new LinkedHashSet<>();
    private String recommendation = "";
    private Proposal proposal;
    private List<Claim> claims = List.of();

    public ChangeConversation(ArchitectureModel model, List<FlowStart> starts, FlowService flows, ChangeService changes,
                              ServiceExperts experts, ChatModel reasoningModel, ChatListener listener) {
        this(model, starts, flows, changes, () -> experts, experts.owners(), tools -> AiServices.builder(LeadAgent.class)
            .chatModel(reasoningModel).tools(tools).executeToolsConcurrently()
            .maxToolCallingRoundTrips(MAX_TOOL_ROUNDS).build(), AiServices.create(ProposalAgent.class, reasoningModel), listener);
    }

    ChangeConversation(ArchitectureModel model, List<FlowStart> starts, FlowService flows, ChangeService changes,
                       Supplier<ServiceExperts> experts, Set<String> owners, Function<LeadTools, LeadAgent> agents,
                       ProposalAgent proposalAgent, ChatListener listener) {
        this.model = model;
        this.flows = flows;
        this.changes = changes;
        this.experts = experts;
        this.agents = agents;
        this.listener = listener;
        this.proposals = new ProposalWriter(model, changes, facts, proposalAgent);
        this.system = describe(starts, owners);
    }

    public synchronized Turn say(String text) {
        String message = text.strip();
        if (message.isEmpty()) {
            throw new IllegalArgumentException("pusta wiadomość");
        }
        LeadTools tools = new LeadTools(model, flows, changes, experts, facts, listener);
        LeadAgent agent = agents.apply(tools);
        Map<String, String> scope = scope(message);
        LeadReply reply = ask(agent, message, scope, "");
        List<String> problems = problems(reply, message);
        if (history.isEmpty() && !tools.askedAnyone()) {
            problems.add("nie zapytales zadnego wlasciciela; model systemu mowi, ze polaczenie jest, ale nie mowi, po co i "
                + "kiedy jest uzywane. Zapytaj przez askOwner i dopiero odpowiedz");
        }
        if (!problems.isEmpty()) {
            reply = ask(agent, message, scope, "TWOJA POPRZEDNIA ODPOWIEDZ NA TE WIADOMOSC ZOSTALA ODRZUCONA:\n" + reply
                + "\nPopraw te problemy i zwroc cala odpowiedz jeszcze raz:\n- " + String.join("\n- ", problems));
        }
        if (clean(reply.message()).isEmpty()) {
            throw new IllegalStateException("pusta odpowiedź modelu");
        }
        return accept(message, reply, scope, tools.answers());
    }

    public synchronized Optional<String> missingForProposal() {
        List<String> open = notes.values().stream().filter(n -> n.kind() == Kind.QUESTION).map(Finding::text).toList();
        if (!open.isEmpty()) {
            return Optional.of("są otwarte pytania: " + String.join(" ", open));
        }
        return recommendation.isEmpty() ? Optional.of("nie ma jeszcze rekomendacji") : Optional.empty();
    }

    public synchronized Proposal propose() {
        missingForProposal().ifPresent(missing -> {
            throw new IllegalStateException(missing);
        });
        proposal = null;
        proposal = proposals.write(system, orNone(knownFacts()), notes, orNone(knownNotes()), recommendation);
        return proposal;
    }

    public synchronized DrawnChange approve() {
        if (proposal == null) {
            throw new IllegalStateException("nie ma propozycji do zatwierdzenia");
        }
        if (!proposal.changesAnything()) {
            throw new IllegalStateException("propozycja niczego nie zmienia, więc nie ma czego rysować");
        }
        return changes.draw(proposal.planned());
    }

    private LeadReply ask(LeadAgent agent, String message, Map<String, String> scope, String corrections) {
        LeadReply reply = agent.reply(system, orNone(knownFacts()), orNone(String.join("\n", facts.unknown())),
            orNone(knownNotes()),
            orNone(String.join("\n", objected)), orNone(recommendation),
            orNone(String.join("\n", scope.values())), orNone(String.join("\n\n", history)), message, corrections);
        if (reply == null) {
            throw new IllegalStateException("pusta odpowiedź modelu");
        }
        return reply;
    }

    private Map<String, String> scope(String message) {
        Map<String, String> scope = new LinkedHashMap<>();
        for (ServiceContract s : model.services()) {
            String id = s.serviceId();
            if (Roles.isSupport(s.role()) || scoped.contains(id)
                || !Pattern.compile("(?iu)(?<![\\p{L}\\d-])" + Pattern.quote(id) + "(?![\\p{L}\\d-])").matcher(message).find()) {
                continue;
            }
            List<String> users = changes.usersOf(id).flows().stream().filter(f -> !f.start().serviceId().equals(id))
                .map(f -> f.start().id() + (f.certain() ? "" : " (możliwe)")).toList();
            if (!users.isEmpty()) {
                scope.put(id, "Policzone z kodu: z " + id + " korzystają dziś przepływy z innych serwisów (" + users.size() + "): "
                    + String.join(", ", users.subList(0, Math.min(MAX_USERS, users.size())))
                    + (users.size() > MAX_USERS ? " i " + (users.size() - MAX_USERS) + " innych" : "") + ".");
            }
        }
        return scope;
    }

    private String knownFacts() {
        return facts.all().stream().filter(f -> f.lasting() || cited.contains(f.id())).map(FactBook.Fact::line)
            .collect(Collectors.joining("\n"));
    }

    private String knownNotes() {
        return notes.values().stream().map(ChangeConversation::line).collect(Collectors.joining("\n"));
    }

    private List<String> problems(LeadReply reply, String message) {
        List<String> problems = new ArrayList<>();
        if (clean(reply.message()).isEmpty()) {
            problems.add("message jest puste");
        }
        Stream.concat(Stream.of(reply.message(), reply.recommendation()),
                Stream.concat(orEmpty(reply.claims()).stream().map(Claim::explanation), orEmpty(reply.notes()).stream().map(Note::text)))
            .filter(Objects::nonNull).flatMap(t -> FactBook.references(t).stream()).distinct()
            .filter(id -> facts.get(id) == null).forEach(id -> problems.add("nie ma faktu " + id));
        for (Claim claim : orEmpty(reply.claims())) {
            if (claim.verdict() != Verdict.NOT_IN_CODE && known(claim.facts()).isEmpty()) {
                problems.add("zalozenie \"" + claim.claim() + "\" ma verdict " + claim.verdict()
                    + " bez numeru istniejacego faktu; zapytaj wlasciciela albo zmien na NOT_IN_CODE");
            }
            if (claim.verdict() == Verdict.CONTRADICTED && !saidByArchitect(claim.quote(), message)) {
                problems.add("sprzeciw wobec \"" + claim.claim() + "\" nie ma w quote slow architekta. Jesli tego nie powiedzial i "
                    + "nie wynika to z jego slow, usun to zalozenie; jesli wynika, przepisz fragment znak w znak");
            }
            if (claim.verdict() == Verdict.CONFIRMED && !clean(claim.otherCase()).isEmpty()) {
                problems.add("zalozenie \"" + claim.claim() + "\" ma CONFIRMED, a otherCase podaje sytuacje, w ktorej jest "
                    + "nieprawda: \"" + claim.otherCase() + "\". Jesli kod ja dopuszcza, to jest CONTRADICTED: sprzeciw sie w "
                    + "pierwszym zdaniu message. Jesli fakty ja wykluczaja, zostaw otherCase puste");
            }
        }
        List<String> contradictedWords = orEmpty(reply.claims()).stream().filter(c -> c.verdict() == Verdict.CONTRADICTED)
            .map(c -> comparable(c.quote())).filter(q -> !q.isEmpty()).toList();
        for (Note note : orEmpty(reply.notes())) {
            if (note.kind() == null || note.kind() == Kind.FACT) {
                problems.add("ustalenie \"" + note.text() + "\" nie moze miec rodzaju " + note.kind());
            } else if (note.kind() == Kind.DECISION && !clean(note.risk()).isEmpty()) {
                problems.add("DECISION \"" + note.text() + "\" ma risk. Przeczytaj jeszcze raz ostatnia wiadomosc: czy architekt "
                    + "WPROST pisze, ze zna albo akceptuje skutek? Jesli tylko powtarza prosbe, zatwierdza albo zaprzecza faktom, "
                    + "to nie jest zgoda: usun te decyzje, wpisz zalozenie do claims jako CONTRADICTED, zostaw recommendation "
                    + "puste i zapytaj o zgode na skutek. Jesli decyzja nie jest wbrew kodowi, wyczysc risk. Jesli zgoda jest "
                    + "wprost, zostaw jak jest");
            } else if (ARCHITECTS_WORDS.contains(note.kind()) && !saidByArchitect(note.quote(), message)) {
                problems.add(note.kind() + " \"" + note.text() + "\" nie ma doslownego cytatu z wiadomosci architekta; "
                    + "podaj go w quote albo uzyj ASSUMPTION");
            } else if (note.kind() == Kind.REQUIREMENT && contradictedWords.stream().anyMatch(comparable(note.quote())::contains)) {
                problems.add("REQUIREMENT \"" + note.text() + "\" zapisuje zalozenie, ktoremu sie sprzeciwiasz. Usun je albo zapisz "
                    + "sam cel architekta, z krotszym cytatem");
            }
        }
        boolean waiting = Stream.concat(
            notes.values().stream().filter(n -> n.kind() == Kind.QUESTION && !orEmpty(reply.closed()).contains(n.id())),
            orEmpty(reply.notes()).stream().filter(n -> n.kind() == Kind.QUESTION)).findAny().isPresent();
        if (waiting && !clean(reply.recommendation()).isEmpty()) {
            problems.add("jest recommendation, a pytania do architekta sa nadal otwarte; jesli odpowiedz moze zmienic "
                + "rozwiazanie, zostaw recommendation puste, a jesli nie, zamknij pytania w closed i nie zadawaj ich");
        }
        boolean contradicted = orEmpty(reply.claims()).stream().anyMatch(c -> c.verdict() == Verdict.CONTRADICTED);
        if (!contradicted && clean(reply.message()).toLowerCase(Locale.ROOT).contains("sprzeciw")) {
            problems.add("message mowi o sprzeciwie, a w claims nie ma CONTRADICTED; wpisz tam zalozenie, ktoremu kod przeczy, z faktami");
        }
        if (history.isEmpty() && orEmpty(reply.claims()).isEmpty()) {
            problems.add("claims jest puste, a to pierwsza wiadomosc; wypisz zalozenia architekta, takze niewypowiedziane, "
                + "i ocen je na podstawie faktow");
        }
        if (history.isEmpty() && !waiting && !clean(reply.recommendation()).isEmpty()) {
            problems.add("jest recommendation bez zadnego pytania do architekta. Czy na pewno nic, czego nie ma w "
                + "kodzie, nie zmienia rozwiazania? Jesli jest cos takiego, zapytaj i zostaw recommendation puste. Jesli pomysl odpada, zostaw jak jest");
        }
        if (!waiting && clean(reply.message()).contains("?")) {
            problems.add("message zawiera pytanie, ktorego nie ma w notes jako QUESTION; dopisz je albo usun z message");
        }
        if (!waiting && clean(reply.recommendation()).isEmpty() && recommendation.isEmpty()) {
            problems.add("nie ma ani pytania do architekta, ani recommendation; rozmowa stoi w miejscu");
        }
        return problems;
    }

    private Turn accept(String message, LeadReply reply, Map<String, String> scope, List<OwnerAnswer> answers) {
        proposal = null;
        claims = orEmpty(reply.claims());
        architectSaid.add(message);
        orEmpty(reply.closed()).forEach(notes::remove);
        for (Note note : orEmpty(reply.notes())) {
            String text = clean(note.text());
            if (text.isEmpty() || note.kind() == null || note.kind() == Kind.FACT || notes.values().stream()
                .anyMatch(n -> n.kind() == note.kind() && n.text().equalsIgnoreCase(facts.withPlaces(text)))) {
                continue;
            }
            Kind kind = ARCHITECTS_WORDS.contains(note.kind()) && !saidByArchitect(note.quote(), message)
                ? Kind.ASSUMPTION : note.kind();
            String id = "U" + ++lastNote;
            List<String> proofs = known(note.facts());
            cited.addAll(proofs);
            cite(text);
            notes.put(id, new Finding(id, kind, facts.withPlaces(text), evidence(proofs),
                kind == Kind.DECISION ? facts.withPlaces(clean(note.risk())) : ""));
        }
        List<Objection> objections = new ArrayList<>();
        for (Claim claim : orEmpty(reply.claims())) {
            List<String> proofs = known(claim.facts());
            cited.addAll(proofs);
            if (claim.verdict() == Verdict.CONTRADICTED && !proofs.isEmpty()) {
                Objection objection = new Objection(clean(claim.claim()), facts.withPlaces(clean(claim.explanation())), evidence(proofs));
                objections.add(objection);
                objected.add("- \"" + objection.claim() + "\": " + objection.explanation() + " [" + String.join(", ", proofs) + "]");
            }
        }
        cite(reply.message());
        String proposed = clean(reply.recommendation());
        if (!proposed.isEmpty()) {
            cite(proposed);
            recommendation = facts.withPlaces(proposed);
        }
        scoped.addAll(scope.keySet());
        String answer = String.join("\n", Stream.concat(Stream.of(facts.withPlaces(reply.message().strip())), scope.values().stream()).toList());
        history.add("Architekt: " + message);
        history.add("Ty: " + answer);
        return new Turn(answer, List.copyOf(objections), findings(), recommendation, answers);
    }

    List<Claim> claims() {
        return claims;
    }

    private List<Finding> findings() {
        return Stream.concat(
            cited.stream().map(facts::get).map(f -> new Finding(f.id(), Kind.FACT, f.source() + ": " + f.text(), f.evidence(), "")),
            notes.values().stream()).toList();
    }

    private void cite(String text) {
        cited.addAll(known(FactBook.references(text)));
    }

    private List<String> known(List<String> ids) {
        return orEmpty(ids).stream().filter(Objects::nonNull)
            .map(id -> id.strip().matches("\\d+") ? "F" + id.strip() : id).flatMap(id -> FactBook.references(id).stream())
            .filter(id -> facts.get(id) != null).distinct().toList();
    }

    private List<Evidence> evidence(List<String> ids) {
        return FactBook.withoutRepeats(ids.stream().flatMap(id -> facts.get(id).evidence().stream()));
    }

    private boolean saidByArchitect(String quote, String message) {
        String wanted = comparable(quote);
        return !wanted.isEmpty() && Stream.concat(architectSaid.stream(), Stream.of(message))
            .anyMatch(m -> comparable(m).contains(wanted));
    }

    private static String comparable(String text) {
        return clean(text).toLowerCase(Locale.ROOT).replaceAll("^[\"„”'\\s]+|[\"„”'.\\s]+$", "");
    }

    private static String line(Finding f) {
        return f.id() + " " + f.kind() + ": " + f.text() + (f.risk().isEmpty() ? "" : " Ryzyko: " + f.risk());
    }

    private String describe(List<FlowStart> starts, Set<String> owners) {
        StringBuilder text = new StringBuilder("Elementy:\n");
        for (ServiceContract s : model.services()) {
            text.append("- ").append(s.serviceId()).append(" (").append(s.role() == null ? "mikroserwis" : s.role()).append(")")
                .append(s.responsibility() == null ? "" : ": " + s.responsibility()).append('\n');
        }
        for (InfraNode n : model.infra()) {
            text.append("- ").append(n.id()).append(" (").append(n.role() == null ? "" : n.role() + ", ")
                .append(LeadTools.mask(n.technology())).append(")\n");
        }
        text.append("Polaczenia:\n");
        model.relations().forEach(r -> text.append("- ").append(LeadTools.relation(facts, r)).append('\n'));
        text.append("Poczatki przeplywow:\n");
        starts.forEach(s -> text.append("- ").append(FlowService.summary(s)).append('\n'));
        return text.append("Kogo mozna zapytac: ").append(String.join(", ", owners)).toString();
    }

    private static String orNone(String text) {
        return text.isBlank() ? "(brak)" : text;
    }

    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    private static <T> List<T> orEmpty(List<T> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).toList();
    }
}
