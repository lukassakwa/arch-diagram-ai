package com.archdiagram.ui;

import javafx.concurrent.Worker;
import javafx.scene.control.Button;
import javafx.scene.control.ToolBar;
import javafx.scene.input.ScrollEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Jeden diagram w WebView: gotowy SVG (HLD) albo tekst Mermaid (sekwencja). */
final class DiagramView extends BorderPane {

    private static final String PAGE = """
        <!DOCTYPE html><html><head><meta charset="utf-8">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'">
        <style>
          body { margin: 16px; font-family: sans-serif; background: #fff; }
          svg { max-width: 100% !important; height: auto !important; }
          [data-rel], [data-element] { cursor: pointer; }
          text[data-rel]:hover { fill: #0b57d0; }
          path.hit { stroke: transparent; stroke-width: 16px; fill: none; pointer-events: stroke; }
          .selected:not(text) { stroke: #0b57d0 !important; stroke-width: 3px !important; }
          text.selected { fill: #0b57d0 !important; font-weight: bold; }
          rect.note { fill: #fff !important; stroke: #c25700 !important; }
          .noteText, .noteText > tspan { fill: #1f1f1f !important; }
          pre { white-space: pre-wrap; color: #b3261e; }
        </style></head><body><div id="diagram">{{svg}}</div></body></html>
        """;

    private final WebView web = new WebView();
    private final Bridge bridge;
    private double currentZoom = 1;

    static DiagramView ofSvg(String svg, IntConsumer onArrow, Consumer<String> onElement) {
        return new DiagramView(svg, null, -1, onArrow, onElement);
    }

    static DiagramView ofMermaid(String mermaidText, int focus, IntConsumer onArrow) {
        return new DiagramView("", mermaidText, focus, onArrow, id -> { });
    }

    private DiagramView(String svg, String mermaidText, int focus, IntConsumer onArrow, Consumer<String> onElement) {
        bridge = new Bridge(onArrow, onElement);
        WebEngine engine = web.getEngine();
        web.setContextMenuEnabled(false);
        engine.getLoadWorker().stateProperty().addListener((obs, old, state) -> {
            if (state != Worker.State.SUCCEEDED) {
                return;
            }
            JSObject window = (JSObject) engine.executeScript("window");
            window.setMember("app", bridge);
            engine.executeScript(resource("/ui/diagram.js"));
            if (mermaidText == null) {
                engine.executeScript("prepareClicks()");
            } else {
                engine.executeScript(resource("/META-INF/resources/webjars/mermaid/11.17.2/dist/mermaid.min.js"));
                window.call("renderSequence", mermaidText, focus);
            }
        });
        engine.loadContent(PAGE.replace("{{svg}}", svg));

        web.addEventFilter(ScrollEvent.SCROLL, e -> {
            if (e.isControlDown()) {
                zoom(e.getDeltaY() > 0 ? 1.1 : 1 / 1.1);
                e.consume();
            }
        });
        Button out = new Button("−");
        out.setOnAction(e -> zoom(1 / 1.2));
        out.setAccessibleText("Pomniejsz");
        Button in = new Button("+");
        in.setOnAction(e -> zoom(1.2));
        in.setAccessibleText("Powiększ");
        Button fit = new Button("Dopasuj");
        fit.setOnAction(e -> setZoom(1));
        setTop(new ToolBar(out, in, fit));
        setCenter(web);
    }

    private void zoom(double factor) {
        setZoom(Math.max(0.3, Math.min(5, currentZoom * factor)));
    }

    private void setZoom(double zoom) {
        currentZoom = zoom;
        ((JSObject) web.getEngine().executeScript("window")).call("setDiagramZoom", zoom);
    }

    private static String resource(String path) {
        try (InputStream in = DiagramView.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Brak zasobu " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static final class Bridge {
        private final IntConsumer onArrow;
        private final Consumer<String> onElement;

        Bridge(IntConsumer onArrow, Consumer<String> onElement) {
            this.onArrow = onArrow;
            this.onElement = onElement;
        }

        public void arrow(int index) {
            onArrow.accept(index);
        }

        public void element(String id) {
            onElement.accept(id);
        }
    }
}
