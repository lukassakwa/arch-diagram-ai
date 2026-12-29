package com.archdiagram.diagram;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.ServiceContract;
import com.structurizr.Workspace;
import com.structurizr.export.Diagram;
import com.structurizr.export.plantuml.StructurizrPlantUMLExporter;
import net.sourceforge.plantuml.FileFormat;
import net.sourceforge.plantuml.FileFormatOption;
import net.sourceforge.plantuml.SourceStringReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Rysuje widoki HLD jako SVG z tych samych definicji PlantUML, ktore zapisuje {@link PlantUmlDiagramWriter}. */
public final class HldSvgRenderer {

    private static final Pattern RELATIONSHIP =
        Pattern.compile("^\\s*(\\S+) -\\S*> (\\S+) <<[^>]*>> : \"(.*)\"\\s*$", Pattern.MULTILINE);
    private static final Pattern ARROW_OR_TEXT =
        Pattern.compile("<path (?=[^>]*fill=\"none\")|<text (?=[^>]*>([^<]*)</text>)");
    private static final String LEGEND = "id=\"_legend\"";
    private static final Pattern ELEMENT_GROUP = Pattern.compile("<g id=\"elem_([^\"]+)\"");
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(\\d+);");

    public List<HldDiagram> render(Workspace workspace, ArchitectureModel model) {
        List<HldDiagram> result = new ArrayList<>();
        for (Diagram diagram : new StructurizrPlantUMLExporter().export(workspace)) {
            result.add(render(diagram.getKey(), diagram.getDefinition(), model));
        }
        return result;
    }

    HldDiagram render(String key, String definition, ArchitectureModel model) {
        System.setProperty("PLANTUML_SECURITY_PROFILE", "SANDBOX");
        List<String> ids = Stream.concat(model.services().stream().map(ServiceContract::serviceId),
            model.infra().stream().map(InfraNode::id)).toList();
        List<HldDiagram.Link> links = links(definition, ids);
        String svg = markElements(markArrows(toSvg(definition), links), ids);
        return new HldDiagram(key, svg, links);
    }

    private String toSvg(String definition) {
        String source = definition.replaceFirst("(@startuml[^\\n]*\\n)", "$1!pragma layout smetana\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            new SourceStringReader(source).outputImage(out, new FileFormatOption(FileFormat.SVG));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String svg = out.toString(StandardCharsets.UTF_8);
        return svg.substring(Math.max(0, svg.indexOf("<svg"))).replaceAll("(?s)<!--.*?-->", "");
    }

    private List<HldDiagram.Link> links(String definition, List<String> ids) {
        List<HldDiagram.Link> links = new ArrayList<>();
        Matcher m = RELATIONSHIP.matcher(definition);
        while (m.find()) {
            String label = m.group(3).replaceFirst("\\\\n<size:\\d+>.*$", "");
            links.add(new HldDiagram.Link(resolve(m.group(1), ids), resolve(m.group(2), ids), label));
        }
        return links;
    }

    private static String resolve(String alias, List<String> ids) {
        String name = alias.substring(alias.lastIndexOf('.') + 1);
        return Stream.of(name, name.replaceFirst("_\\d+$", ""))
            .flatMap(n -> ids.stream().filter(id -> normalize(id).equals(normalize(n))))
            .findFirst().orElse(null);
    }

    private static String normalize(String name) {
        return name.replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private String markArrows(String svg, List<HldDiagram.Link> links) {
        StringBuilder marked = new StringBuilder();
        List<StringBuilder> labels = new ArrayList<>();
        int legend = svg.indexOf(LEGEND);
        Matcher m = ARROW_OR_TEXT.matcher(svg);
        while (m.find() && (legend < 0 || m.start() < legend)) {
            if (m.group().startsWith("<path")) {
                labels.add(new StringBuilder());
            } else if (!labels.isEmpty()) {
                labels.get(labels.size() - 1).append(decode(m.group(1)));
            } else {
                continue;
            }
            m.appendReplacement(marked, Matcher.quoteReplacement(m.group() + "data-rel=\"" + (labels.size() - 1) + "\" "));
        }
        m.appendTail(marked);

        boolean consistent = labels.size() == links.size();
        for (int i = 0; consistent && i < links.size(); i++) {
            consistent = withoutSpaces(labels.get(i).toString()).startsWith(withoutSpaces(links.get(i).label()));
        }
        return consistent ? marked.toString() : svg;
    }

    private String markElements(String svg, List<String> ids) {
        return ELEMENT_GROUP.matcher(svg).replaceAll(m -> {
            String id = resolve(m.group(1), ids);
            return Matcher.quoteReplacement(id == null ? m.group() : m.group() + " data-element=\"" + id.replace("\"", "") + "\"");
        });
    }

    private static String decode(String text) {
        return NUMERIC_ENTITY.matcher(text)
            .replaceAll(m -> Matcher.quoteReplacement(Character.toString(Integer.parseInt(m.group(1)))))
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&");
    }

    private static String withoutSpaces(String text) {
        return text.replaceAll("[\\s\\u00a0]+", "");
    }
}
