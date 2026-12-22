package com.ionecho.privatevoicekeyboard;

/**
 * The model test as a model's row shows it: whether it can run, when to stop
 * a slow test, the seconds left, and the texts and colors of the Speed,
 * Accuracy and Memory lines. The Memory text is ModelImport.sizeText(memKb *
 * 1024), like the file sizes.
 */
final class ModelTest {

    /** A test stops when it runs, or is projected to run, longer than this. */
    static final long STOP_MS = 10000;
    /** The progress in percent from which the run time is projected. */
    static final int PROJECT_PERCENT = 10;
    /** A test without a result this long after its start is given up. */
    static final long WATCHDOG_MS = 90000;

    /**
     * The errors of a test that did not run, which say nothing about the
     * model: another test runs, or a dictation holds the active model
     * (src/model_test.rs).
     */
    private static final String[] BUSY = {"a model test is already running",
            "the active model is in use"};

    /** Color classes of the measured lines. */
    static final int GREEN = 0;
    static final int ORANGE = 1;
    static final int RED = 2;

    private ModelTest() {}

    /** Whether a test error only says that the test could not run now. */
    static boolean isBusy(String error) {
        for (String busy : BUSY) {
            if (busy.equals(error)) return true;
        }
        return false;
    }

    /**
     * Whether there is the memory to test a model file of {@code fileSize}
     * bytes with {@code availMem} bytes free: 1.2 times its size + 150 MB.
     */
    static boolean enoughMemory(long availMem, long fileSize) {
        return availMem >= fileSize + fileSize / 5 + 150 * ModelImport.MB;
    }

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
     * A running test as its row follows it: timed from its first progress
     * report, stopped once when {@link #shouldStop} says so, and given up
     * WATCHDOG_MS after its start when no result came.
     */
    static final class Run {
        /** The model file under test. */
        final String path;
        private final long startMs;
        /** When the first progress came, or -1: the timed run starts then. */
        private long firstMs = -1;
        private int percent = -1;
        private boolean stopping;

        Run(String path, long nowMs) {
            this.path = path;
            startMs = nowMs;
        }

        /** A progress report at {@code nowMs}; true when the test must stop now. */
        boolean progress(int percent, long nowMs) {
            if (firstMs < 0) firstMs = nowMs;
            this.percent = percent;
            return stopNow(nowMs);
        }

        /** True once, when the timed run reaches the stop decision. */
        boolean stopNow(long nowMs) {
            if (stopping || firstMs < 0 || !shouldStop(percent, nowMs - firstMs)) return false;
            stopping = true;
            return true;
        }

        /** Whether WATCHDOG_MS passed since the start. */
        boolean timedOut(long nowMs) {
            return nowMs - startMs > WATCHDOG_MS;
        }

        /** The percent of the clip done; -1 before the run and for a batch model. */
        int percent() {
            return percent;
        }

        /**
         * The seconds left ({@link #remainingSeconds}; a model that reports
         * its percent streams), or -1 before the timed run.
         */
        long secondsLeft(long nowMs) {
            return firstMs < 0 ? -1 : remainingSeconds(percent >= 0, percent, nowMs - firstMs);
        }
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
