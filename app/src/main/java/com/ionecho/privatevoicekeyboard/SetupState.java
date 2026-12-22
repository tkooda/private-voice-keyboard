package com.ionecho.privatevoicekeyboard;

/**
 * The Setup card of the main screen: the state of each of its five steps and
 * how the card shows. The steps are 1 speech model, 2 microphone, 3 keyboard
 * enabled, 4 keyboard chosen (counts only while the keyboard is enabled) and
 * 5 voice input for other apps (optional, the only one that can be skipped).
 */
final class SetupState {

    static final int STEPS = 5;
    /** The index of step 5, voice input for other apps. */
    static final int VOICE = 4;

    /** A step is done, the current one (the first that is not done and not skipped), later, or skipped. */
    static final int DONE = 0;
    static final int CURRENT = 1;
    static final int LATER = 2;
    static final int SKIPPED = 3;

    /** The card shows all steps, one "Setup complete" line, or nothing. */
    static final int CARD_STEPS = 0;
    static final int CARD_COMPLETE = 1;
    static final int CARD_HIDDEN = 2;

    private final int[] steps = new int[STEPS];
    /** How the card shows. */
    final int card;
    /** Step 2 shows "Microphone blocked.": the permission is missing and Android will not ask again. */
    final boolean micBlocked;
    /** The Try it card shows: a model is ready (step 1) and the keyboard is enabled (step 3). */
    final boolean tryIt;

    SetupState(boolean model, boolean micGranted, boolean micBlocked, boolean keyboardEnabled,
            boolean keyboardChosen, boolean voiceDefault, boolean voiceSkipped, boolean hidden) {
        keyboardChosen = keyboardChosen && keyboardEnabled;
        boolean[] done = {model, micGranted, keyboardEnabled, keyboardChosen, voiceDefault};
        boolean hasCurrent = false;
        for (int i = 0; i < STEPS; i++) {
            if (done[i]) {
                steps[i] = DONE;
            } else if (i == VOICE && voiceSkipped) {
                steps[i] = SKIPPED;
            } else if (!hasCurrent) {
                steps[i] = CURRENT;
                hasCurrent = true;
            } else {
                steps[i] = LATER;
            }
        }
        // "Hide" holds while steps 1-4 are done; step 5 is optional.
        boolean required = model && micGranted && keyboardEnabled && keyboardChosen;
        if (!required || (!hidden && hasCurrent)) {
            card = CARD_STEPS;
        } else {
            card = hidden ? CARD_HIDDEN : CARD_COMPLETE;
        }
        this.micBlocked = micBlocked && !micGranted;
        tryIt = model && keyboardEnabled;
    }

    /**
     * Whether a denied mic request means Android will not ask again. A
     * dismissed dialog also reports a denial, with no rationale before or
     * after; only a denial that ends the rationale (the second deny) blocks.
     */
    static boolean micBlockedAfterDenial(boolean rationaleBefore, boolean rationaleAfter) {
        return rationaleBefore && !rationaleAfter;
    }

    /** The state of the step at {@code index}, 0 for step 1. */
    int step(int index) {
        return steps[index];
    }
}
