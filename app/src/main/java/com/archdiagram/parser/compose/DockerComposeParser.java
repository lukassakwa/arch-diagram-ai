package com.archdiagram.parser.compose;

import com.archdiagram.model.Evidence;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.Reader;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Pierwszy parser w projekcie (zgodnie z planem: "najpierw parser, potem LLM" i "parser docker-compose jako
 * pierwszy").
 */
public final class DockerComposeParser {

    public ComposeFile parse(Path composeFile) {
        return parse(composeFile, composeFile);
    }

    public ComposeFile parseInRepo(Path repoDir, Path composeFile) {
        return parse(composeFile, repoDir.relativize(composeFile));
    }

    private ComposeFile parse(Path composeFile, Path label) {
        try (Reader reader = Files.newBufferedReader(composeFile, StandardCharsets.UTF_8)) {
            return parse(reader, label.toString().replace('\\', '/'));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record Source(String file, List<String> lines) {

        Evidence evidence(int line, String preferredSnippet) {
            String text = lines.get(line - 1);
            return new Evidence(file, line, text.contains(preferredSnippet) ? preferredSnippet : text.strip());
        }
    }

    ComposeFile parse(Reader reader, String fileLabel) {
        String content = new BufferedReader(reader).lines().collect(Collectors.joining("\n"));
        Source source = new Source(fileLabel, content.lines().toList());
        Node root = new Yaml().compose(new StringReader(content));
        if (!(root instanceof MappingNode rootMap)) {
            return new ComposeFile(fileLabel, List.of());
        }

        Optional<Node> servicesNode = valueOf(rootMap, "services");
        if (servicesNode.isEmpty() || !(servicesNode.get() instanceof MappingNode servicesMap)) {
            return new ComposeFile(fileLabel, List.of());
        }

        List<ComposeService> services = new ArrayList<>();
        for (NodeTuple tuple : servicesMap.getValue()) {
            if (tuple.getValueNode() instanceof MappingNode body
                && (valueOf(body, "image").isPresent() || valueOf(body, "build").isPresent())) {
                services.add(parseService(source, scalarValue(tuple.getKeyNode()), line(tuple.getKeyNode()), body));
            }
        }
        return new ComposeFile(fileLabel, services);
    }

    private ComposeService parseService(Source source, String name, int nameLine, MappingNode body) {
        Optional<Node> build = valueOf(body, "build");
        return new ComposeService(name,
            valueOf(body, "image").map(this::scalarValue).orElse(null),
            build.map(this::buildContext).orElse(null),
            build.filter(MappingNode.class::isInstance).flatMap(b -> valueOf((MappingNode) b, "dockerfile"))
                .map(this::scalarValue).orElse(null),
            valueOf(body, "links").map(this::scalarList).orElseGet(List::of),
            valueOf(body, "ports").map(n -> parsePorts(source, n)).orElseGet(List::of),
            valueOf(body, "environment").map(n -> parseKeyValues(source, n)).orElseGet(List::of),
            valueOf(body, "labels").map(n -> parseKeyValues(source, n)).orElseGet(List::of),
            valueOf(body, "volumes").map(this::parseMounts).orElseGet(List::of),
            parseAliases(name, body),
            source.evidence(nameLine, name + ":"));
    }

    private String buildContext(Node buildNode) {
        if (buildNode instanceof MappingNode map) {
            return valueOf(map, "context").map(this::scalarValue).orElse(".");
        }
        return scalarValue(buildNode);
    }

    private List<PortMapping> parsePorts(Source source, Node portsNode) {
        List<PortMapping> ports = new ArrayList<>();
        for (Node entry : items(portsNode)) {
            if (entry instanceof MappingNode map) {
                String container = valueOf(map, "target").map(this::scalarValue).orElse("");
                String host = valueOf(map, "published").map(this::scalarValue).orElse(null);
                ports.add(new PortMapping(host, container, source.evidence(line(entry), container)));
                continue;
            }
            String raw = scalarValue(entry);
            int separator = raw.lastIndexOf(':');
            boolean onlyContainer = separator < 0 || raw.indexOf('}', separator) >= 0;
            ports.add(new PortMapping(onlyContainer ? null : raw.substring(0, separator),
                onlyContainer ? raw : raw.substring(separator + 1), source.evidence(line(entry), raw)));
        }
        return ports;
    }

    private List<EnvVar> parseKeyValues(Source source, Node node) {
        List<EnvVar> vars = new ArrayList<>();
        if (node instanceof MappingNode map) {
            for (NodeTuple tuple : entries(map)) {
                String key = scalarValue(tuple.getKeyNode());
                String value = scalarValue(tuple.getValueNode());
                vars.add(new EnvVar(key, value, source.evidence(line(tuple.getKeyNode()), key + ": " + value)));
            }
            return vars;
        }
        for (Node entry : items(node)) {
            String raw = scalarValue(entry);
            String[] parts = raw.split("=", 2);
            vars.add(new EnvVar(parts[0], parts.length == 2 ? parts[1] : "", source.evidence(line(entry), raw)));
        }
        return vars;
    }

    private List<String> parseMounts(Node node) {
        return items(node).stream()
            .map(entry -> entry instanceof MappingNode map
                ? valueOf(map, "source").map(this::scalarValue).orElse("") : scalarValue(entry).split(":", 2)[0])
            .filter(path -> path.startsWith("."))
            .toList();
    }

    private List<String> parseAliases(String name, MappingNode body) {
        Set<String> aliases = new LinkedHashSet<>();
        valueOf(body, "container_name").map(this::scalarValue).ifPresent(aliases::add);
        valueOf(body, "hostname").map(this::scalarValue).ifPresent(aliases::add);
        if (valueOf(body, "networks").orElse(null) instanceof MappingNode networks) {
            for (NodeTuple network : entries(networks)) {
                if (network.getValueNode() instanceof MappingNode settings) {
                    valueOf(settings, "aliases").map(this::scalarList).ifPresent(aliases::addAll);
                }
            }
        }
        aliases.remove(name);
        return List.copyOf(aliases);
    }

    private List<String> scalarList(Node node) {
        return items(node).stream().map(this::scalarValue).toList();
    }

    private List<Node> items(Node node) {
        return node instanceof SequenceNode sequence ? sequence.getValue() : List.of();
    }

    private Optional<Node> valueOf(MappingNode map, String key) {
        return entries(map).stream()
            .filter(t -> t.getKeyNode() instanceof ScalarNode k && k.getValue().equals(key))
            .map(NodeTuple::getValueNode)
            .findFirst();
    }

    private List<NodeTuple> entries(MappingNode map) {
        List<NodeTuple> own = new ArrayList<>();
        List<NodeTuple> merged = new ArrayList<>();
        for (NodeTuple tuple : map.getValue()) {
            if (!(tuple.getKeyNode() instanceof ScalarNode key) || !key.getValue().equals("<<")) {
                own.add(tuple);
                continue;
            }
            List<Node> templates = tuple.getValueNode() instanceof SequenceNode many
                ? many.getValue() : List.of(tuple.getValueNode());
            templates.forEach(t -> {
                if (t instanceof MappingNode template) {
                    merged.addAll(entries(template));
                }
            });
        }
        own.addAll(merged);
        return own;
    }

    private String scalarValue(Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : "";
    }

    private int line(Node node) {
        return node.getStartMark().getLine() + 1;
    }
}
