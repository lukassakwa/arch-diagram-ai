package com.archdiagram.agent;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Uruchamia zadania agentow rownolegle, jeden watek na agenta. */
public final class ParallelAgentRunner {

    private ParallelAgentRunner() {
    }

    public static <T> List<T> runAll(List<Callable<T>> tasks) {
        if (tasks.isEmpty()) {
            return List.of();
        }
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<T>> futures = tasks.stream().map(pool::submit).toList();
            return futures.stream().map(ParallelAgentRunner::join).toList();
        } finally {
            pool.shutdown();
        }
    }

    private static <T> T join(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Przerwano prace agenta", e);
        } catch (ExecutionException e) {
            throw new RuntimeException("Agent zakonczyl sie bledem: " + e.getCause(), e.getCause());
        }
    }
}
