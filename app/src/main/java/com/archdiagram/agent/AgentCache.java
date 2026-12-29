package com.archdiagram.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Pamiec odpowiedzi agentow na dysku: niezmieniony serwis nie jest analizowany ponownie. */
public final class AgentCache {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path dir;

    public AgentCache(Path dir) {
        this.dir = dir;
    }

    public <T> Optional<T> read(String key, Class<T> type) {
        Path file = dir.resolve(key + ".json");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(JSON.readValue(file.toFile(), type));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public void write(String key, Object value) {
        try {
            Files.createDirectories(dir);
            JSON.writeValue(dir.resolve(key + ".json").toFile(), value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    <T> T getOrAsk(String key, Class<T> type, boolean useCache, Supplier<T> call) {
        Optional<T> known = useCache ? read(key, type) : Optional.empty();
        return known.orElseGet(() -> {
            T answer = call.get();
            if (answer == null) {
                throw new IllegalStateException("pusta odpowiedź modelu");
            }
            write(key, answer);
            return answer;
        });
    }

    public static String key(Class<?> agentType, Path toolRoot, String... inputs) {
        return key(agentType, ReadScope.of(toolRoot), inputs);
    }

    public static String key(Class<?> agentType, String modelName, String[] inputs) {
        MessageDigest digest = start(agentType, inputs);
        update(digest, modelName);
        return HexFormat.of().formatHex(digest.digest());
    }

    public static String key(Class<?> agentType, ReadScope scope, String... inputs) {
        MessageDigest digest = start(agentType, inputs);
        try {
            for (Path file : scope.files()) {
                update(digest, relative(scope.root(), file));
                update(digest, HexFormat.of().formatHex(sha256().digest(Files.readAllBytes(file))));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest start(Class<?> agentType, String[] inputs) {
        MessageDigest digest = sha256();
        prompts(agentType).forEach(p -> update(digest, p));
        for (String input : inputs) {
            update(digest, input);
        }
        return digest;
    }

    private static List<String> prompts(Class<?> agentType) {
        return Arrays.stream(agentType.getMethods())
            .sorted(Comparator.comparing(Method::getName))
            .flatMap(m -> Stream.of(
                m.isAnnotationPresent(SystemMessage.class) ? String.join("\n", m.getAnnotation(SystemMessage.class).value()) : "",
                m.isAnnotationPresent(UserMessage.class) ? String.join("\n", m.getAnnotation(UserMessage.class).value()) : ""))
            .toList();
    }

    private static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static void update(MessageDigest digest, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
        digest.update(bytes);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
