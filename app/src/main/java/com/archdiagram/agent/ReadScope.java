package com.archdiagram.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** Pliki, ktore agent moze czytac. */
public record ReadScope(Path root, List<Path> allowed, List<Path> excluded) {

    public ReadScope {
        root = root.toAbsolutePath().normalize();
        allowed = allowed.stream().map(p -> p.toAbsolutePath().normalize()).distinct().toList();
        excluded = excluded.stream().map(p -> p.toAbsolutePath().normalize()).distinct().toList();
    }

    public static ReadScope of(Path root) {
        return new ReadScope(root, List.of(root), List.of());
    }

    boolean canRead(Path path) {
        return path.startsWith(root) && !isGitInternal(path)
            && allowed.stream().anyMatch(path::startsWith) && excluded.stream().noneMatch(path::startsWith);
    }

    boolean canList(Path path) {
        return canRead(path) || path.startsWith(root) && allowed.stream().anyMatch(a -> a.startsWith(path));
    }

    List<Path> files() throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(this::canRead).filter(Files::isRegularFile).sorted().toList();
        }
    }

    private boolean isGitInternal(Path path) {
        for (Path part : root.relativize(path)) {
            if (part.toString().equalsIgnoreCase(".git")) {
                return true;
            }
        }
        return false;
    }
}
