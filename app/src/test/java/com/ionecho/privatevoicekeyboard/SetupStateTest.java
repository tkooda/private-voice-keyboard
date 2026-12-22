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
        assertEquals("CCLLLL", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
        assertFalse(s.micBlocked);
    }

    @Test
    public void stepsInOrder() {
        assertEquals("DDCLLL", steps(new SetupState(Y, N, N, N, N, N, N, N)));
        assertEquals("DDDCLL", steps(new SetupState(Y, Y, N, N, N, N, N, N)));
        assertEquals("DDDDCL", steps(new SetupState(Y, Y, N, Y, N, N, N, N)));
        SetupState s = new SetupState(Y, Y, N, Y, Y, N, N, N);
        assertEquals("DDDDDC", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
    }

    @Test
    public void doneStepAfterTheCurrentOneStaysDone() {
        // Microphone allowed before any model was imported.
        assertEquals("CCDLLL", steps(new SetupState(N, Y, N, N, N, N, N, N)));
        assertEquals("CCDDDD", steps(new SetupState(N, Y, N, Y, Y, Y, N, N)));
    }

    @Test
    public void allDoneCollapses() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, Y, N, N);
        assertEquals("DDDDDD", steps(s));
        assertEquals(SetupState.CARD_COMPLETE, s.card);
    }

    @Test
    public void skipCollapsesAndUnskipReopens() {
        SetupState skipped = new SetupState(Y, Y, N, Y, Y, N, Y, N);
        assertEquals("DDDDDS", steps(skipped));
        assertEquals(SetupState.CARD_COMPLETE, skipped.card);

        SetupState unskipped = new SetupState(Y, Y, N, Y, Y, N, N, N);
        assertEquals("DDDDDC", steps(unskipped));
        assertEquals(SetupState.CARD_STEPS, unskipped.card);
    }

    @Test
    public void doneVoiceStepIsNotSkipped() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, Y, Y, N);
        assertEquals("DDDDDD", steps(s));
        assertEquals(SetupState.CARD_COMPLETE, s.card);
    }

    @Test
    public void skippedStepStaysSkippedWhileAnEarlierStepIsOpen() {
        SetupState s = new SetupState(Y, N, N, Y, Y, N, Y, N);
        assertEquals("DDCDDS", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
        assertEquals("DDCLLS", steps(new SetupState(Y, N, N, N, N, N, Y, N)));
    }

    @Test
    public void hideHidesACompleteCard() {
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, Y, N, Y).card);
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, N, Y, Y).card);
    }

    @Test
    public void hiddenCardStaysHiddenWhenOnlyTheOptionalStepRegresses() {
        SetupState s = new SetupState(Y, Y, N, Y, Y, N, N, Y);
        assertEquals("DDDDDC", steps(s));
        assertEquals(SetupState.CARD_HIDDEN, s.card);
    }

    @Test
    public void hiddenCardShowsAgainWhenARequiredStepRegresses() {
        SetupState noModel = new SetupState(N, Y, N, Y, Y, Y, N, Y);
        assertEquals("CCDDDD", steps(noModel));
        assertEquals(SetupState.CARD_STEPS, noModel.card);

        SetupState noMic = new SetupState(Y, N, N, Y, Y, Y, N, Y);
        assertEquals("DDCDDD", steps(noMic));
        assertEquals(SetupState.CARD_STEPS, noMic.card);

        SetupState notEnabled = new SetupState(Y, Y, N, N, N, N, Y, Y);
        assertEquals("DDDCLS", steps(notEnabled));
        assertEquals(SetupState.CARD_STEPS, notEnabled.card);

        SetupState notChosen = new SetupState(Y, Y, N, Y, N, Y, N, Y);
        assertEquals("DDDDCD", steps(notChosen));
        assertEquals(SetupState.CARD_STEPS, notChosen.card);
    }

    @Test
    public void hiddenCardHidesAgainOnceTheRegressedStepIsDone() {
        assertEquals(SetupState.CARD_STEPS, new SetupState(Y, N, N, Y, Y, Y, N, Y).card);
        assertEquals(SetupState.CARD_HIDDEN, new SetupState(Y, Y, N, Y, Y, Y, N, Y).card);
    }

    @Test
    public void chosenKeyboardCountsOnlyWhileEnabled() {
        // Chosen once, then disabled: steps 4 and 5 are open again.
        SetupState s = new SetupState(Y, Y, N, N, Y, Y, N, Y);
        assertEquals("DDDCLD", steps(s));
        assertEquals(SetupState.CARD_STEPS, s.card);
    }

    @Test
    public void micBlocked() {
        SetupState s = new SetupState(Y, N, Y, N, N, N, N, N);
        assertEquals("DDCLLL", steps(s));
        assertTrue(s.micBlocked);
        // The step that is not current keeps the flag; only step 3 shows it.
        assertTrue(new SetupState(N, N, Y, N, N, N, N, N).micBlocked);
    }

    @Test
    public void grantedMicIsNeverBlocked() {
        SetupState s = new SetupState(Y, Y, Y, N, N, N, N, N);
        assertEquals("DDDCLL", steps(s));
        assertFalse(s.micBlocked);
    }

    @Test
    public void downloadAndImportAreCurrentTogetherUntilAModelExists() {
        // Import is actionable at once, for a file downloaded before.
        assertEquals("CCLLLL", steps(new SetupState(N, N, N, N, N, N, N, N)));
        assertEquals("CCDLLL", steps(new SetupState(N, Y, N, N, N, N, N, N)));
        // Any model completes both.
        assertEquals("DDCLLL", steps(new SetupState(Y, N, N, N, N, N, N, N)));
    }

    @Test
    public void modelsCardShowsOnceAModelExistsOrAnImportRuns() {
        assertFalse(SetupState.showModels(N, N));
        assertTrue(SetupState.showModels(N, Y));
        assertTrue(SetupState.showModels(Y, N));
        assertTrue(SetupState.showModels(Y, Y));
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
