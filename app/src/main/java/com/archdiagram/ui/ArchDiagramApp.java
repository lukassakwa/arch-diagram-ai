package com.archdiagram.ui;

import com.archdiagram.analysis.AnalysisService;
import javafx.application.Application;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.stage.Screen;
import javafx.stage.Stage;

/** Uruchamia JavaFX. */
public final class ArchDiagramApp extends Application {

    public static void open() {
        launch(ArchDiagramApp.class);
    }

    @Override
    public void start(Stage stage) {
        MainWindow window = new MainWindow(AnalysisService.createDefault(), AnalysisService.appDir().resolve("analyses"));
        stage.setTitle("Diagramy architektury z GitHuba");
        Rectangle2D screen = Screen.getPrimary().getVisualBounds();
        stage.setScene(new Scene(window.root(), Math.min(1500, screen.getWidth() - 20), Math.min(880, screen.getHeight() - 50)));
        stage.show();
    }

    @Override
    public void stop() {
        System.exit(0);
    }
}
