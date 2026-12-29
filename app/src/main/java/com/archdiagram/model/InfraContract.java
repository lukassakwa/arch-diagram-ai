package com.archdiagram.model;

import java.util.List;

/** Wynik pracy agenta infrastruktury (albo samego parsera docker-compose). */
public record InfraContract(List<InfraNode> nodes, List<Route> routes, List<String> unresolved) {
}
