package com.archdiagram.ui;

import com.archdiagram.analysis.AnalysisResult;
import com.archdiagram.diagram.HldDiagram;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.Relation;
import com.archdiagram.model.ServiceContract;

import java.util.ArrayList;
import java.util.List;

/** Znajduje dowody dla kliknietego elementu diagramu. */
final class EvidenceIndex {

    private final AnalysisResult result;

    EvidenceIndex(AnalysisResult result) {
        this.result = result;
    }

    List<EvidenceItem> allRelations() {
        return result.model().relations().stream().map(EvidenceIndex::item).toList();
    }

    List<EvidenceItem> forLink(HldDiagram.Link link) {
        return result.model().relations().stream()
            .filter(r -> r.from().equals(link.from()))
            .filter(r -> link.to() == null || r.to().equals(link.to()) && r.label().equals(link.label()))
            .map(EvidenceIndex::item)
            .toList();
    }

    List<EvidenceItem> forElement(String id) {
        List<EvidenceItem> items = new ArrayList<>();
        Evidence compose = result.composeEvidence().get(id);
        if (compose != null) {
            items.add(new EvidenceItem(id + ": definicja w docker-compose", compose));
        }
        result.model().infra().stream()
            .filter(n -> n.id().equals(id) && !n.evidence().equals(compose))
            .forEach(n -> items.add(new EvidenceItem(id + ": " + (n.role() == null ? n.technology() : n.role()), n.evidence())));
        result.model().services().stream().filter(s -> s.serviceId().equals(id)).forEach(s -> addFacts(s, items));
        result.model().relations().stream()
            .filter(r -> r.from().equals(id) || r.to().equals(id))
            .forEach(r -> items.add(item(r)));
        return items;
    }

    private static void addFacts(ServiceContract s, List<EvidenceItem> items) {
        s.exposes().forEach(e -> items.add(new EvidenceItem("Endpoint " + e.method() + " " + e.path(), e.evidence())));
        s.calls().forEach(c -> items.add(new EvidenceItem("Wywołuje " + c.method() + " " + c.path() + " w " + c.targetHost(), c.evidence())));
        s.publishes().forEach(t -> items.add(new EvidenceItem("Publikuje na topik " + t.topic(), t.evidence())));
        s.consumes().forEach(t -> items.add(new EvidenceItem("Odbiera z topiku " + t.topic(), t.evidence())));
        s.stores().forEach(d -> items.add(new EvidenceItem("Baza " + d.database() + " (" + d.type() + ")", d.evidence())));
    }

    private static EvidenceItem item(Relation r) {
        return new EvidenceItem(r.from() + " → " + r.to() + ": " + r.label() + " [" + r.protocol() + "]", r.evidence());
    }
}
