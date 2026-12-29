package com.archdiagram.parser.properties;

import com.archdiagram.model.Evidence;
import com.archdiagram.parser.compose.EnvVar;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Konfiguracja jednego serwisu z aktywnymi profilami i zmiennymi z docker-compose. */
public final class SpringConfig {

    public static final SpringConfig EMPTY = new SpringConfig(Map.of(), List.of(), List.of());

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^${}:]+)(?::([^${}]*))?}");
    private static final Pattern FILE_NAME = Pattern.compile("(bootstrap|application)(?:-(.+))?\\.(properties|ya?ml)");
    private static final Pattern PROPERTY_LINE = Pattern.compile("([^=:\\s]+)\\s*[=:]\\s*(.*)");

    private final Map<String, ConfigProperty> byKey;
    private final List<EnvVar> environment;
    private final List<String> problems;

    private SpringConfig(Map<String, ConfigProperty> byKey, List<EnvVar> environment, List<String> problems) {
        this.byKey = byKey;
        this.environment = environment;
        this.problems = problems;
    }

    public static SpringConfig load(Path repoRoot, Path moduleDir, List<EnvVar> environment) {
        Set<String> profiles = new LinkedHashSet<>(Set.of("docker"));
        environment.stream().filter(e -> e.key().equalsIgnoreCase("SPRING_PROFILES_ACTIVE"))
            .forEach(e -> Arrays.stream(e.value().split(",")).map(String::strip).forEach(profiles::add));

        Map<String, ConfigProperty> byKey = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (Path file : configFiles(moduleDir, profiles)) {
            String label = repoRoot.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize())
                .toString().replace('\\', '/');
            try {
                List<String> lines = Files.readAllLines(file);
                for (List<ConfigProperty> document : file.toString().endsWith(".properties")
                        ? propertiesDocuments(lines, label) : yamlDocuments(lines, label)) {
                    if (isActive(document, profiles)) {
                        overrideWith(byKey, document);
                    }
                }
            } catch (IOException | YAMLException e) {
                problems.add("Nie udalo sie odczytac konfiguracji " + label + ".");
            }
        }
        return new SpringConfig(byKey, environment, problems);
    }

    private static void overrideWith(Map<String, ConfigProperty> byKey, List<ConfigProperty> document) {
        document.stream().map(p -> canonical(p.key())).filter(k -> k.contains("["))
            .map(k -> k.substring(0, k.indexOf('[') + 1)).distinct()
            .forEach(list -> byKey.keySet().removeIf(k -> k.startsWith(list)));
        document.forEach(p -> byKey.put(canonical(p.key()), p));
    }

    private static List<Path> configFiles(Path moduleDir, Set<String> profiles) {
        record Candidate(Path file, boolean application, boolean profile) {
        }
        List<Candidate> found = new ArrayList<>();
        for (String dir : List.of("src/main/resources", "src/main/resources/config")) {
            Path resources = moduleDir.resolve(dir);
            if (!Files.isDirectory(resources)) {
                continue;
            }
            try (var files = Files.list(resources)) {
                files.sorted().forEach(f -> {
                    Matcher name = FILE_NAME.matcher(f.getFileName().toString());
                    if (name.matches() && (name.group(2) == null || profiles.contains(name.group(2)))) {
                        found.add(new Candidate(f, name.group(1).equals("application"), name.group(2) != null));
                    }
                });
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        return found.stream()
            .sorted(Comparator.comparing(Candidate::application).thenComparing(Candidate::profile))
            .map(Candidate::file).toList();
    }

    public Optional<ConfigProperty> find(String key) {
        String envName = envName(key);
        for (EnvVar variable : environment) {
            if (variable.key().equalsIgnoreCase(envName) || canonical(variable.key()).equals(canonical(key))) {
                return Optional.of(new ConfigProperty(key, resolve(variable.value()), variable.evidence()));
            }
        }
        return Optional.ofNullable(byKey.get(canonical(key)))
            .map(p -> new ConfigProperty(p.key(), resolve(p.value()), p.evidence()));
    }

    public Optional<String> value(String key) {
        return find(key).map(ConfigProperty::value).filter(v -> !v.isBlank());
    }

    public List<ConfigProperty> all() {
        List<ConfigProperty> all = new ArrayList<>();
        byKey.values().forEach(p -> find(p.key()).ifPresent(all::add));
        environment.forEach(e -> all.add(new ConfigProperty(e.key(), resolve(e.value()), e.evidence())));
        return all;
    }

    public List<String> problems() {
        return problems;
    }

    public String resolve(String text) {
        String result = text;
        for (int depth = 0; depth < 5; depth++) {
            String next = PLACEHOLDER.matcher(result).replaceAll(m -> Matcher.quoteReplacement(
                rawValue(m.group(1).strip()).orElse(m.group(2) != null ? m.group(2) : m.group())));
            if (next.equals(result)) {
                return result;
            }
            result = next;
        }
        return result;
    }

    private Optional<String> rawValue(String key) {
        return environment.stream()
            .filter(e -> e.key().equalsIgnoreCase(envName(key)) || e.key().equals(key))
            .map(EnvVar::value).filter(v -> !v.contains("${")).findFirst()
            .or(() -> Optional.ofNullable(byKey.get(canonical(key))).map(ConfigProperty::value));
    }

    static String canonical(String key) {
        return key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
    }

    private static String envName(String key) {
        return key.replace("-", "").replace('.', '_').replace("[", "_").replace("]", "");
    }

    private static boolean isActive(List<ConfigProperty> document, Set<String> profiles) {
        List<String> expressions = document.stream()
            .filter(p -> {
                String key = canonical(p.key()).replaceFirst("\\[\\d+]$", "");
                return key.equals("spring.config.activate.onprofile") || key.equals("spring.profiles");
            })
            .map(ConfigProperty::value).toList();
        return expressions.isEmpty() || expressions.stream().anyMatch(e -> Arrays.stream(e.split("[,|]"))
            .anyMatch(any -> Arrays.stream(any.split("&")).map(p -> p.replaceAll("[()\\s]", ""))
                .allMatch(p -> p.startsWith("!") ? !profiles.contains(p.substring(1)) : profiles.contains(p))));
    }

    private static List<List<ConfigProperty>> propertiesDocuments(List<String> lines, String label) {
        List<List<ConfigProperty>> documents = new ArrayList<>();
        List<ConfigProperty> current = new ArrayList<>();
        documents.add(current);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.startsWith("#---") || line.startsWith("!---")) {
                current = new ArrayList<>();
                documents.add(current);
            } else if (!line.startsWith("#") && !line.startsWith("!")) {
                Matcher property = PROPERTY_LINE.matcher(line);
                if (property.matches()) {
                    current.add(new ConfigProperty(property.group(1), property.group(2),
                        new Evidence(label, i + 1, line)));
                }
            }
        }
        return documents;
    }

    private static List<List<ConfigProperty>> yamlDocuments(List<String> lines, String label) {
        List<List<ConfigProperty>> documents = new ArrayList<>();
        String content = String.join("\n", lines).replaceAll("@([\\w.-]+)@", "_$1_");
        for (Node document : new Yaml().composeAll(new StringReader(content))) {
            List<ConfigProperty> properties = new ArrayList<>();
            flatten(document, "", lines, label, properties);
            documents.add(properties);
        }
        return documents;
    }

    private static void flatten(Node node, String prefix, List<String> lines, String label, List<ConfigProperty> out) {
        if (node instanceof MappingNode map) {
            for (NodeTuple entry : map.getValue()) {
                if (entry.getKeyNode() instanceof ScalarNode key) {
                    flatten(entry.getValueNode(), prefix.isEmpty() ? key.getValue() : prefix + "." + key.getValue(),
                        lines, label, out);
                }
            }
        } else if (node instanceof SequenceNode sequence) {
            for (int i = 0; i < sequence.getValue().size(); i++) {
                flatten(sequence.getValue().get(i), prefix + "[" + i + "]", lines, label, out);
            }
        } else if (node instanceof ScalarNode scalar) {
            int line = scalar.getStartMark().getLine();
            String snippet = line < lines.size() ? lines.get(line).strip() : "";
            out.add(new ConfigProperty(prefix, scalar.getValue(), new Evidence(label, line + 1, snippet)));
        }
    }
}
