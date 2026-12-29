package com.archdiagram.parser.java;

import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;

import java.util.List;

/** Jedna czynnosc w metodzie, istotna dla przeplywu. */
public record CodeAction(Kind kind, String label, HttpCall http, String storeType, List<String> targets,
    String condition, boolean onError, Evidence evidence, Evidence callSite) {

    public enum Kind {
        METHOD, HTTP, DATABASE, PUBLISH, CHECK,
        MODEL,
        UNRECOGNIZED
    }
}
