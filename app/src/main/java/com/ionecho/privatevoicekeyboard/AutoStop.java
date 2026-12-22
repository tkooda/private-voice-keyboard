package com.ionecho.privatevoicekeyboard;

/**
 * The "Auto-stop after silence" times: value files holding the seconds of
 * silence after speech that end a recording, or "never".
 */
final class AutoStop {

    /** The keyboard's time: seconds; absent = never. */
    static final String KEYBOARD = "auto_stop_keyboard";
    static final int KEYBOARD_DEFAULT = 0;
    /** The time of voice input in other apps: seconds or "never"; absent = 3. */
    static final String OTHER = "auto_stop_other";
    static final int OTHER_DEFAULT = 3;

    /** The times of the pick list in seconds, in order; 0 = never. */
    static final int[] CHOICES = {1, 2, 3, 5, 10, 0};
    private static final String NEVER = "never";

    private AutoStop() {}

    /**
     * The position in CHOICES of a stored value. A missing or invalid value
     * gives the position of {@code defaultSeconds}.
     */
    static int index(String stored, int defaultSeconds) {
        int fallback = 0;
        for (int i = 0; i < CHOICES.length; i++) {
            if (text(CHOICES[i]).equals(stored)) return i;
            if (CHOICES[i] == defaultSeconds) fallback = i;
        }
        return fallback;
    }

    /** The time of a stored value in milliseconds; 0 = never. */
    static int millis(String stored, int defaultSeconds) {
        return CHOICES[index(stored, defaultSeconds)] * 1000;
    }

    /** The value to store for the choice at {@code index}; "" (no file) for the default. */
    static String value(int index, int defaultSeconds) {
        return CHOICES[index] == defaultSeconds ? "" : text(CHOICES[index]);
    }

    private static String text(int seconds) {
        return seconds == 0 ? NEVER : Integer.toString(seconds);
    }
}
