package com.archdiagram.ui;

import com.archdiagram.analysis.AnalysisRequest;
import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.analysis.AnalysisService;
import com.archdiagram.analysis.ProgressListener;
import com.archdiagram.analysis.ProgressListener.Status;
import com.archdiagram.change.SequenceAfter;
import com.archdiagram.chat.Proposal;
import com.archdiagram.diagram.ChangeDiagramGenerator.DrawnChange;
import com.archdiagram.diagram.HldDiagram;
import com.archdiagram.diagram.HldSvgRenderer;
import com.archdiagram.diagram.StructurizrDiagramGenerator;
import com.archdiagram.flow.FlowService;
import com.archdiagram.flow.FlowService.DrawnFlow;
import com.archdiagram.model.Evidence;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** Glowne okno aplikacji. */
final class MainWindow {

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final Map<String, String> VIEW_TITLES = Map.of(
        StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY, "Context",
        StructurizrDiagramGenerator.CONTAINER_VIEW_KEY, "Container",
        StructurizrDiagramGenerator.DEPLOYMENT_VIEW_KEY, "Deployment");
    private static final List<String> VIEW_ORDER = List.of(StructurizrDiagramGenerator.SYSTEM_CONTEXT_VIEW_KEY,
        StructurizrDiagramGenerator.CONTAINER_VIEW_KEY, StructurizrDiagramGenerator.DEPLOYMENT_VIEW_KEY);

    private record Step(String name, Status status, String detail) {
    }

    private final AnalysisService service;
    private final Path analysesDir;

    private final TextField urlField = new TextField();
    private final TextField commitField = new TextField();
    private final CheckBox freshBox = new CheckBox("Zapytaj agentów od nowa");
    private final Button analyzeButton = new Button("Analizuj");
    private final Label message = new Label("Wklej link do publicznego repozytorium GitHub i kliknij Analizuj.");
    private final ListView<Step> steps = new ListView<>();
    private final ListView<String> warnings = new ListView<>();
    private final FlowBar flowBar = new FlowBar(this::openFlow);
    private final TabPane diagrams = new TabPane();
    private final ChatPane chat = new ChatPane(this::showEvidence);
    private final Label evidenceTitle = new Label("Połączenia");
    private final Button allRelationsButton = new Button("Wszystkie połączenia");
    private final ListView<EvidenceItem> evidence = new ListView<>();
    private final Label sourceTitle = new Label("Kod");
    private final ListView<String> source = new ListView<>();
    private final BorderPane root = new BorderPane();

    private Path repoDir;
    private int evidenceLine;

    MainWindow(AnalysisService service, Path analysesDir) {
        this.service = service;
        this.analysesDir = analysesDir;
        build();
    }

    Parent root() {
        return root;
    }

    private void build() {
        urlField.setId("url");
        urlField.setPromptText("https://github.com/właściciel/repozytorium");
        commitField.setId("commit");
        commitField.setPromptText("commit (domyślnie najnowszy)");
        commitField.setPrefColumnCount(20);
        freshBox.setTooltip(new Tooltip("Bez tej opcji odpowiedzi dla niezmienionego kodu są brane z pamięci na dysku."));
        analyzeButton.setId("analyze");
        analyzeButton.setDefaultButton(true);
        analyzeButton.setOnAction(e -> start());
        HBox.setHgrow(urlField, Priority.ALWAYS);
        HBox form = new HBox(8, urlField, commitField, freshBox, analyzeButton);
        form.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        message.setId("message");
        message.setWrapText(true);
        VBox top = new VBox(8, form, message);
        top.setPadding(new Insets(12));

        steps.setId("steps");
        steps.setPlaceholder(new Label("Tu pojawi się postęp analizy."));
        steps.setCellFactory(list -> new StepCell());
        warnings.setPlaceholder(new Label("Brak ostrzeżeń."));
        warnings.setCellFactory(list -> new WrappingCell());
        VBox left = new VBox(4, title("Postęp"), steps, title("Ostrzeżenia"), warnings);
        left.setPadding(new Insets(0, 8, 8, 12));
        VBox.setVgrow(steps, Priority.ALWAYS);
        VBox.setVgrow(warnings, Priority.ALWAYS);

        diagrams.setId("diagrams");
        diagrams.setTabClosingPolicy(TabPane.TabClosingPolicy.ALL_TABS);
        BorderPane diagramArea = new BorderPane(diagrams);
        diagramArea.setTop(flowBar);

        SplitPane center = new SplitPane(diagramArea, buildEvidencePane());
        center.setOrientation(Orientation.VERTICAL);
        center.setDividerPositions(0.74);
        SplitPane main = new SplitPane(left, center, chat);
        main.setDividerPositions(0.16, 0.7);
        SplitPane.setResizableWithParent(left, false);
        SplitPane.setResizableWithParent(chat, false);
        root.setTop(top);
        root.setCenter(main);
        root.getStylesheets().add(MainWindow.class.getResource("/ui/app.css").toExternalForm());
    }

    private SplitPane buildEvidencePane() {
        evidenceTitle.getStyleClass().add("section-title");
        evidence.setId("evidence");
        evidence.setPlaceholder(new Label("Kliknij połączenie lub element na diagramie."));
        evidence.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(EvidenceItem item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item.title());
            }
        });
        evidence.getSelectionModel().selectedItemProperty().addListener((obs, old, item) -> showSource(item));
        allRelationsButton.setVisible(false);
        allRelationsButton.setMinWidth(Button.USE_PREF_SIZE);
        HBox spacer = new HBox();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        VBox items = new VBox(4, new HBox(8, evidenceTitle, spacer, allRelationsButton), evidence);
        items.setPadding(new Insets(4, 8, 8, 8));
        VBox.setVgrow(evidence, Priority.ALWAYS);

        sourceTitle.getStyleClass().add("section-title");
        sourceTitle.setId("sourceTitle");
        source.setId("source");
        source.getStyleClass().add("code-list");
        source.setPlaceholder(new Label("Tu pojawi się kod, z którego wynika wybrane połączenie."));
        source.setCellFactory(list -> new ListCell<>() {
            @Override
            protected void updateItem(String line, boolean empty) {
                super.updateItem(line, empty);
                getStyleClass().remove("evidence-line");
                setText(empty ? null : "%4d  %s".formatted(getIndex() + 1, line.replace("\t", "    ")));
                if (!empty && getIndex() + 1 == evidenceLine) {
                    getStyleClass().add("evidence-line");
                }
            }
        });
        VBox code = new VBox(4, sourceTitle, source);
        code.setPadding(new Insets(4, 12, 8, 8));
        VBox.setVgrow(source, Priority.ALWAYS);

        SplitPane pane = new SplitPane(items, code);
        pane.setDividerPositions(0.38);
        return pane;
    }

    private static Label title(String text) {
        Label label = new Label(text);
        label.getStyleClass().add("section-title");
        return label;
    }

    private void start() {
        Optional<GitHubUrl> url = GitHubUrl.parse(urlField.getText());
        if (url.isEmpty()) {
            showError("To nie wygląda na link do repozytorium GitHub. Przykład: https://github.com/ewolff/microservice-kafka");
            return;
        }
        String typedCommit = commitField.getText().strip();
        String commit = typedCommit.isEmpty() ? url.get().commit() : typedCommit;
        Path outDir = analysesDir.resolve(url.get().owner() + "-" + url.get().repo() + "-" + LocalDateTime.now().format(TIMESTAMP));
        AnalysisRequest request = new AnalysisRequest(url.get().cloneUrl(), commit, outDir, !freshBox.isSelected());

        clearResults();
        analyzeButton.setDisable(true);
        showInfo("Analizuję " + url.get().owner() + "/" + url.get().repo() + "…");
        ProgressListener progress = (name, status, detail) ->
            Platform.runLater(() -> updateStep(new Step(name, status, detail)));
        inBackground("analysis", () -> {
            AnalysisResult result = service.analyze(request, progress);
            progress.update("Rysowanie", Status.RUNNING, "");
            List<HldDiagram> hld = new HldSvgRenderer().render(result.workspace(), result.model());
            progress.update("Rysowanie", Status.DONE, "");
            Platform.runLater(() -> {
                analyzeButton.setDisable(false);
                showResult(result, hld);
            });
        }, problem -> {
            analyzeButton.setDisable(false);
            showError("Analiza nie powiodła się: " + problem);
        });
    }

    static void inBackground(String name, Runnable work, Consumer<String> onError) {
        Thread worker = new Thread(() -> {
            try {
                work.run();
            } catch (Exception | LinkageError e) {
                e.printStackTrace();
                Platform.runLater(() -> onError.accept(AnalysisService.rootMessage(e)));
            }
        }, name);
        worker.setDaemon(true);
        worker.start();
    }

    private void clearResults() {
        repoDir = null;
        evidence.setPlaceholder(new Label("Kliknij połączenie lub element na diagramie."));
        steps.getItems().clear();
        warnings.getItems().clear();
        diagrams.getTabs().clear();
        flowBar.reset();
        chat.reset();
        evidence.getItems().clear();
        allRelationsButton.setVisible(false);
        showSource(null);
    }

    private void updateStep(Step step) {
        for (int i = 0; i < steps.getItems().size(); i++) {
            if (steps.getItems().get(i).name().equals(step.name())) {
                steps.getItems().set(i, step);
                return;
            }
        }
        steps.getItems().add(step);
    }

    private void showResult(AnalysisResult result, List<HldDiagram> hld) {
        repoDir = result.repoDir();
        EvidenceIndex index = new EvidenceIndex(result);
        warnings.getItems().setAll(result.model().warnings());

        hld.stream().sorted(Comparator.comparingInt(d -> VIEW_ORDER.indexOf(d.key()))).forEach(d ->
            addTab(VIEW_TITLES.getOrDefault(d.key(), d.key()), DiagramView.ofSvg(d.svg(),
                i -> showEvidence("Wybrane połączenie", index.forLink(d.links().get(i))),
                id -> showEvidence("Element " + id, index.forElement(id)))));
        diagrams.getSelectionModel().select(Math.min(1, diagrams.getTabs().size() - 1));

        flowBar.enable(result.flows(), result.starts(), flowsDir(result.repoDir()));
        chat.enable(result.conversations(), result.flows().llmProblem(), (drawn, proposal) -> openChange(drawn, proposal, result, index));
        allRelationsButton.setVisible(true);
        allRelationsButton.setOnAction(e -> listRelations(index));
        listRelations(index);
        showInfo(result.model().system() + ". Kliknij połączenie lub element, żeby zobaczyć kod. Pliki: "
            + result.repoDir().getParent());
    }

    private static Path flowsDir(Path repoDir) {
        return repoDir.resolveSibling("flows");
    }

    private void openFlow(DrawnFlow drawn, FlowService flows) {
        Path dir = flowsDir(repoDir);
        FlowView view = new FlowView(drawn, (current, stepId) -> {
            DrawnFlow checked = flows.check(current, stepId);
            flows.write(checked, dir);
            return checked;
        }, flows.llmProblem(), (current, decision) -> {
            DrawnFlow decided = flows.decide(current, decision.stepId(), decision.belongs());
            flows.write(decided, dir);
            return decided;
        }, this::showEvidence);
        Tab tab = addTab("Flow: " + drawn.diagram().title(), view);
        tab.setClosable(true);
        diagrams.getSelectionModel().select(tab);
    }

    private void openChange(DrawnChange drawn, Proposal proposal, AnalysisResult result, EvidenceIndex index) {
        Tab tab = addTab("Zmiana: " + drawn.planned().change().title(),
            new ChangeView(drawn, proposal, index::forElement, this::showEvidence));
        tab.setClosable(true);
        diagrams.getSelectionModel().select(tab);
        Path dir = result.repoDir().resolveSibling("changes");
        inBackground("save", () -> result.changes().write(drawn, dir), problem -> showError("Nie udało się zapisać zmiany: " + problem));
        inBackground("sequence", () -> {
            List<SequenceAfter> sequences = result.changes().sequences(drawn.planned());
            Platform.runLater(() -> openSequences(sequences, drawn, result, dir));
        }, problem -> showError("Nie udało się narysować sekwencji po zmianie: " + problem));
    }

    private void openSequences(List<SequenceAfter> sequences, DrawnChange drawn, AnalysisResult result, Path dir) {
        if (sequences.isEmpty() || !result.repoDir().equals(repoDir)) {
            return;
        }
        Tab tab = addTab("Sekwencja po zmianie: " + drawn.planned().change().title(), new SequenceAfterView(sequences,
            chosen -> inBackground("save", () -> result.changes().write(drawn.planned(), chosen, dir),
                problem -> showError("Nie udało się zapisać sekwencji: " + problem)), this::showEvidence));
        tab.setClosable(true);
    }

    private Tab addTab(String title, Node view) {
        Tab tab = new Tab(title.length() > 48 ? title.substring(0, 47) + "…" : title, view);
        tab.setTooltip(new Tooltip(title));
        tab.setClosable(false);
        diagrams.getTabs().add(tab);
        return tab;
    }

    private void listRelations(EvidenceIndex index) {
        evidenceTitle.setText("Połączenia");
        evidence.getItems().setAll(index.allRelations());
        evidence.getSelectionModel().clearSelection();
        showSource(null);
    }

    private void showEvidence(String title, List<EvidenceItem> items) {
        evidenceTitle.setText(title);
        evidence.getSelectionModel().clearSelection();
        evidence.setPlaceholder(new Label("Tej pozycji nie ma jeszcze w kodzie."));
        evidence.getItems().setAll(items);
        showSource(null);
        evidence.getSelectionModel().selectFirst();
    }

    private void showSource(EvidenceItem item) {
        if (item == null || item.evidence() == null || repoDir == null) {
            sourceTitle.setText("Kod");
            source.getItems().clear();
            return;
        }
        Evidence e = item.evidence();
        sourceTitle.setText(e.file() + ":" + e.line());
        evidenceLine = e.line();
        try {
            source.getItems().setAll(SourceFile.read(repoDir, e.file()));
            source.scrollTo(Math.max(0, e.line() - 5));
        } catch (IOException ex) {
            source.getItems().clear();
            sourceTitle.setText("Nie udało się odczytać " + e.file());
        }
    }

    private void showInfo(String text) {
        message.getStyleClass().remove("error");
        message.setText(text);
    }

    private void showError(String text) {
        message.getStyleClass().remove("error");
        message.getStyleClass().add("error");
        message.setText(text);
    }

    private static class WrappingCell extends ListCell<String> {
        WrappingCell() {
            setWrapText(true);
            setPrefWidth(0);
        }

        @Override
        protected void updateItem(String item, boolean empty) {
            super.updateItem(item, empty);
            setText(empty ? null : item);
        }
    }

    private static final class StepCell extends ListCell<Step> {
        StepCell() {
            setWrapText(true);
            setPrefWidth(0);
        }

        @Override
        protected void updateItem(Step step, boolean empty) {
            super.updateItem(step, empty);
            getStyleClass().removeIf(c -> c.startsWith("status-"));
            if (empty) {
                setText(null);
                return;
            }
            String state = switch (step.status()) {
                case RUNNING -> "… w toku";
                case DONE -> "✓ gotowe";
                case SKIPPED -> "– pominięto";
                case FAILED -> "✗ błąd";
            };
            setText(step.name() + "\n" + state + (step.detail().isEmpty() ? "" : " (" + step.detail() + ")"));
            getStyleClass().add("status-" + step.status().name().toLowerCase(java.util.Locale.ROOT));
        }
    }
}
