package com.archdiagram.ui;

import com.archdiagram.change.SequenceAfter;
import com.archdiagram.ui.ChangeDetails.Detail;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Zakladka z przeplywem po zatwierdzonej zmianie. */
final class SequenceAfterView extends SplitPane {

    private final BiConsumer<String, List<EvidenceItem>> showEvidence;
    private final Consumer<SequenceAfter> onShown;
    private final BorderPane diagram = new BorderPane();
    private final Label title = text("", "section-title");
    private final Label explanation = text("", "flow-row");
    private final VBox warnings = new VBox(6);

    SequenceAfterView(List<SequenceAfter> sequences, Consumer<SequenceAfter> onShown, BiConsumer<String, List<EvidenceItem>> showEvidence) {
        this.showEvidence = showEvidence;
        this.onShown = onShown;
        ComboBox<SequenceAfter> choice = new ComboBox<>(FXCollections.observableArrayList(sequences));
        choice.setId("sequenceChoice");
        choice.setConverter(new StringConverter<>() {
            @Override
            public String toString(SequenceAfter s) {
                return s == null ? "" : s.start() == null ? "Tylko nowe kroki" : s.start().id();
            }

            @Override
            public SequenceAfter fromString(String text) {
                return null;
            }
        });
        choice.valueProperty().addListener((obs, old, chosen) -> show(chosen));
        HBox top = new HBox(8, new Label("Przepływ:"), choice);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(6, 12, 6, 12));
        diagram.setTop(top);

        title.setId("sequenceTitle");
        explanation.setId("sequenceReason");
        VBox details = new VBox(6, text("Zielone: nowe. Pomarańczowe: zmienione. Czerwone z linią przerywaną: usunięte. Reszta jest już dziś w kodzie.",
            "hint"), warnings, title, explanation);
        details.setPadding(new Insets(4, 12, 8, 12));
        ScrollPane scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        setOrientation(Orientation.VERTICAL);
        getItems().addAll(diagram, scroll);
        setDividerPositions(0.76);
        choice.setValue(sequences.getFirst());
    }

    private void show(SequenceAfter sequence) {
        diagram.setCenter(DiagramView.ofMermaid(sequence.diagram().mermaidText(), -1, i -> {
            Detail detail = ChangeDetails.forStep(sequence, i);
            title.setText(detail.title());
            explanation.setText(detail.explanation());
            showEvidence.accept(detail.title(), detail.code());
        }));
        title.setText("Kliknij strzałkę, żeby zobaczyć, skąd się wzięła.");
        explanation.setText("");
        warnings.getChildren().setAll(ChangeDetails.warnings(sequence).stream().map(w -> text(w, "error")).toList());
        onShown.accept(sequence);
    }

    private static Label text(String text, String style) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        label.getStyleClass().add(style);
        return label;
    }
}
