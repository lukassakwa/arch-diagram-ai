package com.archdiagram.model;

/** Element infrastruktury wykryty w docker-compose (np. broker, baza, proxy), nie bedacy mikroserwisem. */
public record InfraNode(String id, String role, String technology, Evidence evidence) {
}
