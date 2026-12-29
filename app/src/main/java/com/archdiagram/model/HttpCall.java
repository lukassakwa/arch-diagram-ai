package com.archdiagram.model;

/** Wywolanie HTTP wychodzace z serwisu do innego hosta. */
public record HttpCall(String targetHost, String method, String path, Evidence evidence) {
}
