package com.archdiagram.model;

import java.util.List;

/** Wynik pracy agenta-wlasciciela jednego mikroserwisu (albo samego parsera, zanim agent go uzupelni). */
public record ServiceContract(
    String serviceId,
    String responsibility,
    List<Endpoint> exposes,
    List<HttpCall> calls,
    List<TopicUse> publishes,
    List<TopicUse> consumes,
    List<DataStore> stores,
    List<Flow> flows,
    List<String> unresolved,
    String role) {

    public ServiceContract(String serviceId, String responsibility, List<Endpoint> exposes, List<HttpCall> calls,
                           List<TopicUse> publishes, List<TopicUse> consumes, List<DataStore> stores,
                           List<Flow> flows, List<String> unresolved) {
        this(serviceId, responsibility, exposes, calls, publishes, consumes, stores, flows, unresolved, null);
    }
}
