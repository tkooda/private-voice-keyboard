package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class SegmentQueueTest {

    /** Records what the queue types: "t:text" or "k:key". */
    private static final class Typed implements SegmentQueue.Sink<String> {
        final List<String> out = new ArrayList<>();

        @Override
        public void text(String text) {
            out.add("t:" + text);
        }

        @Override
        public void key(String key) {
            out.add("k:" + key);
        }
    }

    @Test
    public void keyWithNothingWaitingIsTypedAtOnce() {
        SegmentQueue<String> q = new SegmentQueue<>();
        assertFalse(q.addKey(","));
        assertTrue(q.isEmpty());
    }

    @Test
    public void textThenKeyThenTextInOrder() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addSegment();
        assertTrue(q.addKey(","));
        q.addSegment(); // the final segment at stop
        q.drain(typed);
        assertTrue(typed.out.isEmpty());
        assertTrue(q.setText("hello there"));
        q.drain(typed);
        assertTrue(q.setText("how are you"));
        q.drain(typed);
        assertEquals(List.of("t:hello there", "k:,", "t:how are you"), typed.out);
        assertTrue(q.isEmpty());
    }

    @Test
    public void keysWaitBehindTheSegmentStillTranscribing() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addSegment();
        q.addKey("backspace");
        q.addKey("backspace");
        q.addSegment();
        q.addKey(".");
        // The first text is in: the keys after the second segment wait for it.
        q.setText("one");
        q.drain(typed);
        assertEquals(List.of("t:one", "k:backspace", "k:backspace"), typed.out);
        assertTrue(q.addKey("x"));
        q.setText("two");
        q.drain(typed);
        assertEquals(List.of("t:one", "k:backspace", "k:backspace", "t:two", "k:.", "k:x"),
                typed.out);
    }

    @Test
    public void silentSegmentStillReleasesItsKeys() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addSegment();
        q.addKey("\n");
        q.setText(null);
        q.drain(typed);
        assertEquals(List.of("t:null", "k:\n"), typed.out);
    }

    @Test
    public void failAllReleasesEverything() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addSegment();
        q.addKey(",");
        q.addSegment();
        q.failAll();
        assertFalse(q.setText("late"));
        q.drain(typed);
        assertEquals(List.of("t:null", "k:,", "t:null"), typed.out);
    }

    @Test
    public void clearDropsAll() {
        SegmentQueue<String> q = new SegmentQueue<>();
        q.addSegment();
        q.addKey(",");
        q.clear();
        assertTrue(q.isEmpty());
        assertFalse(q.setText("late"));
    }

    @Test
    public void piecesCutAtPausesComeOutInOrder() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addSegment();
        q.addSegment();
        // The rest of the recording, at stop.
        q.addSegment();
        assertTrue(q.setText("one"));
        assertTrue(q.setText(null));
        q.drain(typed);
        assertEquals(List.of("t:one", "t:null"), typed.out);
        assertTrue(q.setText("three"));
        q.drain(typed);
        assertEquals(List.of("t:one", "t:null", "t:three"), typed.out);
        assertTrue(q.isEmpty());
        assertFalse(q.setText("late"));
    }

    @Test
    public void takeTextsGivesTheTextsInOrderAndDropsTheKeys() {
        SegmentQueue<String> q = new SegmentQueue<>();
        q.addSegment();
        q.addKey("enter");
        q.addSegment();
        q.addKey("backspace");
        q.addSegment();
        q.setText("one");
        q.setText(null);
        q.setText("three");
        assertEquals(List.of("one", "three"), q.takeTexts());
        assertTrue(q.isEmpty());
        assertTrue(q.takeTexts().isEmpty());
    }

    @Test
    public void keyAfterStopWaitsForTheFinalText() {
        SegmentQueue<String> q = new SegmentQueue<>();
        Typed typed = new Typed();
        q.addFinal(); // Stop with no segment cut
        assertTrue(q.addKey("\n"));
        q.drain(typed);
        assertTrue(typed.out.isEmpty());
        assertTrue(q.setText("last words"));
        q.drain(typed);
        assertEquals(List.of("t:last words", "k:\n"), typed.out);
        assertTrue(q.isEmpty());
    }
}
