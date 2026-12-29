package com.archdiagram.agent;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class AgentCacheTest {

    @TempDir
    Path dir;

    @Test
    void keyChangesWithFilesInputsAndAgentButNotWithGitInternals() throws IOException {
        Path code = Files.createDirectories(dir.resolve("code"));
        Files.writeString(code.resolve("A.java"), "class A {}");
        String key = AgentCache.key(OwnerAgent.class, code, "model", "order");

        Files.createDirectories(code.resolve(".git"));
        Files.writeString(code.resolve(".git/index"), "x");
        assertEquals(key, AgentCache.key(OwnerAgent.class, code, "model", "order"));
        assertNotEquals(key, AgentCache.key(OwnerAgent.class, code, "inny", "order"));
        assertNotEquals(key, AgentCache.key(InfraAgent.class, code, "model", "order"));

        Files.writeString(code.resolve("A.java"), "class A { int x; }");
        assertNotEquals(key, AgentCache.key(OwnerAgent.class, code, "model", "order"));
    }

    @Test
    void returnsSavedAnswerAndIgnoresDamagedEntry() throws IOException {
        AgentCache cache = new AgentCache(dir);
        OwnerFindings findings = new OwnerFindings("Zamówienia", List.of(), List.of("?"));

        cache.write("k", findings);
        assertEquals(Optional.of(findings), cache.read("k", OwnerFindings.class));

        Files.writeString(dir.resolve("k.json"), "{");
        assertEquals(Optional.empty(), cache.read("k", OwnerFindings.class));
        assertEquals(Optional.empty(), cache.read("brak", OwnerFindings.class));
    }
}
