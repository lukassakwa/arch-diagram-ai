package com.archdiagram.scanner;

import com.archdiagram.model.Evidence;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Sprawdza, czy modul Mavena jest aplikacja Spring Boot. */
public final class SpringBootPomDetector {

    private SpringBootPomDetector() {
    }

    public static boolean isSpringBoot(Path pomXml) {
        Optional<Element> project = read(pomXml);
        if (project.isEmpty() || "pom".equals(textOf(project.get(), "packaging"))) {
            return false;
        }
        Element parent = firstChildElement(project.get(), "parent");
        return parent != null && "spring-boot-starter-parent".equals(textOf(parent, "artifactId"))
            || dependencies(project.get()).stream().anyMatch(a -> a.startsWith("spring-boot-starter")
                || a.startsWith("spring-cloud-"));
    }

    public static Optional<String> artifactId(Path pomXml) {
        return read(pomXml).map(project -> textOf(project, "artifactId"));
    }

    public static Optional<Evidence> dependencyEvidence(Path repoRoot, Path pomXml, String fragment) {
        return read(pomXml)
            .flatMap(project -> dependencies(project).stream().filter(a -> a.contains(fragment)).findFirst())
            .map(artifact -> evidence(repoRoot, pomXml, "<artifactId>" + artifact + "</artifactId>"));
    }

    static Evidence springBootEvidence(Path repoRoot, Path pomXml) {
        List<String> lines = lines(pomXml);
        String marker = lines.stream().anyMatch(l -> l.contains("spring-boot-starter")) ? "spring-boot-starter" : "spring-cloud-";
        return evidence(repoRoot, pomXml, marker);
    }

    private static Evidence evidence(Path repoRoot, Path pomXml, String snippet) {
        List<String> lines = lines(pomXml);
        String file = repoRoot.toAbsolutePath().normalize().relativize(pomXml.toAbsolutePath().normalize())
            .toString().replace('\\', '/');
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(snippet)) {
                return new Evidence(file, i + 1, snippet);
            }
        }
        return new Evidence(file, 1, lines.isEmpty() ? "" : lines.get(0).strip());
    }

    private static List<String> lines(Path file) {
        try {
            return Files.readAllLines(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Optional<Element> read(Path pomXml) {
        if (!Files.isRegularFile(pomXml)) {
            return Optional.empty();
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(null);
            Document document = builder.parse(pomXml.toFile());
            return Optional.of(document.getDocumentElement());
        } catch (ParserConfigurationException | SAXException | IOException e) {
            return Optional.empty();
        }
    }

    private static List<String> dependencies(Element project) {
        List<String> artifacts = new ArrayList<>();
        Element dependencies = firstChildElement(project, "dependencies");
        if (dependencies != null) {
            NodeList list = dependencies.getElementsByTagName("dependency");
            for (int i = 0; i < list.getLength(); i++) {
                String artifact = textOf((Element) list.item(i), "artifactId");
                if (artifact != null && !"test".equals(textOf((Element) list.item(i), "scope"))) {
                    artifacts.add(artifact);
                }
            }
        }
        return artifacts;
    }

    private static Element firstChildElement(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element el && el.getTagName().equals(tagName)) {
                return el;
            }
        }
        return null;
    }

    private static String textOf(Element parent, String tagName) {
        Element el = firstChildElement(parent, tagName);
        return el == null ? null : el.getTextContent().strip();
    }
}
