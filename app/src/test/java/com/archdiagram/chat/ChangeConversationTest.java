package com.archdiagram.chat;

import com.archdiagram.agent.AgentCache;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.InvalidChangeException;
import com.archdiagram.chat.ChangeConversation.Turn;
import com.archdiagram.chat.Finding.Kind;
import com.archdiagram.chat.LeadAgent.Claim;
import com.archdiagram.chat.LeadAgent.LeadReply;
import com.archdiagram.chat.LeadAgent.Note;
import com.archdiagram.chat.LeadAgent.Verdict;
import com.archdiagram.chat.ProposalAgent.Draft;
import com.archdiagram.chat.ProposalAgent.ElementDraft;
import com.archdiagram.chat.ProposalAgent.RelationDraft;
import com.archdiagram.model.Evidence;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Czego kod pilnuje w rozmowie, niezaleznie od tego, co napisze model. */
class ChangeConversationTest {

    @TempDir
    static Path dir;
    private static AnalysisResult result;

    private final Deque<BiFunction<LeadTools, String, LeadReply>> replies = new ArrayDeque<>();
    private final List<String> corrections = new ArrayList<>();
    private final Deque<Draft> drafts = new ArrayDeque<>();
    private final List<String> draftCorrections = new ArrayList<>();
    private boolean asksOwners = true;
    private final List<String> states = new ArrayList<>();
    private final ChangeConversation conversation = new ChangeConversation(result.model(), result.starts(), result.flows(),
        result.changes(), () -> { throw new IllegalStateException("brak LLM"); }, Set.of("order"),
        tools -> (system, facts, unknown, findings, objected, recommendation, scope, history, message, corrected) -> {
            corrections.add(corrected);
            if (asksOwners) {
                tools.askOwner("order", "Jak jest?");
            }
            states.add(findings + "|" + recommendation + "|" + history);
            return replies.remove().apply(tools, system);
        }, (system, facts, findings, recommendation, corrected) -> {
            draftCorrections.add(corrected);
            return drafts.remove();
        }, (who, question) -> { });

    @BeforeAll
    static void analyze() {
        result = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(Path.of("src/test/resources/fixtures/microservice-kafka"),
            "kafka", dir, false, (step, status, detail) -> { });
    }

    private void reply(LeadReply... next) {
        for (LeadReply r : next) {
            replies.add((tools, system) -> r);
        }
    }

    private static LeadReply reply(String message, List<Claim> claims, Note... notes) {
        List<Claim> stated = claims.isEmpty() ? List.of(new Claim("", "z", "", Verdict.NOT_IN_CODE, "", List.of())) : claims;
        return new LeadReply(stated, List.of(notes), List.of(), message.contains("?") ? "" : "Niczego nie zmieniać.", message);
    }

    private static Note note(Kind kind, String text, String quote) {
        return new Note(kind, text, quote, "", List.of());
    }

    private static String factId(String text, String part) {
        Matcher m = Pattern.compile("(F\\d+) [^\\n]*" + Pattern.quote(part)).matcher(text);
        assertTrue(m.find(), part + " w:\n" + text);
        return m.group(1);
    }

    @Test
    void objectionAndCitedFactsShowFileAndLine() {
        BiFunction<LeadTools, String, LeadReply> answer = (tools, system) -> {
            String id = factId(system, "kafka → zookeeper");
            return reply("Kafka go potrzebuje [" + id + "].",
                List.of(new Claim("Usuńmy Zookeepera", "nikt go nie używa", "", Verdict.CONTRADICTED, "Używa go Kafka.", List.of("[" + id + "]"))));
        };
        replies.add(answer);
        replies.add(answer);
        Turn turn = conversation.say("Usuńmy Zookeepera.");

        assertEquals("Kafka go potrzebuje [docker-compose.yml:12].", turn.message());
        assertEquals(12, turn.objections().getFirst().evidence().getFirst().line());
        assertEquals(List.of(Kind.FACT), turn.findings().stream().map(Finding::kind).toList());
        assertTrue(corrections.get(1).contains("bez zadnego pytania"));
    }

    @Test
    void unprovenClaimsAndInventedQuotesAreReturnedOnceAndThenWeakened() {
        LeadReply bad = reply("Tak jest [F999].", List.of(new Claim("", "x", "", Verdict.CONTRADICTED, "bo tak", List.of("F999"))),
            note(Kind.DECISION, "Drugi topik.", "chcę drugi topik"), note(Kind.FACT, "Zmyślony fakt.", ""));
        reply(bad, bad);
        Turn turn = conversation.say("Nie wiem.");

        assertEquals(2, corrections.size());
        assertTrue(corrections.get(1).contains("nie ma faktu F999") && corrections.get(1).contains("cytatu"));
        assertEquals("Tak jest [brak dowodu].", turn.message());
        assertEquals(List.of(), turn.objections());
        assertEquals(List.of(Kind.ASSUMPTION), turn.findings().stream().map(Finding::kind).toList());
    }

    @Test
    void findingsLastUntilTheyAreClosed() {
        reply(reply("Co z fakturą?", List.of(), note(Kind.REQUIREMENT, "Powiadomić odbiorców.", "mają się dowiedzieć"),
            note(Kind.QUESTION, "Co z fakturą?", "")));
        conversation.say("Wysyłka i faktura MAJĄ się\n dowiedzieć.");
        LeadReply risky = new LeadReply(null, List.of(new Note(Kind.DECISION, "Fakturę anulujemy.", "\"Anulujemy.\"", "ryzyko", null)),
            List.of("U2", "U77"), "Dodać topik.", "Dobrze.");
        reply(risky, risky);
        Turn turn = conversation.say("anulujemy");
        assertTrue(corrections.getLast().contains("WPROST"));

        assertEquals(List.of(Kind.REQUIREMENT, Kind.DECISION), turn.findings().stream().map(Finding::kind).toList());
        assertEquals("ryzyko", turn.findings().getLast().risk());
        assertEquals("Dodać topik.", turn.recommendation());
        assertTrue(states.getLast().contains("U2 QUESTION") && states.getLast().contains("Ty: Co z fakturą?"));
    }

    @Test
    void recommendationWaitsForAnswersAndEveryQuestionIsListed() {
        LeadReply good = reply("Co z fakturą?", List.of(), note(Kind.QUESTION, "Co z fakturą?", ""));
        reply(reply("Co z fakturą?", List.of()), good);
        conversation.say("a");
        reply(new LeadReply(null, null, null, "Dodać topik.", "Dobrze."), new LeadReply(null, null, List.of("U1"), "Dodać topik.", "Dobrze."));
        Turn turn = conversation.say("b");

        assertEquals(4, corrections.size());
        assertTrue(corrections.get(1).contains("QUESTION") && corrections.get(3).contains("nadal otwarte"));
        assertEquals(List.of(), turn.findings());
    }

    @Test
    void firstAnswerNeedsAnOwnerAndRangesOfFactsAreExpanded() {
        asksOwners = false;
        reply(reply("Tak [F1-F3], [5].", List.of()), reply("Tak [F1-F3], [5].", List.of()));
        Turn turn = conversation.say("a");

        assertTrue(corrections.get(1).contains("askOwner"));
        assertEquals(List.of("F1", "F2", "F3", "F5"), turn.findings().stream().map(Finding::id).toList());
    }

    @Test
    void objectionOnlyInWordsIsReturned() {
        reply(new LeadReply(List.of(), List.of(note(Kind.QUESTION, "Co dalej?", "")), null, "", "Sprzeciwiam się. Co dalej?"),
            reply("Co dalej?", List.of(), note(Kind.QUESTION, "Co dalej?", "")));
        conversation.say("a");
        assertTrue(corrections.get(1).contains("nie ma CONTRADICTED") && corrections.get(1).contains("claims jest puste"));
    }

    @Test
    void claimsMustComeFromTheArchitectAndCannotBeTrueOnlySometimes() {
        LeadReply bad = reply("Co dalej?", List.of(
                new Claim("Kafka już działa sama", "a", "", Verdict.CONTRADICTED, "Nie.", List.of("F1")),
                new Claim("pusta odpowiedź znaczy brak danych", "b", "po awarii też jest pusta", Verdict.CONFIRMED, "Tak.", List.of("F1")),
                new Claim("pusta odpowiedź", "c", "po awarii", Verdict.CONTRADICTED, "Nie.", List.of("F1"))),
            note(Kind.REQUIREMENT, "Pusta odpowiedź znaczy brak danych.", "pusta odpowiedź znaczy brak danych"), note(Kind.QUESTION, "Co dalej?", ""));
        reply(bad, bad);
        conversation.say("Pusta odpowiedź znaczy brak danych.");

        String corrected = corrections.get(1);
        assertTrue(corrected.contains("wobec \"a\" nie ma w quote") && !corrected.contains("wobec \"c\""), corrected);
        assertTrue(corrected.contains("po awarii też jest pusta") && corrected.contains("krotszym cytatem"), corrected);
    }

    @Test
    void failedMessageLeavesTheConversationUnchanged() {
        replies.add((tools, system) -> { throw new IllegalStateException("limit"); });
        assertThrows(IllegalStateException.class, () -> conversation.say("Zmiana."));
        reply(reply("Dobrze.", List.of()), reply("Dobrze.", List.of()));
        conversation.say("Zmiana.");
        assertEquals("(brak)|(brak)|(brak)", states.getLast());
    }

    private static ElementDraft element(ChangeKind kind, String id, String role, String... basis) {
        return new ElementDraft(kind, id, role, "", "wysyła e-mail", "Klient ma dostać e-mail.", List.of(basis));
    }

    private static RelationDraft added(String from, String to, String label) {
        return new RelationDraft(ChangeKind.ADDED, from, to, "Kafka", label, "", "", "Tędy idą dane.", List.of("U1"));
    }

    private void agree() {
        LeadReply done = reply("Dobrze.", List.of(), new Note(Kind.DECISION, "Nowy serwis.", "nowy serwis", "Większy koszt.", List.of()));
        reply(done, done);
        conversation.say("Zróbmy nowy serwis.");
    }

    @Test
    void proposalWaitsForAnswersAndDiagramWaitsForApproval() {
        assertThrows(IllegalStateException.class, conversation::propose);
        reply(reply("Co z fakturą?", List.of(), note(Kind.QUESTION, "Co z fakturą?", "")));
        conversation.say("a");
        assertTrue(conversation.missingForProposal().orElseThrow().contains("Co z fakturą?"));
        assertThrows(IllegalStateException.class, conversation::propose);
        assertThrows(IllegalStateException.class, conversation::approve);
        assertEquals(List.of(), draftCorrections);
    }

    @Test
    void approvedProposalIsDrawnAndANewMessageCancelsIt() {
        agree();
        drafts.add(new Draft("E-mail", List.of(element(ChangeKind.ADDED, "notification", "", "U1", "F1")),
            List.of(added("kafka", "notification", "topik order")), ""));
        Proposal proposal = conversation.propose();

        assertEquals("Klient ma dostać e-mail. Decyzja architekta: Nowy serwis. Ryzyko: Większy koszt.",
            proposal.planned().change().elements().getFirst().reason());
        assertFalse(proposal.planned().change().elements().getFirst().basedOn().isEmpty());
        assertEquals(1, proposal.risks().size());
        assertEquals(List.of(), proposal.planned().warnings());
        assertTrue(conversation.approve().diagram().svg().contains("data-element=\"notification\""));

        reply(reply("Dobrze.", List.of()));
        conversation.say("Jeszcze jedno.");
        assertThrows(IllegalStateException.class, conversation::approve);
    }

    @Test
    void problemsReturnToTheAgentUntilTheListIsComplete() {
        agree();
        List<RelationDraft> topic = List.of(added("order", "kafka", "topik usunięte"), added("kafka", "shipping", "topik usunięte"));
        drafts.add(new Draft("Usuwanie", List.of(element(ChangeKind.CHANGED, "orders", "", "U9"), element(ChangeKind.CHANGED, "order", "")), topic, ""));
        drafts.add(new Draft("Usuwanie", List.of(element(ChangeKind.CHANGED, "order", "", "U1")), topic, ""));
        drafts.add(new Draft("Usuwanie", List.of(element(ChangeKind.CHANGED, "order", "", "U1"), element(ChangeKind.CHANGED, "shipping", "", "U1")), topic, ""));
        assertEquals(2, conversation.propose().planned().elements().size());

        assertEquals(3, draftCorrections.size());
        for (String problem : List.of("\"orders\" nie istnieje", "U9", "puste basis")) {
            assertTrue(draftCorrections.get(1).contains(problem), draftCorrections.get(1));
        }
        assertTrue(draftCorrections.get(2).contains("zmienia się też serwis \"shipping\"")
            && !draftCorrections.get(2).contains("też serwis \"order\""), draftCorrections.get(2));
    }

    @Test
    void topicIsLabelledLikeInTheModel() {
        agree();
        drafts.add(new Draft("E-mail", List.of(element(ChangeKind.ADDED, "notification", "", "U1")),
            List.of(added("kafka", "notification", "order")), ""));
        assertEquals(List.of(), conversation.propose().planned().warnings());
    }

    @Test
    void sameLineQuotedTwiceIsOneProof() {
        Evidence line = new Evidence("A.java", 3, "    save(x);");
        assertEquals(List.of(line, new Evidence("A.java", 4, "save(x);")), FactBook.withoutRepeats(
            Stream.of(line, new Evidence("A.java", 3, "save(x);"), new Evidence("A.java", 4, "save(x);"))));
    }

    @Test
    void removedServiceNeedsAChangeInWhoeverUsesIt() {
        agree();
        Draft bad = new Draft("Bez kafki", List.of(element(ChangeKind.REMOVED, "kafka", "", "U1")), List.of(), "");
        drafts.addAll(List.of(bad, bad, bad));
        InvalidChangeException e = assertThrows(InvalidChangeException.class, conversation::propose);

        assertEquals(3, e.problems().size(), e.getMessage());
        assertThrows(IllegalStateException.class, conversation::approve);
    }

    @Test
    void decisionToChangeNothingEndsWithoutADiagram() {
        agree();
        drafts.add(new Draft("", List.of(), List.of(), "Kafka potrzebuje Zookeepera."));
        Proposal proposal = conversation.propose();

        assertFalse(proposal.changesAnything());
        assertEquals("Kafka potrzebuje Zookeepera.", proposal.noChange());
        assertThrows(IllegalStateException.class, conversation::approve);
    }

    @Test
    void toolsWarnAboutTechnicalElementsAndNumberEveryStep() {
        List<String> out = new ArrayList<>();
        replies.add((tools, system) -> {
            out.add(tools.whoUses("zookeeper"));
            out.add(tools.whoUses("nic"));
            out.add(tools.traceFlow("order POST /"));
            out.add(tools.traceFlow("nic"));
            out.add(tools.askOwner("order", "Co wysyłasz?"));
            assertTrue(tools.askOwner("order", "q").startsWith("BLAD"));
            for (int i = 0; i < 5; i++) {
                tools.askOwner("order", "q");
            }
            assertTrue(tools.askOwner("order", "q").startsWith("LIMIT"));
            return reply("Dobrze.", List.of());
        });
        reply(reply("Dobrze.", List.of()));
        conversation.say("Sprawdź.");

        assertTrue(out.get(0).contains("kafka → zookeeper") && out.get(0).contains("- przez kafka: ") && out.get(0).contains("order POST /"), out.get(0));
        assertTrue(out.get(1).startsWith("BLAD") && out.get(3).startsWith("BLAD"));
        assertFalse(factId(out.get(2), "order → kafka PUBLISH order").isEmpty());
        assertTrue(out.get(4).contains("brak LLM"));
    }

    @Test
    void tracedFlowListsOtherFlowsOfTheCalledService() {
        AnalysisResult ewolff = new AnalysisService(() -> {
            throw new IllegalStateException("bez LLM");
        }, new AgentCache(dir.resolve("cache"))).analyzeRepository(Path.of("src/test/resources/fixtures/ewolff-microservice"),
            "ewolff", dir, false, (step, status, detail) -> { });
        String traced = new LeadTools(ewolff.model(), ewolff.flows(), ewolff.changes(), () -> null, new FactBook(),
            (who, question) -> { }).traceFlow("order POST /");
        String users = traced.lines().filter(l -> l.startsWith("Kto jeszcze uzywa customer")).findFirst().orElse(traced);
        assertTrue(users.contains("order GET /") && users.contains("order DELETE /{id}"), users);

        List<String> scopes = new ArrayList<>();
        ChangeConversation talk = new ChangeConversation(ewolff.model(), ewolff.starts(), ewolff.flows(), ewolff.changes(),
            () -> null, Set.of("order"), tools -> (system, facts, unknown, findings, objected, recommendation, scope, history,
                message, corrected) -> {
                    scopes.add(scope);
                    return reply("Dobrze.", List.of());
                }, null, (who, question) -> { });
        String first = talk.say("Usuńmy serwis customer.").message();
        assertTrue(first.startsWith("Dobrze.\nPoliczone z kodu: z customer") && first.contains("order GET /,"), first);
        assertTrue(scopes.getFirst().contains("order GET /,"));
        assertEquals("Dobrze.", talk.say("customer-x, a potem Customer").message());
    }

    @Test
    void builtInEndpointPointsToTheOwnMethodsOfTheService() {
        List<String> out = new ArrayList<>();
        replies.add((tools, system) -> {
            out.add(system);
            out.add(tools.traceFlow("order POST /order"));
            out.add(tools.traceFlow("order POST /"));
            return reply("Dobrze.", List.of());
        });
        reply(reply("Dobrze.", List.of()));
        conversation.say("Sprawdź.");

        assertTrue(out.get(0).lines().anyMatch(l -> l.startsWith("- order POST /order |") && l.contains("wbudowany endpoint")), out.get(0));
        assertTrue(out.get(0).lines().anyMatch(l -> l.startsWith("- order POST / |") && l.contains("metoda: ")), out.get(0));
        assertTrue(out.get(1).contains("UWAGA") && out.get(1).contains("order POST / |"), out.get(1));
        assertFalse(out.get(2).contains("UWAGA"), out.get(2));
    }
}
