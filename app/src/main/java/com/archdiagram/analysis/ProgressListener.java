package com.archdiagram.analysis;

/** Zgloszenia postepu analizy, z ktorych korzysta i CLI, i okno. */
@FunctionalInterface
public interface ProgressListener {

    ProgressListener NONE = (step, status, detail) -> { };

    void update(String step, Status status, String detail);

    enum Status { RUNNING, DONE, SKIPPED, FAILED }
}
