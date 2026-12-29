package com.archdiagram.model;

import java.util.List;
import java.util.Set;

/** Role elementow systemu, wspolne dla parsera, linkera i diagramow. */
public final class Roles {

    public static final String ACTOR = "actor";
    public static final String BROKER = "broker";
    public static final String DATABASE = "database";
    public static final String COORDINATION = "coordination";
    public static final String CACHE = "cache";
    public static final String GATEWAY = "gateway";
    public static final String REVERSE_PROXY = "reverse-proxy";
    public static final String LOAD_BALANCER = "load-balancer";
    public static final String SERVICE_DISCOVERY = "service-discovery";
    public static final String CONFIG_SERVER = "config-server";
    public static final String MONITORING = "monitoring";
    public static final String TRACING = "tracing";

    public static final String EXTERNAL = "external";

    private static final List<String> ALL = List.of(ACTOR, BROKER, DATABASE, COORDINATION, CACHE, GATEWAY,
        REVERSE_PROXY, LOAD_BALANCER, SERVICE_DISCOVERY, CONFIG_SERVER, MONITORING, TRACING, EXTERNAL);

    private static final Set<String> SUPPORT = Set.of(SERVICE_DISCOVERY, CONFIG_SERVER, MONITORING, TRACING);
    private static final Set<String> BACKING = Set.of(DATABASE, BROKER, COORDINATION, CACHE);
    private static final Set<String> ENTRY = Set.of(GATEWAY, REVERSE_PROXY, LOAD_BALANCER);

    private Roles() {
    }

    public static List<String> all() {
        return ALL;
    }

    public static boolean isKnown(String role) {
        return ALL.contains(role);
    }

    public static boolean isSupport(String role) {
        return role != null && SUPPORT.contains(role);
    }

    public static boolean isBehindTheScenes(String role) {
        return role != null && (SUPPORT.contains(role) || BACKING.contains(role));
    }

    public static boolean isEntry(String role) {
        return role != null && ENTRY.contains(role);
    }
}
