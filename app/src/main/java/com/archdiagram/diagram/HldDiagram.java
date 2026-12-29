package com.archdiagram.diagram;

import java.util.List;

/** Widok HLD narysowany jako SVG. */
public record HldDiagram(String key, String svg, List<Link> links) {

    public record Link(String from, String to, String label) {
    }
}
