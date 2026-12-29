package com.archdiagram.ui;

import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.flow.FlowStart;
import com.archdiagram.flow.StartKind;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;

/** "Znajdz flow" nad diagramami: pytanie do LLM albo wybor poczatku z listy, ktory dziala tez bez klucza API. */
final class FlowBar extends VBox {

    private final TextField question = new TextField();
    private final Button ask = new Button("Znajdź flow");
    private final ComboBox<FlowStart> starts = new ComboBox<>();
    private final Button draw = new Button("Narysuj");
    private final Label answer = new Label();
    private final FlowPane choices = new FlowPane(8, 6);
    private final BiConsumer<DrawnFlow, FlowService> onFlow;

    private FlowService flows;
    private Path flowsDir;
    private String llmProblem;

    FlowBar(BiConsumer<DrawnFlow, FlowService> onFlow) {
        super(6);
        this.onFlow = onFlow;
        question.setId("question");
        question.setPromptText("Zapytaj o funkcję, np. „znajdź mi flow składania zamówienia”");
        question.setOnAction(e -> ask());
        ask.setId("ask");
        ask.setOnAction(e -> ask());
        starts.setId("starts");
        starts.setPromptText("albo wybierz początek z listy");
        starts.setMaxWidth(Double.MAX_VALUE);
        starts.setVisibleRowCount(16);
        starts.setConverter(new StringConverter<>() {
            @Override
            public String toString(FlowStart start) {
                return start == null ? "" : name(start);
            }

            @Override
            public FlowStart fromString(String text) {
                return null;
            }
        });
        draw.setId("draw");
        draw.setOnAction(e -> draw(starts.getValue()));
        answer.setId("answer");
        answer.setWrapText(true);
        choices.setId("choices");
        HBox.setHgrow(question, Priority.ALWAYS);
        HBox.setHgrow(starts, Priority.ALWAYS);
        HBox row = new HBox(8, question, ask, starts, draw);
        row.setAlignment(Pos.CENTER_LEFT);
        ask.setMinWidth(USE_PREF_SIZE);
        draw.setMinWidth(USE_PREF_SIZE);
        question.setPrefWidth(420);
        starts.setPrefWidth(280);
        setPadding(new Insets(6, 12, 6, 8));
        getChildren().addAll(row, answer, choices);
        for (javafx.scene.Node node : List.of(answer, choices)) {
            node.managedProperty().bind(node.visibleProperty());
        }
        reset();
    }

    void reset() {
        flows = null;
        question.clear();
        starts.getItems().clear();
        starts.setValue(null);
        show("", false);
        setBusy(false);
    }

    void enable(FlowService service, List<FlowStart> list, Path flowsDir) {
        this.flows = service;
        this.flowsDir = flowsDir;
        this.llmProblem = service.llmProblem();
        starts.getItems().setAll(list);
        if (llmProblem != null) {
            show("Pytania są niedostępne: " + llmProblem + " Wybierz początek z listy, a podpisy będą techniczne.", false);
        }
        setBusy(false);
    }

    private void ask() {
        String text = question.getText().strip();
        if (flows == null || ask.isDisabled() || text.isEmpty()) {
            return;
        }
        FlowService service = flows;
        show("Szukam: " + text, false);
        setBusy(true);
        MainWindow.inBackground("flow", () -> {
            List<FlowStart> found = service.match(text);
            Platform.runLater(() -> {
                if (service == flows) {
                    showFound(text, found);
                }
            });
        }, problem -> fail(service, "Nie udało się dopasować pytania: " + problem));
    }

    private void showFound(String text, List<FlowStart> found) {
        setBusy(false);
        if (found.size() == 1) {
            draw(found.getFirst());
        } else if (found.isEmpty()) {
            show("W tym systemie nie ma funkcji, która pasuje do pytania „" + text + "”. Możesz też wybrać początek z listy.", false);
        } else {
            show("Pytanie „" + text + "” pasuje do kilku funkcji. O którą chodzi?", false);
            for (FlowStart start : found) {
                Button choice = new Button(name(start));
                choice.setMnemonicParsing(false);
                choice.setOnAction(e -> draw(start));
                choices.getChildren().add(choice);
            }
            choices.setVisible(true);
        }
    }

    private void draw(FlowStart start) {
        if (flows == null || start == null) {
            return;
        }
        FlowService service = flows;
        Path dir = flowsDir;
        boolean describe = llmProblem == null;
        show("Rysuję: " + name(start), false);
        setBusy(true);
        MainWindow.inBackground("flow", () -> {
            DrawnFlow drawn = describe ? service.drawDescribed(start) : service.draw(start);
            service.write(drawn, dir);
            Platform.runLater(() -> {
                if (service == flows) {
                    setBusy(false);
                    show("Wybrany początek: " + name(start), false);
                    onFlow.accept(drawn, service);
                }
            });
        }, problem -> fail(service, "Nie udało się narysować przepływu: " + problem));
    }

    private void fail(FlowService service, String problem) {
        if (service == flows) {
            setBusy(false);
            show(problem, true);
        }
    }

    private void show(String text, boolean error) {
        answer.getStyleClass().remove("error");
        if (error) {
            answer.getStyleClass().add("error");
        }
        answer.setText(text);
        answer.setVisible(!text.isEmpty());
        choices.getChildren().clear();
        choices.setVisible(false);
    }

    private void setBusy(boolean busy) {
        boolean off = busy || flows == null;
        question.setDisable(off || llmProblem != null);
        ask.setDisable(off || llmProblem != null);
        starts.setDisable(off);
        draw.setDisable(off);
    }

    private static String name(FlowStart start) {
        return start.kind() != StartKind.HTTP || start.externalPath() == null ? start.id()
            : start.method() + " " + start.externalPath() + "  (" + start.serviceId() + ")";
    }
}
