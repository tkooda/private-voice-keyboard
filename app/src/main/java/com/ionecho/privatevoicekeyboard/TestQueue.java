package com.ionecho.privatevoicekeyboard;

import java.util.ArrayList;
import java.util.List;

/**
 * The one queue of the model tests, Re-tests and import tests alike, by
 * model file path: the tests that wait, in order, and the one that runs.
 * Stop tests clears the waiting tests and marks the running one stopped:
 * its result is dropped.
 */
final class TestQueue {
    private final List<String> waiting = new ArrayList<>();
    private String running;
    private boolean stopped;

    /** Queues a test: false when it waits already or runs and is not stopped. */
    boolean add(String path) {
        if (waiting.contains(path) || path.equals(running())) return false;
        waiting.add(path);
        return true;
    }

    /** The next test, which runs from now on; null when one runs or none waits. */
    String start() {
        if (running != null || waiting.isEmpty()) return null;
        running = waiting.remove(0);
        stopped = false;
        return running;
    }

    /** The running test ended: true when Stop tests stopped it. */
    boolean end() {
        boolean wasStopped = stopped;
        running = null;
        stopped = false;
        return wasStopped;
    }

    /** Stop tests: no test waits any more and the running one is stopped. */
    void stop() {
        waiting.clear();
        stopped = running != null;
    }

    /**
     * Drops the test of one model: it waits no more, or it runs and is
     * stopped (its result is dropped); true in that case.
     */
    boolean skip(String path) {
        waiting.remove(path);
        if (!path.equals(running())) return false;
        stopped = true;
        return true;
    }

    /**
     * The running test could not start because the test before it still
     * ends: it waits first in line again, and is stopped until it ends.
     */
    void retry() {
        if (running() != null) waiting.add(0, running);
        stopped = true;
    }

    /** The running test that is not stopped, or null. */
    String running() {
        return stopped ? null : running;
    }

    boolean waits(String path) {
        return waiting.contains(path);
    }

    /** Whether a test runs, not stopped, or waits: Stop tests shows then. */
    boolean busy() {
        return running() != null || !waiting.isEmpty();
    }

    /** The names of {@code names} that {@code order} holds, in its order. */
    static List<String> inOrder(List<String> order, List<String> names) {
        List<String> out = new ArrayList<>();
        for (String name : order) {
            if (names.contains(name)) out.add(name);
        }
        return out;
    }
}
