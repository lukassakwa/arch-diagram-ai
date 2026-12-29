package com.archdiagram.linker;

import com.archdiagram.model.DeclaredLink;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Route;

import java.util.List;
import java.util.Map;

/** Fakty o calym systemie odczytane przez parser, bez LLM. */
public record ParserFacts(List<InfraNode> infraNodes, List<PublishedPort> publishedPorts, List<Route> routes,
                          List<DeclaredLink> links, Map<String, String> aliases) {

    static ParserFacts of(List<InfraNode> infraNodes, List<PublishedPort> publishedPorts) {
        return new ParserFacts(infraNodes, publishedPorts, List.of(), List.of(), Map.of());
    }
}
