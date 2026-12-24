package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class TestQueueTest {

    @Test
    public void testsRunInOrderOneAtATime() {
        TestQueue q = new TestQueue();
        assertFalse(q.busy());
        assertNull(q.start());
        assertTrue(q.add("a"));
        assertTrue(q.add("b"));
        assertTrue(q.busy());
        assertEquals("a", q.start());
        // One runs: the next waits.
        assertNull(q.start());
        assertEquals("a", q.running());
        assertTrue(q.waits("b"));
        assertFalse(q.end());
        assertEquals("b", q.start());
        assertFalse(q.end());
        assertFalse(q.busy());
    }

    @Test
    public void aTestIsQueuedOnce() {
        TestQueue q = new TestQueue();
        assertTrue(q.add("a"));
        assertFalse(q.add("a"));
        q.start();
        // It runs: a Re-test of it is not queued again.
        assertFalse(q.add("a"));
        assertTrue(q.add("b"));
        assertFalse(q.add("b"));
    }

    @Test
    public void stopClearsTheQueueAndDropsTheRunningResult() {
        TestQueue q = new TestQueue();
        q.add("a");
        q.add("b");
        q.add("c");
        q.start();
        q.stop();
        assertFalse(q.busy());
        assertNull(q.running());
        assertFalse(q.waits("b"));
        // Until the stopped test ends, no other starts; a new one may queue.
        assertTrue(q.add("a"));
        assertTrue(q.busy());
        assertNull(q.start());
        assertTrue(q.end());
        assertEquals("a", q.start());
        assertFalse(q.end());
    }

    @Test
    public void stopWithoutARunningTest() {
        TestQueue q = new TestQueue();
        q.add("a");
        q.stop();
        assertFalse(q.busy());
        assertNull(q.start());
        assertFalse(q.end());
    }

    @Test
    public void skipStopsOnlyTheRunningTest() {
        TestQueue q = new TestQueue();
        q.add("a");
        q.add("b");
        q.add("c");
        q.start();
        assertTrue(q.skip("a"));
        assertNull(q.running());
        assertTrue(q.waits("b"));
        assertTrue(q.waits("c"));
        // The stopped test ends with no result, then the next one starts.
        assertNull(q.start());
        assertTrue(q.end());
        assertEquals("b", q.start());
        assertFalse(q.end());
        assertEquals("c", q.start());
    }

    @Test
    public void skipDropsAWaitingTest() {
        TestQueue q = new TestQueue();
        q.add("a");
        q.add("b");
        q.add("c");
        q.start();
        assertFalse(q.skip("b"));
        assertFalse(q.waits("b"));
        assertEquals("a", q.running());
        assertFalse(q.end());
        assertEquals("c", q.start());
        // A model with no test changes nothing.
        assertFalse(q.skip("x"));
        assertEquals("c", q.running());
    }

    @Test
    public void aBusyTestRunsAgainAfterTheTestBefore() {
        // I008: a timed-out test still ends natively; the next ones must not fail busy.
        TestQueue q = new TestQueue();
        q.add("a");
        q.add("b");
        q.add("c");
        q.start();
        // The watchdog gives up "a": it is stopped and holds the queue until it ends.
        assertTrue(q.skip("a"));
        assertNull(q.start());
        assertTrue(q.end());
        assertEquals("b", q.start());
        // "b" still got the busy error of the test before: it waits first and runs again.
        q.retry();
        assertNull(q.running());
        assertTrue(q.waits("b"));
        assertTrue(q.end());
        assertEquals("b", q.start());
        assertFalse(q.end());
        assertEquals("c", q.start());
        // A stopped test is not queued again.
        q.skip("c");
        q.retry();
        assertTrue(q.end());
        assertFalse(q.busy());
    }

    @Test
    public void importTestsFollowCardOrder() {
        assertEquals(java.util.Arrays.asList("c", "a"), TestQueue.inOrder(
                java.util.Arrays.asList("c", "b", "a"), java.util.Arrays.asList("a", "c", "gone")));
        assertTrue(TestQueue.inOrder(java.util.Arrays.asList("a"),
                new java.util.ArrayList<>()).isEmpty());
    }
}
