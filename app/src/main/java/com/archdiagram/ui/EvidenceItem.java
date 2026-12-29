package com.archdiagram.ui;

import com.archdiagram.model.Evidence;

/** Pozycja listy dowodow: co jest na diagramie i z ktorej linii kodu to wynika. */
record EvidenceItem(String title, Evidence evidence) {
}
