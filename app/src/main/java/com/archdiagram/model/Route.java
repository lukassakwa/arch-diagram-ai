package com.archdiagram.model;

/** Trasa proxy, np. {@code ProxyPass /order} przekierowujace na serwis {@code order}. */
public record Route(String from, String pathPrefix, String targetHost, Evidence evidence) {
}
