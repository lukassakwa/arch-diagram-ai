package com.archdiagram.ui;

import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.change.InvalidChangeException;
import com.archdiagram.chat.ChangeConversation;
import com.archdiagram.chat.ChangeConversation.Turn;
import com.archdiagram.chat.ChatListener;
import com.archdiagram.chat.Finding;
import com.archdiagram.chat.Proposal;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.model.Evidence;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Rozmowa o zmianie obok diagramu: wiadomosci, pod nimi lista "Ustalenia", a na dole pole do pisania. */
final class ChatPane extends BorderPane {

    private final BiConsumer<String, List<EvidenceItem>> showEvidence;
    private final VBox messages = new VBox(8);
    private final VBox findings = new VBox(4);
    private final Label status = new Label();
    private final TextArea input = new TextArea();
    private final Button send = new Button("Wyślij");
    private final Button propose = new Button("Pokaż propozycję");

    private Session session;
    private Button approve;

    private static final class Session {
        private final Function<ChatListener, ChangeConversation> conversations;
        private final BiConsumer<DrawnChange, Proposal> onApproved;
        private ChangeConversation conversation;
        private boolean busy;

        Session(Function<ChatListener, ChangeConversation> conversations, BiConsumer<DrawnChange, Proposal> onApproved) {
            this.conversations = conversations;
            this.onApproved = onApproved;
        }
    }

    ChatPane(BiConsumer<String, List<EvidenceItem>> showEvidence) {
        this.showEvidence = showEvidence;
        messages.setId("chatMessages");
        messages.setPadding(new Insets(4, 8, 8, 8));
        findings.setId("findings");
        findings.setPadding(new Insets(4, 8, 8, 8));
        ScrollPane messageScroll = scroll(messages);
        messages.heightProperty().addListener((obs, old, height) -> Platform.runLater(() -> {
            if (!messages.getChildren().isEmpty()) {
                double top = messages.getChildren().getLast().getBoundsInParent().getMinY() - 4;
                double hidden = messages.getHeight() - messageScroll.getViewportBounds().getHeight();
                messageScroll.setVvalue(hidden <= 0 ? 0 : Math.min(1, top / hidden));
            }
        }));
        SplitPane parts = new SplitPane(titled("Rozmowa o zmianie", messageScroll), titled("Ustalenia", scroll(findings)));
        parts.setOrientation(Orientation.VERTICAL);
        parts.setDividerPositions(0.6);

        status.setId("chatStatus");
        status.setWrapText(true);
        status.setMinHeight(USE_PREF_SIZE);
        status.managedProperty().bind(status.visibleProperty());
        input.setId("chatInput");
        input.setWrapText(true);
        input.setPrefRowCount(3);
        input.setPromptText("Opisz, co chcesz zmienić. Enter wysyła, Shift+Enter dodaje wiersz.");
        input.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER) {
                e.consume();
                if (e.isShiftDown()) {
                    input.replaceSelection("\n");
                } else {
                    send();
                }
            }
        });
        send.setId("chatSend");
        send.setOnAction(e -> send());
        propose.setId("chatPropose");
        propose.setOnAction(e -> propose());
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox bottom = new VBox(6, status, input, new HBox(8, propose, spacer, send));
        bottom.setPadding(new Insets(6, 12, 8, 8));
        setCenter(parts);
        setBottom(bottom);
        setMinWidth(260);
        reset();
    }

    void reset() {
        session = null;
        approve = null;
        messages.getChildren().clear();
        input.clear();
        findings.getChildren().setAll(text("Tu pojawią się fakty z kodu, Twoje decyzje i otwarte pytania.", "hint"));
        status("Rozmowa będzie dostępna po analizie.", false);
        refresh();
    }

    void enable(Function<ChatListener, ChangeConversation> conversations, String problem,
                BiConsumer<DrawnChange, Proposal> onApproved) {
        if (problem != null) {
            status("Rozmowa jest niedostępna: " + problem, false);
            return;
        }
        session = new Session(conversations, onApproved);
        status("", false);
        refresh();
    }

    private void send() {
        String message = input.getText().strip();
        if (message.isEmpty() || send.isDisabled()) {
            return;
        }
        Session current = session;
        Node sent = card("Ty", "chat-architect", text(message, "chat-text"));
        messages.getChildren().add(sent);
        input.clear();
        cancelProposal();
        run(current, "Sprawdzam pomysł…", () -> conversation(current).say(message), this::show, problem -> {
            messages.getChildren().remove(sent);
            input.setText(message);
            status("Nie udało się odpowiedzieć: " + problem + ". Wyślij wiadomość jeszcze raz.", true);
        });
    }

    private ChangeConversation conversation(Session current) {
        if (current.conversation == null) {
            current.conversation = current.conversations.apply((who, question) -> Platform.runLater(() -> {
                if (current == session && current.busy) {
                    status("Pytam: " + who + " – " + question, false);
                }
            }));
        }
        return current.conversation;
    }

    private void show(Turn turn) {
        VBox card = card("System", "chat-system", text(turn.message(), "chat-text"));
        turn.objections().forEach(o -> card.getChildren().add(
            withCode("Sprzeciw: „" + o.claim() + "”. " + o.explanation(), "chat-objection", o.evidence())));
        messages.getChildren().add(card);
        showFindings(turn);
    }

    private void showFindings(Turn turn) {
        findings.getChildren().clear();
        if (!turn.recommendation().isEmpty()) {
            findings.getChildren().addAll(text("Rekomendacja", "section-title"), text(turn.recommendation(), "chat-text"));
        }
        for (Finding.Kind kind : List.of(Finding.Kind.QUESTION, Finding.Kind.REQUIREMENT, Finding.Kind.DECISION,
            Finding.Kind.ASSUMPTION, Finding.Kind.GENERAL_KNOWLEDGE, Finding.Kind.FACT)) {
            List<Finding> found = turn.findings().stream().filter(f -> f.kind() == kind).toList();
            if (found.isEmpty()) {
                continue;
            }
            findings.getChildren().add(text(switch (kind) {
                case QUESTION -> "Otwarte pytania";
                case REQUIREMENT -> "Wymagania";
                case DECISION -> "Decyzje architekta";
                case ASSUMPTION -> "Założenia systemu";
                case GENERAL_KNOWLEDGE -> "Wiedza ogólna, nie z kodu";
                case FACT -> "Fakty z kodu";
            }, "section-title"));
            for (Finding f : found) {
                findings.getChildren().add(withCode(f.text(), "chat-text", f.evidence()));
                if (!f.risk().isEmpty()) {
                    findings.getChildren().add(text("Ryzyko: " + f.risk(), "error"));
                }
            }
        }
    }

    private void propose() {
        Session current = session;
        cancelProposal();
        run(current, "Układam listę zmian…", () -> conversation(current).propose(), this::show,
            problem -> status("Nie ma propozycji: " + problem, true));
    }

    private void show(Proposal proposal) {
        if (!proposal.changesAnything()) {
            messages.getChildren().add(card("Propozycja: bez zmian w architekturze", "chat-proposal", text(proposal.noChange(), "chat-text")));
            return;
        }
        VBox card = card("Propozycja: " + proposal.planned().change().title(), "chat-proposal");
        ChangeDetails.lines(proposal.planned()).forEach(l -> {
            String[] parts = l.split("\n", 2);
            card.getChildren().addAll(text(parts[0], "chat-change"), text(parts[1], "hint"));
        });
        proposal.planned().warnings().forEach(w -> card.getChildren().add(text("Uwaga: " + w, "error")));
        proposal.risks().forEach(r -> card.getChildren().add(text("Ryzyko: " + r.risk(), "error")));
        if (!proposal.impacts().isEmpty()) {
            card.getChildren().add(text("Przepływy do sprawdzenia", "section-title"));
            proposal.impacts().forEach(i -> card.getChildren().add(text(ChangeDetails.text(i), "hint")));
        }
        approve = new Button("Zatwierdź i narysuj");
        approve.setId("chatApprove");
        approve.setOnAction(e -> approve(proposal));
        card.getChildren().add(approve);
        messages.getChildren().add(card);
    }

    private void approve(Proposal proposal) {
        Session current = session;
        run(current, "Rysuję zmianę…", () -> conversation(current).approve(), drawn -> {
            cancelProposal();
            messages.getChildren().add(text("Zatwierdzono. Diagram jest w nowej zakładce, a obok niego sekwencja po zmianie, jeśli zmiana dotyczy jakiegoś przepływu.", "check-result"));
            current.onApproved.accept(drawn, proposal);
        }, problem -> status("Nie udało się narysować zmiany: " + problem, true));
    }

    private void cancelProposal() {
        if (approve != null) {
            approve.setVisible(false);
            approve.setManaged(false);
            approve = null;
        }
    }

    private <T> void run(Session current, String busyText, Supplier<T> work, Consumer<T> done,
                         Consumer<String> failed) {
        current.busy = true;
        status(busyText, false);
        refresh();
        MainWindow.inBackground("chat", () -> {
            T result;
            String problem = null;
            try {
                result = work.get();
            } catch (InvalidChangeException e) {
                result = null;
                problem = "lista zmian nie pasuje do modelu. Spróbuj jeszcze raz albo doprecyzuj zmianę.\n" + e.getMessage();
            } catch (RuntimeException e) {
                e.printStackTrace();
                result = null;
                problem = AnalysisService.rootMessage(e);
            }
            T value = result;
            String error = problem;
            Platform.runLater(() -> {
                if (current != session) {
                    return;
                }
                current.busy = false;
                status("", false);
                if (error == null) {
                    done.accept(value);
                } else {
                    failed.accept(error);
                }
                refresh();
            });
        }, problem -> { });
    }

    private void refresh() {
        boolean off = session == null || session.busy;
        input.setDisable(off);
        send.setDisable(off);
        String missing = off || session.conversation == null ? "" : session.conversation.missingForProposal().orElse(null);
        propose.setDisable(missing != null);
        if (approve != null) {
            approve.setDisable(off);
        }
        if (missing != null && !missing.isEmpty() && !status.isVisible()) {
            status("Propozycję będzie można zobaczyć później: " + missing, false);
        }
    }

    private void status(String text, boolean error) {
        status.getStyleClass().removeAll("error", "hint");
        status.getStyleClass().add(error ? "error" : "hint");
        status.setText(text);
        status.setVisible(!text.isEmpty());
    }

    private Node withCode(String text, String style, List<Evidence> evidence) {
        Label label = text(text, style);
        if (evidence.isEmpty()) {
            return label;
        }
        Button code = new Button("Kod");
        code.setMinWidth(USE_PREF_SIZE);
        code.setOnAction(e -> showEvidence.accept("Dowody", evidence.stream()
            .map(proof -> new EvidenceItem(proof.file().replaceFirst("^.*/", "") + ":" + proof.line() + "  " + proof.snippet().strip(), proof)).toList()));
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox row = new HBox(8, label, code);
        row.setAlignment(Pos.TOP_LEFT);
        return row;
    }

    private static VBox card(String author, String style, Node... content) {
        VBox card = new VBox(4, text(author, "chat-author"));
        card.getChildren().addAll(content);
        card.getStyleClass().addAll("chat-card", style);
        return card;
    }

    private static BorderPane titled(String title, Node content) {
        BorderPane pane = new BorderPane(content);
        Label label = new Label(title);
        label.getStyleClass().add("section-title");
        BorderPane.setMargin(label, new Insets(0, 8, 0, 8));
        pane.setTop(label);
        return pane;
    }

    private static ScrollPane scroll(VBox content) {
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        return scroll;
    }

    private static Label text(String text, String style) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        label.getStyleClass().add(style);
        return label;
    }
}
