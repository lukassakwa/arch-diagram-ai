package com.archdiagram.parser.spring;

import com.archdiagram.model.DeclaredLink;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.RouteRule;

import java.util.List;

/** Techniczna strona jednego serwisu Spring: jego rola i polaczenia, ktore wynikaja z konfiguracji. */
public record SpringCloudFacts(String role, String applicationName, List<DeclaredLink> links, List<RouteRule> routes,
                               Evidence defaultRoutes, boolean registered) {
}
