package com.archdiagram.agent;

import com.archdiagram.secrets.SecretMasker;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Narzedzia agenta do odczytu kodu: {@code listFiles}, {@code readFile}, {@code searchCode}. */
public final class CodeReaderTools {

    private final ReadScope scope;
    private final Path root;

    public CodeReaderTools(Path root) {
        this(ReadScope.of(root));
    }

    public CodeReaderTools(ReadScope scope) {
        this.scope = scope;
        this.root = scope.root();
    }

    @Tool("Wypisuje pliki i podkatalogi pod podana sciezka wzgledna wewnatrz przydzielonego katalogu.")
    public String listFiles(@P("Sciezka wzgledna do katalogu, np. \".\" dla korzenia") String relativePath) {
        Path dir = resolve(relativePath);
        if (dir == null) {
            return "ERROR: sciezka poza przydzielonym katalogiem: " + relativePath;
        }
        if (!Files.isDirectory(dir)) {
            return "ERROR: nie jest katalogiem: " + relativePath;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            List<String> names = entries
                .filter(scope::canList)
                .map(p -> root.relativize(p).toString().replace('\\', '/') + (Files.isDirectory(p) ? "/" : ""))
                .sorted()
                .toList();
            return names.isEmpty() ? "(pusty katalog)" : String.join("\n", names);
        } catch (IOException e) {
            return "ERROR: " + e.getMessage();
        }
    }

    @Tool("Czyta zawartosc pliku tekstowego pod podana sciezka wzgledna wewnatrz przydzielonego katalogu, "
        + "kazda linia z numerem na poczatku (\"numer: tresc\") - przy cytowaniu dowodu przepisz numer "
        + "DOKLADNIE tak, jak podany tutaj, nie licz linii samemu.")
    public String readFile(@P("Sciezka wzgledna do pliku") String relativePath) {
        Path file = resolve(relativePath);
        if (file == null) {
            return "ERROR: sciezka poza przydzielonym katalogiem: " + relativePath;
        }
        if (!scope.canRead(file) || !Files.isRegularFile(file)) {
            return "ERROR: nie jest plikiem: " + relativePath;
        }
        List<String> lines;
        try {
            lines = maskedLines(file);
        } catch (IOException e) {
            return "ERROR: " + e.getMessage();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            sb.append(i + 1).append(": ").append(lines.get(i)).append('\n');
        }
        return sb.toString();
    }

    @Tool("Szuka dokladnego fragmentu tekstu we wszystkich plikach przydzielonego katalogu, "
        + "zwraca pasujace linie jako \"sciezka:numer_linii: tresc\".")
    public String searchCode(@P("Szukany fragment (dokladny tekst, bez wyrazen regularnych)") String query) {
        List<String> matches;
        try {
            matches = scope.files().stream()
                .filter(this::isInsideRoot)
                .flatMap(p -> matchingLines(p, query))
                .limit(200)
                .toList();
        } catch (IOException e) {
            return "ERROR: " + e.getMessage();
        }
        return matches.isEmpty() ? "(brak wynikow)" : String.join("\n", matches);
    }

    private Stream<String> matchingLines(Path file, String query) {
        List<String> lines;
        try {
            lines = maskedLines(file);
        } catch (IOException | UncheckedIOException e) {
            return Stream.empty();
        }
        String relative = root.relativize(file).toString().replace('\\', '/');
        return java.util.stream.IntStream.range(0, lines.size())
            .filter(i -> lines.get(i).contains(query))
            .mapToObj(i -> relative + ":" + (i + 1) + ": " + lines.get(i).strip());
    }

    private Path resolve(String relativePath) {
        Path resolved = root.resolve(relativePath.replaceFirst("^/+", "")).normalize();
        if (!scope.canList(resolved)) {
            return null;
        }
        return !Files.exists(resolved) || isInsideRoot(resolved) ? resolved : null;
    }

    private boolean isInsideRoot(Path path) {
        try {
            return path.toRealPath().startsWith(root.toRealPath());
        } catch (IOException e) {
            return false;
        }
    }

    private static List<String> maskedLines(Path file) throws IOException {
        return SecretMasker.maskLines(file.getFileName().toString(), Files.readAllLines(file));
    }
}
