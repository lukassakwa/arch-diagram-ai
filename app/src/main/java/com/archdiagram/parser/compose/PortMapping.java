package com.archdiagram.parser.compose;

import com.archdiagram.model.Evidence;

/** Mapowanie portu z docker-compose, np. {@code "8080:80"}. */
public record PortMapping(String hostPort, String containerPort, Evidence evidence) {
}
