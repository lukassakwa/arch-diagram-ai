package com.archdiagram.parser.java;

import com.archdiagram.model.Endpoint;
import com.archdiagram.model.Evidence;
import com.archdiagram.model.HttpCall;
import com.archdiagram.model.TopicUse;

import java.util.List;
import java.util.Map;

/** Fakty odczytane z kodu Java jednego mikroserwisu, bez udzialu LLM. */
public record JavaFacts(List<Endpoint> exposes, List<TopicUse> publishes, List<TopicUse> consumes,
                        List<HttpCall> calls, List<GatewayRoute> gatewayRoutes, Map<String, Evidence> annotations,
                        List<JavaStart> starts, CodeIndex code, List<String> problems) {
}
