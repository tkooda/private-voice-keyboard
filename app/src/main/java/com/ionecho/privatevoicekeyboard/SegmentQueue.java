package com.ionecho.privatevoicekeyboard;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * The order of a batch recording cut into segments at each key press: the
 * text of segment 1, then the keys pressed at that cut, then the text of
 * segment 2, and so on. A key pressed while a segment is still transcribing
 * waits behind it. Used on the main thread only.
 */
final class SegmentQueue<K> {

    /** Gets the entries in order. */
    interface Sink<K> {
        /** The text of a segment; null when nothing was recognized. */
        void text(String text);

        void key(K key);
    }

    private static final class Entry<K> {
        final K key;
        boolean ready;
        String text;

        Entry(K key, boolean ready) {
            this.key = key;
            this.ready = ready;
        }
    }

    private final ArrayDeque<Entry<K>> entries = new ArrayDeque<>();

    /** A segment was cut and is transcribing. */
    void addSegment() {
        entries.add(new Entry<>(null, false));
    }

    /** The recording stopped and its rest is transcribing: keys typed now wait behind it. */
    void addFinal() {
        addSegment();
    }

    /** Queues {@code key}; false if nothing waits, so it may be typed now. */
    boolean addKey(K key) {
        if (entries.isEmpty()) return false;
        entries.add(new Entry<>(key, true));
        return true;
    }

    /** The text of the oldest segment still transcribing; false if none is. */
    boolean setText(String text) {
        for (Entry<K> e : entries) {
            if (e.key == null && !e.ready) {
                e.ready = true;
                e.text = text;
                return true;
            }
        }
        return false;
    }

    /** No text comes for the segments still transcribing (an error). */
    void failAll() {
        while (setText(null)) { }
    }

    /** Hands {@code sink} the entries that are ready, up to the first that is not. */
    void drain(Sink<K> sink) {
        while (!entries.isEmpty() && entries.peekFirst().ready) {
            Entry<K> e = entries.pollFirst();
            if (e.key != null) sink.key(e.key); else sink.text(e.text);
        }
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    void clear() {
        entries.clear();
    }

    /** Takes the texts in order and clears the queue; the keys are dropped. */
    List<String> takeTexts() {
        List<String> texts = new ArrayList<>();
        for (Entry<K> e : entries) {
            if (e.key == null && e.text != null) texts.add(e.text);
        }
        entries.clear();
        return texts;
    }
}
