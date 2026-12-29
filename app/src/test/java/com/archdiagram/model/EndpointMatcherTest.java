package com.archdiagram.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EndpointMatcherTest {

    @ParameterizedTest
    @CsvSource({
        "GET, /orders/5, GET, /orders/{id}, true",
        "GET, /orders/{}, GET, /orders/{id}, true",
        "GET, orders/, GET, /orders, true",
        "GET, /orders?page={p}, GET, /orders, true",
        "GET, /files/a/b, GET, /files/**, true",
        "PUT, /owners/3/pets/7, PUT, /owners/*/pets/{petId}, true",
        "POST, /orders/5, GET, /orders/{id}, false",
        "GET, /orders/5/lines, GET, /orders/{id}, false",
        "GET, /customers, GET, /orders, false",
        "GET, /foo, GET, /{id}.html, false",
        "GET, /5.html, GET, /{id}.html, true",
        "GET, /{}.html, GET, /{id}.html, true",
        "GET, /{}, GET, /{id}.html, true",
        "GET, /{}.json, GET, /{id}.html, false",
        "GET, /a-1, GET, '/a-{id:[0-9]{1,3}}', true",
        "GET, /(x, GET, /{id}), false",
        "POST, /orders, ANY, /orders, true"})
    void matchesLikeSpring(String method, String path, String endpointMethod, String endpointPath, boolean expected) {
        assertEquals(expected, EndpointMatcher.matches(method, path, endpointMethod, endpointPath));
    }

    @Test
    void endpointWithMatchingTextAroundTheParameterIsCloser() {
        assertTrue(EndpointMatcher.specificity("/5.html", "/{id}.html") > EndpointMatcher.specificity("/5.html", "/{id}"));
        assertTrue(EndpointMatcher.specificity("/{}", "/{id}") > EndpointMatcher.specificity("/{}", "/{id}.html"));
        assertTrue(EndpointMatcher.specificity("/new", "/new") > EndpointMatcher.specificity("/new", "/{id}"));
    }
}
