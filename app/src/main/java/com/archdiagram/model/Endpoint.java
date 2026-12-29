package com.archdiagram.model;

/** Endpoint HTTP wystawiany przez serwis, np. {@code POST /}. */
public record Endpoint(String method, String path, Evidence evidence) {

    public static final String ANY_METHOD = "ANY";
}
