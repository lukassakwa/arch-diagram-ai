package com.archdiagram.parser.java;

import com.archdiagram.model.Evidence;

import java.util.List;

/** Trasa Spring Cloud Gateway zapisana w kodzie. */
public record GatewayRoute(String targetHost, String path, List<String> filters, Evidence evidence) {
}
