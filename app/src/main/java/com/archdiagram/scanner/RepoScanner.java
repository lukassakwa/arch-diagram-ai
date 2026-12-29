package com.archdiagram.scanner;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;

import java.io.IOException;
import java.nio.file.Path;

/** Klonuje jedno repozytorium GitHub pod wskazany commit. */
public final class RepoScanner {

    public Path cloneAtCommit(String repoUrl, String commitSha, Path targetDir) {
        try (Git git = Git.cloneRepository()
                .setURI(repoUrl)
                .setDirectory(targetDir.toFile())
                .setCloneAllBranches(false)
                .call()) {
            if (commitSha != null && !commitSha.isBlank()) {
                git.checkout().setName(commitSha).call();
            }
            return targetDir;
        } catch (GitAPIException e) {
            throw new RepoScanException("Nie udalo sie sklonowac/przelaczyc repozytorium " + repoUrl
                + (commitSha == null || commitSha.isBlank() ? "" : " na commit " + commitSha), e);
        }
    }

    public String headSha(Path repoDir) {
        try (Git git = Git.open(repoDir.toFile())) {
            return git.getRepository().resolve("HEAD").name();
        } catch (IOException e) {
            throw new RepoScanException("Nie udalo sie odczytac commita w " + repoDir, e);
        }
    }

    public static final class RepoScanException extends RuntimeException {
        public RepoScanException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
