package com.ionecho.privatevoicekeyboard;

/**
 * The Setup card of the main screen: the state of each of its six steps and
 * how the card shows. The steps are 1 download a speech model, 2 import it
 * (both done once any model exists), 3 microphone, 4 keyboard enabled,
 * 5 keyboard chosen (counts only while the keyboard is enabled) and 6 voice
 * input for other apps (optional, the only one that can be skipped).
 */
final class SetupState {

    static final int STEPS = 6;
    /** The index of step 2, import the model. */
    static final int IMPORT = 1;
    /** The index of step 6, voice input for other apps. */
    static final int VOICE = 5;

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
    /** Step 3 shows "Microphone blocked.": the permission is missing and Android will not ask again. */
    final boolean micBlocked;
    /** The Try it card shows: a model is ready (steps 1-2) and the keyboard is enabled (step 4). */
    final boolean tryIt;

    SetupState(boolean model, boolean micGranted, boolean micBlocked, boolean keyboardEnabled,
            boolean keyboardChosen, boolean voiceDefault, boolean voiceSkipped, boolean hidden) {
        keyboardChosen = keyboardChosen && keyboardEnabled;
        boolean[] done = {model, model, micGranted, keyboardEnabled, keyboardChosen, voiceDefault};
        boolean hasCurrent = false;
        for (int i = 0; i < STEPS; i++) {
            if (done[i]) {
                steps[i] = DONE;
            } else if (i == VOICE && voiceSkipped) {
                steps[i] = SKIPPED;
            } else if (!hasCurrent || (i == IMPORT && steps[0] == CURRENT)) {
                // Import is current with Download: a file downloaded before needs no step 1.
                steps[i] = CURRENT;
                hasCurrent = true;
            } else {
                steps[i] = LATER;
            }
        }
        // "Hide" holds while steps 1-5 are done; step 6 is optional.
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
     * The Your models card and its "+ Import model" button show once a model
     * exists, or while an import shows its row; before that, Setup steps 1-2 lead.
     */
    static boolean showModels(boolean model, boolean importRow) {
        return model || importRow;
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
