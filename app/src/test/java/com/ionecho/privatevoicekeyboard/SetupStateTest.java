package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SetupStateTest {

    private static final boolean Y = true;
    private static final boolean N = false;

    /** The step states in order: D done, C current, L later, S skipped. */
    private static String steps(SetupState s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < SetupState.STEPS; i++) {
            sb.append("DCLS".charAt(s.step(i)));
        }
        return sb.toString();
    }

    // Arguments: model, mic granted, mic blocked, keyboard enabled, keyboard
    // chosen, voice default, voice skipped, hidden.

    @Test
    public void onlyASecondDenialBlocksTheMic() {
        // The first dialog dismissed (tap outside, Back): Android asks again.
        assertFalse(SetupState.micBlockedAfterDenial(N, N));
        // The first denial: Android shows a rationale and asks again.
        assertFalse(SetupState.micBlockedAfterDenial(N, Y));
        // The second denial: no rationale any more, Android will not ask.
        assertTrue(SetupState.micBlockedAfterDenial(Y, N));
        // The second dialog dismissed.
        assertFalse(SetupState.micBlockedAfterDenial(Y, Y));
    }

    @Test
    public void nothingDone() {
        SetupState s = new SetupState(N, N, N, N, N, N, N, N);
        assertEquals("CLLLL", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
        assertFalse(s.micBlocked);
    }

    @Test
    public void stepsInOrder() {
        assertEquals("DCLLL", steps(new SetupState(Y, N, N, N, N, N, N, N)));
        assertEquals("DDCLL", steps(new SetupState(Y, Y, N, N, N, N, N, N)));
        assertEquals("DDDCL", steps(new SetupState(Y, Y, N, Y, N, N, N, N)));
        SetupState s = new SetupState(Y, Y, N, Y, Y, N, N, N);
        assertEquals("DDDDC", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
    }

    @Test
    public void doneStepAfterTheCurrentOneStaysDone() {
        // Microphone allowed before any model was imported.
        assertEquals("CDLLL", steps(new SetupState(N, Y, N, N, N, N, N, N)));
        assertEquals("CDDDD", steps(new SetupState(N, Y, N, Y, Y, Y, N, N)));
    }

    @Test
    public void allDoneCollapses() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, Y, N, N);
        assertEquals("DDDDD", steps(s));
        assertEquals(SetupState.CARD_COMPLETE, s.card);
    }

    @Test
    public void skipCollapsesAndUnskipReopens() {
        SetupState skipped = new SetupState(Y, Y, N, Y, Y, N, Y, N);
        assertEquals("DDDDS", steps(skipped));
        assertEquals(SetupState.CARD_COMPLETE, skipped.card);

        SetupState unskipped = new SetupState(Y, Y, N, Y, Y, N, N, N);
        assertEquals("DDDDC", steps(unskipped));
        assertEquals(SetupState.CARD_STEPS, unskipped.card);
    }

    @Test
    public void doneVoiceStepIsNotSkipped() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, Y, Y, N);
        assertEquals("DDDDD", steps(s));
        assertEquals(SetupState.CARD_COMPLETE, s.card);
    }

    @Test
    public void skippedStepStaysSkippedWhileAnEarlierStepIsOpen() {
        SetupState s = new SetupState(Y, N, N, Y, Y, N, Y, N);
        assertEquals("DCDDS", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
        assertEquals("DCLLS", steps(new SetupState(Y, N, N, N, N, N, Y, N)));
    }

    @Test
    public void hideHidesACompleteCard() {
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, Y, N, Y).card);
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, N, Y, Y).card);
    }

    @Test
    public void hiddenCardStaysHiddenWhenOnlyTheOptionalStepRegresses() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, N, N, Y);
        assertEquals("DDDDC", steps(s));
        assertEquals(SetupState.CARD_HIDDEN, s.card);
    }

    @Test
    public void hiddenCardShowsAgainWhenARequiredStepRegresses() {
        SetupState noModel = new SetupState(N, Y, N, Y, Y, Y, N, Y);
        assertEquals("CDDDD", steps(noModel));
        assertEquals(SetupState.CARD_STEPS, noModel.card);

        SetupState noMic = new SetupState(Y, N, N, Y, Y, Y, N, Y);
        assertEquals("DCDDD", steps(noMic));
        assertEquals(SetupState.CARD_STEPS, noMic.card);

        SetupState notEnabled = new SetupState(Y, Y, N, N, N, N, Y, Y);
        assertEquals("DDCLS", steps(notEnabled));
        assertEquals(SetupState.CARD_STEPS, notEnabled.card);

        SetupState notChosen = new SetupState(Y, Y, N, Y, N, Y, N, Y);
        assertEquals("DDDCD", steps(notChosen));
        assertEquals(SetupState.CARD_STEPS, notChosen.card);
    }

    @Test
    public void hiddenCardHidesAgainOnceTheRegressedStepIsDone() {
        assertEquals(SetupState.CARD_STEPS, new SetupState(Y, N, N, Y, Y, Y, N, Y).card);
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, Y, N, Y).card);
    }

    @Test
    public void chosenKeyboardCountsOnlyWhileEnabled() {
        // Chosen once, then disabled: steps 3 and 4 are open again.
        SetupState s = new SetupState(Y, Y, N, N, Y, Y, N, Y);
        assertEquals("DDCLD", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
    }

    @Test
    public void micBlocked() {
        SetupState s = new SetupState(Y, N, Y, N, N, N, N, N);
        assertEquals("DCLLL", steps(s));
        assertTrue(s.micBlocked);
        // The step that is not current keeps the flag; only step 2 shows it.
        assertTrue(new SetupState(N, N, Y, N, N, N, N, N).micBlocked);
    }

    @Test
    public void grantedMicIsNeverBlocked() {
        SetupState s = new SetupState(Y, Y, Y, N, N, N, N, N);
        assertEquals("DDCLL", steps(s));
        assertFalse(s.micBlocked);
    }

    @Test
    public void tryItNeedsModelAndKeyboardEnabled() {
        assertFalse(new SetupState(N, N, N, N, N, N, N, N).tryIt);
        assertFalse(new SetupState(Y, Y, N, N, N, N, N, N).tryIt);
        assertFalse(new SetupState(N, Y, N, Y, Y, Y, N, N).tryIt);
        assertTrue(new SetupState(Y, N, N, Y, N, N, N, N).tryIt);
        // Still shows when the Setup card is hidden.
        assertTrue(new SetupState(Y, Y, N, Y, Y, Y, N, Y).tryIt);
    }
}
