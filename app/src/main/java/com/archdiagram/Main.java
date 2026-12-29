package com.archdiagram;

import com.archdiagram.cli.AnalyzeCommand;
import com.archdiagram.ui.ArchDiagramApp;
import picocli.CommandLine;

/** Bez argumentow otwiera okno aplikacji, z argumentami dziala jak polecenie {@code analyze}. */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        SystemTrustStore.install();
        if (args.length == 0) {
            ArchDiagramApp.open();
        } else {
            System.exit(new CommandLine(new AnalyzeCommand()).execute(args));
        }
    }
}
