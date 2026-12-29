package com.archdiagram.parser.compose;

import com.archdiagram.model.Evidence;

import java.util.List;

/** Surowy fakt odczytany z jednego bloku {@code services.<name>} w docker-compose.yml. */
public record ComposeService(
    String name,
    String image,
    String buildContext,
    String dockerfile,
    List<String> links,
    List<PortMapping> ports,
    List<EnvVar> environment,
    List<EnvVar> labels,
    List<String> mounts,
    List<String> aliases,
    Evidence evidence) {
}
