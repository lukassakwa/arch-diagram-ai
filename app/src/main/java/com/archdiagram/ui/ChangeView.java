package com.archdiagram.ui;

import com.archdiagram.chat.Proposal;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.ui.ChangeDetails.Detail;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** Zakladka z zatwierdzona zmiana: diagram, a pod nim uzasadnienie kliknietej pozycji i skutki zmiany. */
final class ChangeView extends SplitPane {

    private final BiConsumer<String, List<EvidenceItem>> showEvidence;
    private final Label title = text("Kliknij strzałkę lub element, żeby zobaczyć, dlaczego się zmienia.", "section-title");
    private final Label explanation = text("", "flow-row");

    ChangeView(DrawnChange drawn, Proposal proposal, Function<String, List<EvidenceItem>> today,
               BiConsumer<String, List<EvidenceItem>> showEvidence) {
        this.showEvidence = showEvidence;
        title.setId("changeTitle");
        explanation.setId("changeReason");
        VBox details = new VBox(6, title, explanation);
        details.setPadding(new Insets(4, 12, 8, 12));
        drawn.planned().warnings().forEach(w -> details.getChildren().add(text("Uwaga: " + w, "error")));
        proposal.risks().forEach(r -> details.getChildren().add(text("Ryzyko przyjęte przez architekta: " + r.risk(), "error")));
        if (!proposal.impacts().isEmpty()) {
            details.getChildren().add(text("Przepływy do sprawdzenia", "section-title"));
            proposal.impacts().forEach(i -> details.getChildren().add(text(ChangeDetails.text(i), "flow-row")));
        }
        ScrollPane scroll = new ScrollPane(details);
        scroll.setFitToWidth(true);
        setOrientation(Orientation.VERTICAL);
        getItems().addAll(DiagramView.ofSvg(drawn.diagram().svg(),
            i -> show(ChangeDetails.forArrow(drawn.planned(), drawn.diagram().links().get(i))),
            id -> show(ChangeDetails.forElement(drawn.planned(), id, today.apply(id)))), scroll);
        setDividerPositions(0.7);
    }

    private void show(Detail detail) {
        title.setText(detail.title());
        explanation.setText(detail.explanation());
        showEvidence.accept(detail.title(), detail.code());
    }

    private static Label text(String text, String style) {
        Label label = new Label(text);
        label.setWrapText(true);
        label.setMinHeight(USE_PREF_SIZE);
        label.getStyleClass().add(style);
        return label;
    }
}
