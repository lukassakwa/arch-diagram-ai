package com.archdiagram.parser.java;

import java.util.List;

/** Metoda albo konstruktor razem z tym, co robi, w kolejnosci wykonania. */
public record CodeMethod(String id, List<CodeAction> actions, List<String> beforeEndpoint) {
}
