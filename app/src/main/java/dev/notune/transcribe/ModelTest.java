package dev.notune.transcribe;

/**
 * The model test as a model's row shows it: when to stop a slow test, the
 * seconds left, and the texts and colors of the Speed, Accuracy and Memory
 * lines. The Memory text is Formatter.formatShortFileSize(context, memKb *
 * 1024), like the file sizes.
 */
final class ModelTest {

    /** A test stops when it runs, or is projected to run, longer than this. */
    static final long STOP_MS = 10000;
    /** The progress in percent from which the run time is projected. */
    static final int PROJECT_PERCENT = 10;

    /** Color classes of the measured lines. */
    static final int GREEN = 0;
    static final int ORANGE = 1;
    static final int RED = 2;

    private ModelTest() {}

    /**
     * Whether to stop a running test: after STOP_MS, or from PROJECT_PERCENT
     * on when the projected run time exceeds STOP_MS. {@code percent} is -1
     * when the progress is not known (batch model).
     */
    static boolean shouldStop(int percent, long elapsedMs) {
        return elapsedMs > STOP_MS
                || (percent >= PROJECT_PERCENT && elapsedMs * 100 / percent > STOP_MS);
    }

    /**
     * Seconds left in a running test, rounded up: the projected rest of a
     * streaming run, at most the time left to STOP_MS; for a batch model, or
     * before any progress, the time left to STOP_MS.
     */
    static long remainingSeconds(boolean streaming, int percent, long elapsedMs) {
        long ms = Math.max(0, STOP_MS - elapsedMs);
        if (streaming && percent > 0) {
            ms = Math.min(ms, Math.max(0, elapsedMs * (100 - percent) / percent));
        }
        return (ms + 999) / 1000;
    }

    /**
     * The text of the Speed line for a clip of {@code words} words.
     * {@code speed} is R.string.model_speed ("%1$d words/s (%2$sx normal
     * speech)"); a stopped test reads {@code tooSlow} (R.string.model_too_slow),
     * or {@code tooSlowSpeed} (R.string.model_too_slow_speed, "Too slow: %1$s")
     * around the speed it measured.
     */
    static String speedText(ModelInfo info, int words, String speed, String tooSlow,
            String tooSlowSpeed) {
        long n = info.wordsPerSecond(words);
        String text = n < 0 ? null : String.format(speed, n, normalSpeech(n));
        if (!info.stopped) return text;
        return text == null ? tooSlow : String.format(tooSlowSpeed, text);
    }

    /** Words per second as a multiple of normal speech (2.5 words/s), one decimal unless whole. */
    private static String normalSpeech(long wordsPerSecond) {
        long tenths = wordsPerSecond * 4; // n / 2.5 = n * 0.4
        return tenths % 10 == 0 ? String.format("%d", tenths / 10)
                : String.format("%.1f", tenths / 10.0);
    }

    /**
     * The color of the Speed line, by audio time / run time: a streaming model
     * is green from 2.0 and orange from 1.3, a batch model green from 10 and
     * orange from 4. A stopped test is red.
     */
    static int speedColor(ModelInfo info) {
        if (info.stopped) return RED;
        long tenths = info.audioMs * 10; // compare audio / run in tenths
        long green = (info.streaming ? 20 : 100) * info.runMs;
        long orange = (info.streaming ? 13 : 40) * info.runMs;
        return tenths >= green ? GREEN : tenths >= orange ? ORANGE : RED;
    }

    /**
     * The text of the Accuracy line, or null when the line is left out (a
     * stopped test, or no reference text). {@code percent} is
     * Accuracy.percent of the transcript; {@code format} is
     * R.string.model_accuracy ("%1$d%%"), {@code notEnglish}
     * R.string.model_accuracy_na for a model without English.
     */
    static String accuracyText(ModelInfo info, int percent, String format, String notEnglish) {
        if (info.stopped) return null;
        if (!info.hasEnglish()) return notEnglish;
        return percent < 0 ? null : String.format(format, percent);
    }

    /** The color of the Accuracy line: green from 95%, orange from 85%. */
    static int accuracyColor(int percent) {
        return percent >= 95 ? GREEN : percent >= 85 ? ORANGE : RED;
    }

    /**
     * The color of the Memory line by the share of the device RAM
     * ({@code totalMem} bytes): green up to 15%, orange up to 30%.
     */
    static int memoryColor(long memKb, long totalMem) {
        long bytesTimes100 = memKb * 1024 * 100;
        return bytesTimes100 <= 15 * totalMem ? GREEN
                : bytesTimes100 <= 30 * totalMem ? ORANGE : RED;
    }
}
