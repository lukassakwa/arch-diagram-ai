package com.archdiagram.linker;

import com.archdiagram.model.Evidence;
import com.archdiagram.secrets.SecretMasker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Sprawdza dowod: plik musi istniec, a wskazana linia zawierac podany fragment. */
public final class EvidenceValidator {

    private final Path repoDir;

    public EvidenceValidator(Path repoDir) {
        this.repoDir = repoDir;
    }

    public boolean isValid(Evidence evidence) {
        if (evidence == null || evidence.file() == null || evidence.snippet() == null) {
            return false;
        }
        Path file = repoDir.resolve(evidence.file());
        if (!Files.isRegularFile(file)) {
            return false;
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file);
        } catch (IOException e) {
            return false;
        }
        int lineNo = evidence.line();
        if (lineNo < 1 || lineNo > lines.size()) {
            return false;
        }
        String line = lines.get(lineNo - 1);
        String snippet = evidence.snippet().strip();
        return line.contains(snippet) || SecretMasker.maskLine(file.getFileName().toString(), line).contains(snippet);
    }
}
