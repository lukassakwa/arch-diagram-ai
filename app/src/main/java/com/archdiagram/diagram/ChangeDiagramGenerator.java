package com.archdiagram.diagram;

import com.archdiagram.change.ChangeKind;
import com.archdiagram.change.ElementChange;
import com.archdiagram.change.PlannedArchitecture;
import com.structurizr.Workspace;
import com.structurizr.export.Diagram;
import com.structurizr.export.plantuml.StructurizrPlantUMLExporter;
import com.structurizr.model.Container;
import com.structurizr.model.Element;
import com.structurizr.model.SoftwareSystem;
import com.structurizr.model.Tags;
import com.structurizr.view.Border;
import com.structurizr.view.LineStyle;
import com.structurizr.view.Styles;

/**
 * Jeden diagram Container po zmianie: dodane na zielono, zmienione na pomaranczowo, usuniete czerwona linia
 * przerywana.
 */
public final class ChangeDiagramGenerator {

    public record DrawnChange(PlannedArchitecture planned, String plantUml, HldDiagram diagram) {
    }

    private static final String GREEN = "#146c2e";
    private static final String ORANGE = "#c25700";
    private static final String RED = "#b3261e";
    private static final String GREY = "#707070";

    private static final String LEGEND = """
        legend right
        <b>Zmiana</b>
        <color:%s><b>———</b></color> dodane
        <color:%s><b>———</b></color> zmienione
        <color:%s><b>- - -</b></color> usunięte
        <color:%s>———</color> bez zmian
        endlegend

        @enduml""".formatted(GREEN, ORANGE, RED, GREY);

    public DrawnChange draw(PlannedArchitecture planned) {
        Workspace workspace = new StructurizrDiagramGenerator().build(planned.model());
        workspace.getModel().getElements().forEach(e -> markElement(e, planned));
        workspace.getModel().getRelationships().forEach(r -> planned.relations().stream()
            .filter(p -> p.shown().from().equals(r.getSource().getName()) && p.shown().to().equals(r.getDestination().getName())
                && p.shown().label().equals(r.getDescription()))
            .findFirst().ifPresent(p -> r.addTags(p.kind().name())));
        addStyles(workspace.getViews().getConfiguration().getStyles());

        String definition = new StructurizrPlantUMLExporter().export(workspace).stream()
            .filter(d -> d.getKey().equals(StructurizrDiagramGenerator.CONTAINER_VIEW_KEY))
            .map(Diagram::getDefinition).findFirst().orElseThrow();
        String withLegend = definition.substring(0, definition.lastIndexOf("@enduml")) + LEGEND;
        return new DrawnChange(planned, withLegend, new HldSvgRenderer().render("change", withLegend, planned.model()));
    }

    private static void markElement(Element element, PlannedArchitecture planned) {
        ElementChange change = planned.elements().get(element.getName());
        if (change == null || element instanceof SoftwareSystem system && system.hasContainers()) {
            return;
        }
        element.addTags(change.kind().name());
        String description = PlainText.of(change.description());
        if (description != null) {
            element.setDescription(change.kind() == ChangeKind.CHANGED ? "Zmiana: " + description : description);
        }
        String technology = PlainText.of(change.technology());
        if (change.kind() == ChangeKind.CHANGED && technology != null && element instanceof Container container) {
            container.setTechnology(container.getTechnology() + " → " + technology);
        }
    }

    private static void addStyles(Styles styles) {
        styles.addRelationshipStyle(Tags.RELATIONSHIP).style(LineStyle.Solid).color(GREY);
        addStyle(styles, ChangeKind.ADDED, GREEN, "#e6f4ea", false);
        addStyle(styles, ChangeKind.CHANGED, ORANGE, "#fff0e0", false);
        addStyle(styles, ChangeKind.REMOVED, RED, "#fdecea", true);
    }

    private static void addStyle(Styles styles, ChangeKind kind, String color, String background, boolean dashed) {
        styles.addElementStyle(kind.name()).stroke(color).color(color).background(background).strokeWidth(3)
            .border(dashed ? Border.Dashed : Border.Solid);
        styles.addRelationshipStyle(kind.name()).color(color).thickness(3).style(dashed ? LineStyle.Dashed : LineStyle.Solid);
    }
}
