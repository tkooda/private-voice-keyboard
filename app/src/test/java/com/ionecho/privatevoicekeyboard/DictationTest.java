package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.view.KeyEvent;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;

import java.util.Collections;

import org.junit.Test;

public class DictationTest {

    private static final TextRules NO_RULES = new TextRules(TextRules.FIRST_UNCHANGED, "", "",
            Collections.<TextRules.Rule>emptyList());

    /**
     * An editor in memory: text, cursor and composing region, kept as
     * BaseInputConnection keeps them. A call it does not override throws
     * (the JVM stubs are not mocked), so an unexpected call fails the test.
     */
    private static class Editor extends InputConnectionWrapper {
        final StringBuilder text = new StringBuilder();
        int cursor;
        int composeStart = -1;
        int composeEnd = -1;
        private int keyEvents;

        Editor(String initial) {
            super(null, false);
            text.append(initial);
            cursor = initial.length();
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            return text.substring(Math.max(0, cursor - n), cursor);
        }

        @Override
        public CharSequence getSelectedText(int flags) {
            return null;
        }

        @Override
        public boolean setComposingText(CharSequence t, int newCursorPosition) {
            int start = replace(t);
            composeStart = t.length() > 0 ? start : -1;
            composeEnd = t.length() > 0 ? start + t.length() : -1;
            return true;
        }

        @Override
        public boolean finishComposingText() {
            composeStart = composeEnd = -1;
            return true;
        }

        @Override
        public boolean commitText(CharSequence t, int newCursorPosition) {
            replace(t);
            composeStart = composeEnd = -1;
            return true;
        }

        @Override
        public boolean deleteSurroundingText(int before, int after) {
            int start = Math.max(0, cursor - before);
            text.delete(start, cursor);
            cursor = start;
            return true;
        }

        /**
         * The class sends only KEYCODE_DEL, down then up; a JVM stub
         * KeyEvent has no fields to read, so each pair is one backspace.
         */
        @Override
        public boolean sendKeyEvent(KeyEvent event) {
            if (keyEvents++ % 2 == 0 && cursor > 0) {
                text.deleteCharAt(cursor - 1);
                cursor--;
            }
            return true;
        }

        /** Puts t in place of the composing region, else at the cursor. */
        private int replace(CharSequence t) {
            int start = composeStart >= 0 ? composeStart : cursor;
            int end = composeStart >= 0 ? composeEnd : cursor;
            text.replace(start, end, t.toString());
            cursor = start + t.length();
            return start;
        }

        boolean composing() {
            return composeStart >= 0;
        }

        @Override
        public String toString() {
            return text.toString();
        }
    }

    /** An editor that answers every read with null, as some apps do. */
    private static class NullReads extends Editor {
        NullReads() {
            super("");
        }

        @Override
        public CharSequence getTextBeforeCursor(int n, int flags) {
            return null;
        }
    }

    private static Dictation dictation(InputConnection ic) {
        return new Dictation(null, () -> ic, () -> true, () -> NO_RULES);
    }

    /** The final text, as the keyboard and the panel commit it. */
    private static void finish(Dictation d, Editor e, String result) {
        String committed = d.finalText(result);
        if (committed != null && !committed.isEmpty()) d.commit(e, committed);
    }

    @Test
    public void liveTextGrowsAndIsReplaced() {
        Editor e = new Editor("Hi");
        Dictation d = dictation(e);
        d.showPartial("there");
        assertEquals("Hi there", e.toString());
        d.showPartial("there you");
        assertEquals("Hi there you", e.toString());
        finish(d, e, "there you are.");
        assertEquals("Hi there you are. ", e.toString());
        assertEquals(e.text.length(), e.cursor);
        assertFalse(e.composing());
    }

    @Test
    public void laterSpeechAddsOnlyNewWordsAfterBackspace() {
        Editor e = new Editor("");
        Dictation d = dictation(e);
        d.showPartial("hello world");
        d.deleteBackward();
        assertEquals("hello worl", e.toString());
        d.showPartial("hello world how are");
        assertEquals("hello worl how are", e.toString());
        finish(d, e, "hello world how are you");
        assertEquals("hello worl how are you ", e.toString());
    }

    @Test
    public void laterSpeechAddsOnlyNewWordsAfterSpace() {
        Editor e = new Editor("");
        Dictation d = dictation(e);
        d.showPartial("hello");
        d.insertSpace();
        assertEquals("hello ", e.toString());
        d.showPartial("hello there");
        assertEquals("hello there", e.toString());
        finish(d, e, "hello there");
        assertEquals("hello there ", e.toString());
    }

    @Test
    public void extraKeyDuringDictationIsNotRepeated() {
        Editor e = new Editor("");
        Dictation d = dictation(e);
        d.showPartial("hello");
        d.onExtraKey(ExtraKeys.text(","));
        assertEquals("hello,", e.toString());
        // The model writes the comma too: it is not typed twice.
        d.showPartial("hello, world");
        assertEquals("hello, world", e.toString());
        finish(d, e, "hello, world");
        assertEquals("hello, world ", e.toString());
    }

    @Test
    public void segmentsAroundAKeyAreSpaced() {
        Editor e = new Editor("");
        Dictation d = dictation(e);
        // A batch recording cut at the comma key: text, key, text.
        finish(d, e, "hello there");
        d.onExtraKey(ExtraKeys.text(","));
        finish(d, e, "how are you");
        assertEquals("hello there, how are you ", e.toString());
        // A silent segment adds nothing.
        finish(d, e, "");
        assertEquals("hello there, how are you ", e.toString());
    }

    @Test
    public void finalTextWithoutLiveText() {
        Editor e = new Editor("hello");
        Dictation d = dictation(e);
        finish(d, e, "world");
        assertEquals("hello world ", e.toString());
        // Spoken punctuation after a pause joins the text before it.
        finish(d, e, "?");
        assertEquals("hello world? ", e.toString());
    }

    @Test
    public void nothingRecognized() {
        Editor e = new Editor("Hi");
        Dictation d = dictation(e);
        d.showPartial("um");
        assertNull(d.finalText(" "));
        assertEquals("Hi", e.toString());
        assertNull(d.finalText(null));
        // Recognized, but the text rules leave nothing.
        Dictation stripped = new Dictation(null, () -> e, () -> true,
                () -> new TextRules(TextRules.FIRST_UNCHANGED, ".", "", Collections.<TextRules.Rule>emptyList()));
        assertEquals("", stripped.finalText("."));
        assertEquals("Hi", e.toString());
    }

    @Test
    public void cancelRemovesLiveText() {
        Editor e = new Editor("Hi");
        Dictation d = dictation(e);
        d.showPartial("there");
        d.clearComposing();
        assertEquals("Hi", e.toString());
        // The next recording starts fresh.
        d.showPartial("again");
        assertEquals("Hi again", e.toString());
    }

    @Test
    public void extraKeysAndDeleteWord() {
        Editor e = new Editor("say hello ");
        Dictation d = dictation(e);
        d.onExtraKey(ExtraKeys.DELETE_WORD);
        assertEquals("say", e.toString());
        d.onExtraKey(ExtraKeys.text("("));
        assertEquals("say (", e.toString());
        d.onExtraKey(ExtraKeys.NEWLINE);
        assertEquals("say (\n", e.toString());
        d.onExtraKey(ExtraKeys.BACKSPACE);
        d.onExtraKey(ExtraKeys.SPACE);
        assertEquals("say ( ", e.toString());
    }

    @Test
    public void shiftChangesLastWordDuringLiveText() {
        Editor e = new Editor("");
        Dictation d = dictation(e);
        d.showPartial("Ask maria");
        d.onExtraKey(ExtraKeys.SHIFT);
        assertEquals("Ask Maria", e.toString());
        d.showPartial("Ask maria about it");
        assertEquals("Ask Maria about it", e.toString());
    }

    @Test
    public void noConnectionNeverCrashes() {
        Dictation d = dictation(null);
        d.showPartial("hello");
        d.deleteBackward();
        d.insertSpace();
        for (String key : new String[] {ExtraKeys.SPACE, ExtraKeys.BACKSPACE, ExtraKeys.NEWLINE,
                ExtraKeys.DELETE_WORD, ExtraKeys.SHIFT, ExtraKeys.text(".")}) {
            d.onExtraKey(key);
        }
        d.keepLive();
        d.clearComposing();
        assertEquals("hello ", d.finalText("hello"));
        assertNull(d.finalText(null));
    }

    @Test
    public void emptyEditorNeverCrashes() {
        for (Editor e : new Editor[] {new Editor(""), new NullReads()}) {
            Dictation d = dictation(e);
            d.deleteBackward();
            d.onExtraKey(ExtraKeys.DELETE_WORD);
            d.onExtraKey(ExtraKeys.SHIFT);
            finish(d, e, "?");
            d.onExtraKey(ExtraKeys.text(")"));
            d.onExtraKey(ExtraKeys.text("("));
            d.showPartial("");
            d.showPartial("hi");
            d.keepLive();
            finish(d, e, "hi there");
            d.clearComposing();
        }
    }

    @Test
    public void micFailedOnlyForStatusesOfAMicThatNeverOpened() {
        assertTrue(Dictation.micFailed("Error: failed to open microphone: busy"));
        assertTrue(Dictation.micFailed("Error: no microphone available. Check permissions."));
        assertFalse(Dictation.micFailed("Error: Model failed to load"));
        assertFalse(Dictation.micFailed("Listening..."));
        assertFalse(Dictation.micFailed(null));
    }

    @Test
    public void pendingTextGoesOnlyToTheSameAppSoonAfter() {
        assertTrue(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 1000 + Dictation.PENDING_TEXT_MS, false));
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, "org.bank", 1001, false));
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 1001 + Dictation.PENDING_TEXT_MS, false));
        assertFalse(Dictation.mayFlushPending(null, 1000, "org.chat", 1001, false));
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, null, 1001, false));
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 999, false));
    }

    @Test
    public void pendingTextIsDroppedAtAnotherAppsFieldWithKeepListeningOff() {
        assertTrue(Dictation.dropPending(1000, 1001, false));
        assertTrue(Dictation.dropPending(1000, 1000 + Dictation.KEEP_LISTENING_PENDING_MS, false));
    }

    @Test
    public void keepListeningKeepsPendingTextTenMinutesForItsOwnApp() {
        long tenMinutes = Dictation.KEEP_LISTENING_PENDING_MS;
        assertEquals(600_000, tenMinutes);
        assertTrue(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 1001 + Dictation.PENDING_TEXT_MS, true));
        assertTrue(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 1000 + tenMinutes, true));
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, "org.chat", 1001 + tenMinutes, true));
        // Never into another app's field, but kept for the return.
        assertFalse(Dictation.mayFlushPending("org.chat", 1000, "org.bank", 1001, true));
        assertFalse(Dictation.dropPending(1000, 1001, true));
        assertFalse(Dictation.dropPending(1000, 1000 + tenMinutes, true));
        assertTrue(Dictation.dropPending(1000, 1001 + tenMinutes, true));
    }

    @Test
    public void resultGoesOnlyToTheAppOfTheRecording() {
        assertTrue(Dictation.sameApp("org.chat", "org.chat"));
        assertFalse(Dictation.sameApp("org.chat", "org.bank"));
        assertFalse(Dictation.sameApp(null, "org.chat"));
        assertFalse(Dictation.sameApp("org.chat", null));
    }

    @Test
    public void noTextMessageMapsTheNativeReasons() {
        assertEquals(R.string.no_text_silence, Dictation.noTextMessage(1));
        assertEquals(R.string.no_text_model, Dictation.noTextMessage(2));
        assertEquals(R.string.no_text_filtered, Dictation.noTextMessage(3));
        assertEquals(R.string.no_text_failed, Dictation.noTextMessage(4));
        assertEquals(0, Dictation.noTextMessage(0));
        assertEquals(0, Dictation.noTextMessage(5));
    }

    @Test
    public void joinSpacesPiecesAsCommitDoes() {
        assertEquals("hello", Dictation.join("", " hello "));
        assertEquals("hello world", Dictation.join("hello", "world"));
        assertEquals("hello, world", Dictation.join("hello", ", world"));
        assertEquals("(hello", Dictation.join("(", "hello"));
        assertEquals("hello", Dictation.join("hello", " "));
        assertEquals("hello", Dictation.join("hello", null));
    }

    @Test
    public void piecesJoinAsThePanelCommitsThem() {
        String[] pieces = {"So the plan", ", I think", "is good.", "", "Yes"};
        Editor e = new Editor("");
        Dictation d = dictation(e);
        String joined = "";
        for (String piece : pieces) {
            finish(d, e, piece);
            joined = Dictation.join(joined, piece);
        }
        assertEquals("So the plan, I think is good. Yes", joined);
        assertEquals(joined, e.text.toString().trim());
    }
}
