package com.archdiagram.ui;

import com.archdiagram.agent.UncertaintyChecker.CheckAnswer;
import com.archdiagram.agent.UncertaintyChecker.Verdict;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.flow.OutsideCall;
import com.archdiagram.flow.TracedFlow;
import com.archdiagram.flow.TracedStep;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/** Zakladka z jednym przeplywem: diagram, a pod nim wynik kontroli i niepewne wywolania do sprawdzenia. */
final class FlowView extends SplitPane {

    record DecisionRequest(String stepId, Boolean belongs) {
    }

    private final BiFunction<DrawnFlow, String, DrawnFlow> checker;
    private final BiFunction<DrawnFlow, DecisionRequest, DrawnFlow> decider;
    private final String checkerProblem;
    private final BiConsumer<String, List<EvidenceItem>> showEvidence;
    private final BorderPane diagram = new BorderPane();
    private final VBox results = new VBox(6);

    private DrawnFlow drawn;
    private String checkedId;
    private String lastResult;
    private boolean failed;

    FlowView(DrawnFlow drawn, BiFunction<DrawnFlow, String, DrawnFlow> checker, String checkerProblem,
             BiFunction<DrawnFlow, DecisionRequest, DrawnFlow> decider, BiConsumer<String, List<EvidenceItem>> showEvidence) {
        this.checker = checker;
        this.checkerProblem = checkerProblem;
        this.decider = decider;
        this.showEvidence = showEvidence;
        results.setPadding(new Insets(4, 12, 8, 12));
        ScrollPane scroll = new ScrollPane(results);
        scroll.setFitToWidth(true);
        setOrientation(Orientation.VERTICAL);
        getItems().addAll(diagram, scroll);
        setDividerPositions(0.74);
        show(drawn, null);
    }

    private void show(DrawnFlow changed, String changedId) {
        boolean redraw = drawn == null || !drawn.diagram().equals(changed.diagram());
        drawn = changed;
        if (redraw) {
            int focus = FlowEvidence.arrowOf(changed, changedId);
            diagram.setCenter(DiagramView.ofMermaid(changed.diagram().mermaidText(), focus,
                i -> showEvidence.accept("Wybrana strzałka", FlowEvidence.forArrow(drawn, i))));
            if (focus >= 0) {
                showEvidence.accept("Dodane wywołanie", FlowEvidence.forArrow(changed, focus));
            }
        }
        showResults();
    }

    private void showResults() {
        TracedFlow flow = drawn.flow();
        results.getChildren().setAll(text(summary(), "flow-summary"));
        if (drawn.problem() != null) {
            results.getChildren().add(text("Bez opisów kroków: " + drawn.problem(), "error"));
        }
        if (lastResult != null) {
            results.getChildren().add(text(lastResult, failed ? "error" : "check-result"));
        }
        if (!flow.uncertain().isEmpty()) {
            results.getChildren().add(text("Niepewne", "section-title"));
            if (checkerProblem != null) {
                results.getChildren().add(text("Sprawdzanie jest niedostępne: " + checkerProblem, "hint"));
            }
            results.getChildren().add(text("Jeśli znasz odpowiedź, zdecyduj sam: „Należy” dodaje wywołanie do diagramu z podpisem "
                + "„podane przez architekta”.", "hint"));
            flow.uncertain().forEach(s -> results.getChildren().add(uncertainRow(s)));
        }
        if (!drawn.decisions().isEmpty()) {
            results.getChildren().add(text("Podane przez architekta", "section-title"));
            drawn.decisions().forEach((id, d) -> {
                Button undo = new Button("Cofnij");
                undo.setId("undo-" + id);
                undo.setDisable(checkedId != null);
                undo.setOnAction(e -> decide(id, null));
                results.getChildren().add(row((d.belongs() ? "Należy do przepływu: " : "Nie należy do przepływu: ")
                    + FlowEvidence.title(drawn, d.step()), codeButton(FlowEvidence.forUncertain(drawn, d.step())), undo));
            });
        }
        if (!flow.unrecognized().isEmpty()) {
            results.getChildren().add(text("Nierozpoznane: coś jest wysyłane, ale z kodu nie wiadomo dokąd", "section-title"));
            flow.unrecognized().forEach(u -> results.getChildren().add(
                row(FlowEvidence.title(u), codeButton(FlowEvidence.forUnrecognized(u)))));
        }
        if (!flow.shortened().isEmpty()) {
            results.getChildren().add(text("Przepływ jest bardzo długi, więc powtórzone wywołania tych metod nie są rozwinięte ponownie: "
                + String.join(", ", flow.shortened()), "hint"));
        }
        if (!flow.outside().isEmpty()) {
            results.getChildren().add(text("Poza przepływem", "section-title"));
            for (OutsideCall call : flow.outside()) {
                results.getChildren().add(row(FlowEvidence.title(call), codeButton(FlowEvidence.forOutside(call))));
            }
        }
    }

    private String summary() {
        TracedFlow flow = drawn.flow();
        long confirmed = drawn.checks().values().stream().filter(c -> c.verdict() == Verdict.BELONGS).count();
        return "Strzałki na diagramie: " + drawn.diagram().messages().size() + ", każda z dowodem w kodzie (kliknij, żeby zobaczyć)."
            + (confirmed == 0 ? "" : " Potwierdzone przez agenta: " + confirmed + ".")
            + (drawn.decisions().isEmpty() ? "" : " Podane przez architekta: " + drawn.decisions().size() + ".")
            + (flow.uncertain().isEmpty() ? " Nic niepewnego." : " Niepewne: " + flow.uncertain().size() + ".")
            + (flow.unrecognized().isEmpty() ? "" : " Nierozpoznane: " + flow.unrecognized().size() + ".")
            + (flow.outside().isEmpty() ? "" : " Poza przepływem: " + flow.outside().size() + ".");
    }

    private HBox uncertainRow(TracedStep step) {
        CheckAnswer answer = drawn.checks().get(step.id());
        String title = FlowEvidence.title(drawn, step);
        Button check = new Button(step.id().equals(checkedId) ? "Sprawdzam…" : "Sprawdź dokładniej");
        check.setId("check-" + step.id());
        check.setDisable(checkerProblem != null || checkedId != null);
        check.setOnAction(e -> check(step));
        Button code = codeButton(FlowEvidence.forUncertain(drawn, step));
        Button yes = decision("Należy", "yes-", step, true);
        Button no = decision("Nie należy", "no-", step, false);
        return answer == null ? row(title, code, check, yes, no)
            : row(title + "\nSprawdzone, nie da się rozstrzygnąć: " + answer.reason(), code, yes, no);
    }

    private Button decision(String text, String idPrefix, TracedStep step, boolean belongs) {
        Button button = new Button(text);
        button.setId(idPrefix + step.id());
        button.setDisable(checkedId != null);
        button.setOnAction(e -> decide(step.id(), belongs));
        return button;
    }

    private void decide(String stepId, Boolean belongs) {
        checkedId = stepId;
        lastResult = null;
        showResults();
        DrawnFlow before = drawn;
        MainWindow.inBackground("decide", () -> {
            DrawnFlow after = decider.apply(before, new DecisionRequest(stepId, belongs));
            Platform.runLater(() -> finish(belongs == null ? "Cofnięto Twoje rozstrzygnięcie."
                : belongs ? "Dodane do diagramu jako podane przez architekta." : "Przeniesione poza przepływ jako podane przez architekta.",
                false, after));
        }, problem -> finish("Nie udało się zapisać rozstrzygnięcia: " + problem, true, before));
    }

    private void check(TracedStep step) {
        checkedId = step.id();
        lastResult = null;
        showResults();
        DrawnFlow before = drawn;
        MainWindow.inBackground("check", () -> {
            DrawnFlow after = checker.apply(before, step.id());
            Platform.runLater(() -> {
                CheckAnswer answer = after.checks().get(step.id());
                finish(switch (answer.verdict()) {
                    case BELONGS -> "Potwierdzone i dodane do diagramu: ";
                    case NOT_IN_FLOW -> "Nie należy do przepływu: ";
                    case UNDECIDABLE -> "Nie da się rozstrzygnąć: ";
                } + answer.reason(), false, after);
            });
        }, problem -> finish("Sprawdzenie nie powiodło się: " + problem, true, before));
    }

    private void finish(String result, boolean error, DrawnFlow after) {
        String changedId = checkedId;
        checkedId = null;
        lastResult = result;
        failed = error;
        show(after, changedId);
    }

    private Button codeButton(List<EvidenceItem> items) {
        Button button = new Button("Kod");
        button.setOnAction(e -> showEvidence.accept("Wybrane wywołanie", items));
        return button;
    }

    private static HBox row(String text, Button... buttons) {
        Label label = text(text, "flow-row");
        HBox.setHgrow(label, Priority.ALWAYS);
        label.setMaxWidth(Double.MAX_VALUE);
        HBox row = new HBox(8, label);
        for (Button button : buttons) {
            button.setMinWidth(USE_PREF_SIZE);
            row.getChildren().add(button);
        }
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static Label text(String text, String style) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        label.getStyleClass().add(style);
        return label;
    }
}
