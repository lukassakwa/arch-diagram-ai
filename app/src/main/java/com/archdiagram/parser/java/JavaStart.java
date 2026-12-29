package com.archdiagram.parser.java;

import com.archdiagram.flow.StartKind;
import com.archdiagram.model.Evidence;

/** Miejsce w kodzie jednego serwisu, od ktorego moze zaczac sie przeplyw. */
public record JavaStart(StartKind kind, String method, String path, String javaMethod, Evidence evidence, boolean pattern) {

    public JavaStart(StartKind kind, String method, String path, String javaMethod, Evidence evidence) {
        this(kind, method, path, javaMethod, evidence, false);
    }
}
