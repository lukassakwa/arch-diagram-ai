package com.archdiagram.scanner;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Klonowanie wskazanego commita. */
class RepoScannerCloneTest {

    private static final String REPO_URL = "https://github.com/ewolff/microservice-kafka.git";
    private static final String COMMIT = "6fd9cc6aba3109f0e9c031ce4555b1a144b7a0d0";

    @Test
    void clonesRepoAndChecksOutPinnedCommit(@TempDir Path tempDir) {
        RepoScanner scanner = new RepoScanner();
        Path repoDir = tempDir.resolve("repo");

        try {
            scanner.cloneAtCommit(REPO_URL, COMMIT, repoDir);
        } catch (RepoScanner.RepoScanException e) {
            Assumptions.abort("Brak dostepu do sieci/GitHub w tym srodowisku: " + e.getMessage());
            return;
        }

        assertTrue(Files.isRegularFile(repoDir.resolve("docker/docker-compose.yml")));
        assertTrue(Files.isRegularFile(repoDir.resolve("microservice-kafka/microservice-kafka-order/pom.xml")));
        assertTrue(Files.isRegularFile(repoDir.resolve("microservice-kafka/microservice-kafka-shipping/pom.xml")));
        assertTrue(Files.isRegularFile(repoDir.resolve("microservice-kafka/microservice-kafka-invoicing/pom.xml")));
        assertTrue(Files.isRegularFile(repoDir.resolve("docker/apache/000-default.conf")));
    }
}
