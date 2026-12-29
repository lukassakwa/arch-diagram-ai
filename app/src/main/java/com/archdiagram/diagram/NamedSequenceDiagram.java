package com.archdiagram.diagram;

import java.util.List;

/** Jeden diagram sekwencji (LLD) - {@code key} to id serwisu (od drugiego scenariusza z numerem, np. "order-2"). */
public record NamedSequenceDiagram(String key, String title, String mermaidText, List<SequenceMessage> messages) {
}
