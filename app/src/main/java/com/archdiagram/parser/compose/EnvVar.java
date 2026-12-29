package com.archdiagram.parser.compose;

import com.archdiagram.model.Evidence;

/** Zmienna srodowiskowa kontenera z docker-compose (np. {@code KAFKA_ZOOKEEPER_CONNECT}). */
public record EnvVar(String key, String value, Evidence evidence) {
}
