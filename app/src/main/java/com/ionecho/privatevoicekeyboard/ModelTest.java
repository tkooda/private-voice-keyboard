package com.ionecho.privatevoicekeyboard;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The model test as a model's row shows it: whether it can run, when to give
 * up a hung test, the seconds left, and the texts and rating steps of the
 * Speed, Accuracy and RAM lines.
 */
final class ModelTest {

    /** The shortest run time the countdown expects of a test: {@link #estimateMs}. */
    static final long ESTIMATE_MS = 10000;
    /** The length in ms of the speech of the clips of the test clip (assets/bench_clip.wav). */
    static final long TEST_CLIP_MS = 51500;
    /*
     * A test runs to its end however slow the model is. Only a test without
     * a result max(WATCHDOG_MS, WATCHDOG_TIMES x its audio length +
     * WATCHDOG_EXTRA_MS) after its start is given up as hung
     * (watchdogMs; the test clip: 287.5 s).
     */
    static final long WATCHDOG_MS = 90000;
    static final long WATCHDOG_TIMES = 5;
    static final long WATCHDOG_EXTRA_MS = 30000;

    /**
     * The errors of a test that did not run, which say nothing about the
     * model: another test runs, or a dictation holds the active model
     * (src/model_test.rs).
     */
    private static final String[] BUSY = {ModelTest.TEST_RUNNING,
            "the active model is in use"};
    /** The busy error while the test before still ends: the test waits and runs again. */
    static final String TEST_RUNNING = "a model test is already running";

    /*
     * The rating scales of the measured lines. Each has 5 steps, 0 (best) to
     * 4 (worst), with the words of R.array.rating_speed, rating_accuracy and
     * rating_memory. The models page of the website (site/js/fit.js) uses the
     * same words and the same memory limits.
     */

    /** Steps of a rating scale. */
    static final int STEPS = 5;
    /**
     * Speed (audio time / run time, in tenths) from which a streaming and a
     * batch model is Medium; Fast from 1.5 and Very fast from 3 times this.
     */
    private static final long STREAMING_MEDIUM = 20;
    private static final long BATCH_MEDIUM = 100;
    /** Speed (in tenths) from which a streaming and a batch model is Slow. */
    private static final long STREAMING_SLOW = 13;
    private static final long BATCH_SLOW = 40;
    /**
     * Lowest accuracy in percent of steps 0 to 3: Very high, High, Medium
     * and Fair; below is Low.
     */
    static final double[] ACCURACY_LIMITS = {95.5, 94.5, 93, 90};
    /**
     * Highest memory in percent of the device RAM of steps 0 to 3 (fit.js
     * SIZE_LIMITS); more is Too big.
     */
    static final int[] MEMORY_LIMITS = {5, 10, 15, 30};

    /** The error of a test the watchdog gave up, and of a test whose audio could not be read. */
    static final String TIMEOUT = "the model test timed out";
    static final String NO_AUDIO = "the test audio could not be read";

    private ModelTest() {}

    /** Whether a test error only says that the test could not run now. */
    static boolean isBusy(String error) {
        for (String busy : BUSY) {
            if (busy.equals(error)) return true;
        }
        return false;
    }

    /**
     * The string after "Test failed" of a test that measured nothing for a
     * reason not of the model: a busy error, the watchdog or unreadable test
     * audio; 0 for any other error.
     */
    static int failNote(String error) {
        if (isBusy(error)) return R.string.model_test_busy;
        if (TIMEOUT.equals(error)) return R.string.model_test_timeout;
        if (NO_AUDIO.equals(error)) return R.string.model_test_no_audio;
        return 0;
    }

    /** Whether a note of a model row is a {@link #failNote}. */
    static boolean isFailNote(int note) {
        return note == R.string.model_test_busy || note == R.string.model_test_timeout
                || note == R.string.model_test_no_audio;
    }

    /** The status code at the end of an engine error: "... gguf load error (status 4)". */
    private static final Pattern STATUS = Pattern.compile("\\(status (\\d+)\\)$");

    /**
     * The string of the reason under "Can't load this model", from the error
     * of the test and the header of the model file (null: not a GGUF file)
     * of {@code fileSize} bytes; 0 when no reason is known. A model file the
     * engine rejects whole is of a type it can't load, with the text of
     * {@link #modelType}; a cut or unreadable one is damaged.
     */
    static int loadReason(String error, GgufInfo header, long fileSize) {
        Matcher m = STATUS.matcher(error != null ? error : "");
        if (!m.find()) return 0;
        switch (m.group(1)) {
            case "4": // TRANSCRIBE_ERR_GGUF
            case "5": // TRANSCRIBE_ERR_UNSUPPORTED_ARCH
            case "6": // TRANSCRIBE_ERR_UNSUPPORTED_VARIANT
                if (header == null || fileSize < header.minSize) return R.string.model_reason_damaged;
                return modelType(header).isEmpty() ? 0 : R.string.model_reason_type;
            case "7": // TRANSCRIBE_ERR_OOM
                return R.string.model_reason_memory;
            default:
                return 0;
        }
    }

    /** The model type a reason names: the variant, else the architecture. */
    static String modelType(GgufInfo header) {
        return header.variant.isEmpty() ? header.architecture : header.variant;
    }

    /**
     * Whether there is the memory to test a model file of {@code fileSize}
     * bytes with {@code availMem} bytes free: 1.2 times its size + 150 MB.
     */
    static boolean enoughMemory(long availMem, long fileSize) {
        return availMem >= estimatedMem(fileSize);
    }

    /**
     * The run time the countdown expects of a test of {@code audioMs} of
     * audio: ESTIMATE_MS, or the audio length when longer.
     */
    static long estimateMs(long audioMs) {
        return Math.max(ESTIMATE_MS, audioMs);
    }

    /**
     * The run time the countdown expects of a test of {@code audioMs} of
     * audio by a model of {@code times} x speech (measured, else estimated):
     * the audio length / times; without a speed, {@link #estimateMs}.
     */
    static long expectedMs(long audioMs, double times) {
        return times > 0 && !Double.isInfinite(times) ? Math.round(audioMs / times)
                : estimateMs(audioMs);
    }

    /** The time after its start at which a test of {@code audioMs} of audio is given up. */
    static long watchdogMs(long audioMs) {
        return Math.max(WATCHDOG_MS, WATCHDOG_TIMES * audioMs + WATCHDOG_EXTRA_MS);
    }

    /** {@link #remainingSeconds(boolean, int, long, long)} at ESTIMATE_MS. */
    static long remainingSeconds(boolean streaming, int percent, long elapsedMs) {
        return remainingSeconds(streaming, percent, elapsedMs, ESTIMATE_MS);
    }

    /**
     * Seconds left in a running test, rounded up: the projected rest of a
     * streaming run; for a batch model, or before any progress, the time
     * left to {@code estimateMs}.
     */
    static long remainingSeconds(boolean streaming, int percent, long elapsedMs, long estimateMs) {
        long ms = streaming && percent > 0
                ? elapsedMs * (100 - percent) / percent : estimateMs - elapsedMs;
        return (Math.max(0, ms) + 999) / 1000;
    }

    /**
     * The value of the Speed line, with its rating word {@code rating} and
     * the audio time per run time N ("3.6x"). A streaming model reads
     * {@code live} (R.string.model_speed_live, "%1$s (%2$sx speech)"); a batch
     * model {@code wait} (R.string.model_speed_wait, "%1$s (%2$sx, %3$ss
     * wait / 30s)"), the wait 30 / N. A stopped test reads {@code tooSlow}
     * (R.string.model_too_slow), or {@code tooSlowSpeed}
     * (R.string.model_too_slow_speed, "Too slow: %1$s") around the "0.8x" it
     * measured. N of a disturbed run follows "~": "~3.6x".
     */
    static String speedText(ModelInfo info, String rating, String live, String wait,
            String tooSlow, String tooSlowSpeed) {
        double times = info.times();
        String n = (info.disturbed ? "~" : "") + decimal(times);
        if (info.stopped) {
            return times > 0 ? String.format(tooSlowSpeed, n + "x") : tooSlow;
        }
        if (info.streaming) return String.format(live, rating, n);
        return String.format(wait, rating, n, (info.disturbed ? "~" : "") + decimal(30 / times));
    }

    /**
     * The least share of its CPU a run must get to measure the speed of its
     * model: process CPU time over run time x threads. Below it, other apps,
     * the system or a slow core took much of the CPU the threads waited for:
     * a run whose test threads got less than 75% of the expected CPU time
     * counts as disturbed.
     */
    static final double MIN_CPU_SHARE = 0.75;

    /**
     * Whether a run of {@code runMs} with {@code threads} threads got less
     * than {@link #MIN_CPU_SHARE} of that CPU in {@code cpuMs} of process CPU
     * time; false when one of them is not known (below 0, or 0 for the run
     * or the threads).
     */
    static boolean cpuStarved(long cpuMs, long runMs, long threads) {
        if (cpuMs < 0 || runMs <= 0 || threads <= 0) return false;
        return cpuMs < MIN_CPU_SHARE * runMs * threads;
    }

    /** A number with one decimal unless whole: "3.6", "4". */
    private static String decimal(double value) {
        long tenths = Math.round(value * 10);
        return tenths % 10 == 0 ? String.format("%d", tenths / 10)
                : String.format("%.1f", tenths / 10.0);
    }

    /**
     * The step of the Speed line, by audio time / run time: a streaming model
     * is Very fast from 6, Fast from 3, Medium from 2 and Slow from 1.3; a
     * batch model from 30, 15, 10 and 4. Slower, or a stopped test, is Very
     * slow.
     */
    static int speedLevel(ModelInfo info) {
        if (info.stopped) return STEPS - 1;
        long tenths = info.audioMs * 10; // compare audio / run in tenths
        long medium = (info.streaming ? STREAMING_MEDIUM : BATCH_MEDIUM) * info.runMs;
        long slow = (info.streaming ? STREAMING_SLOW : BATCH_SLOW) * info.runMs;
        return tenths >= 3 * medium ? 0 : 2 * tenths >= 3 * medium ? 1
                : tenths >= medium ? 2 : tenths >= slow ? 3 : 4;
    }

    /**
     * The value of the Accuracy line, or null when the line is left out (a
     * stopped test, or no reference text). {@code percent} is
     * Accuracy.percent of the transcript and {@code rating} its word;
     * {@code format} is R.string.model_accuracy ("%1$s (%2$s%%)", the
     * percent rounded, after "~" when {@code estimate}: a test of other
     * audio than the test audio now), {@code notEnglish}
     * R.string.model_accuracy_na for a model without English.
     */
    static String accuracyText(ModelInfo info, double percent, String rating, String format,
            String notEnglish, boolean estimate) {
        if (info.stopped) return null;
        if (!info.hasEnglish()) return notEnglish;
        return percent < 0 ? null
                : String.format(format, rating, (estimate ? "~" : "") + Math.round(percent));
    }

    /**
     * The rating steps of the Speed, Accuracy and RAM lines of a row, each -1
     * when it is not rated: no clip
     * text ({@code words} 0), no accuracy ({@code percent} below 0, a stopped
     * test or no English), or no memory ({@code totalMem} bytes 0).
     */
    static int[] lineLevels(ModelInfo info, int words, double percent, long totalMem) {
        return new int[] {
                words > 0 ? speedLevel(info) : -1,
                !info.stopped && info.hasEnglish() && percent >= 0 ? accuracyLevel(percent) : -1,
                info.memKb > 0 && totalMem > 0 ? memoryLevel(info.memKb, totalMem) : -1};
    }

    /**
     * The value of the RAM line: "289 MB", or GB with one decimal from 1000
     * MB, after its rating word {@code rating} as "Small (289 MB)"; the size
     * alone when {@code rating} is null.
     */
    static String ramText(long memKb, String rating) {
        return ramText(memKb, rating, false);
    }

    /** {@link #ramText(long, String)}, the size after "~" when {@code estimate}: "Small (~1.1 GB)". */
    static String ramText(long memKb, String rating, boolean estimate) {
        long mb = Math.round(memKb / 1024.0);
        String size = (estimate ? "~" : "")
                + (mb < 1000 ? mb + " MB" : String.format("%.1f GB", mb / 1024.0));
        return rating != null ? rating + " (" + size + ")" : size;
    }

    /*
     * The estimates of a model before its first measurement, from the model
     * file alone, as the models page of the website makes them
     * (site/js/fit.js memoryOf and xSpeech): RAM is 1.2 times the file size
     * + 150 MB; the speed in x speech is
     *   SPEED_C * score / (cost * archCost) * live factor
     * with score the device speed score (CAL_SCORE when not measured), cost
     * the file size in bytes * 8 / Q8_0_BITS (the weight count at Q8_0),
     * archCost 1 for the NON_AR archs and AR_COST for any other, and the
     * live factor STREAM_CACHE_AWARE for a streaming model (STREAM_BUFFERED
     * when its name says "unified"), 1 for a batch model. fit.js explains
     * the data behind the numbers.
     */
    private static final double SPEED_C = 1.2e8;
    private static final int CAL_SCORE = 27;
    private static final double Q8_0_BITS = 8.7;
    private static final int AR_COST = 4;
    private static final String[] NON_AR = {"parakeet", "sensevoice", "gigaam", "medasr",
            "granite_speech5_ctc", "granite_speech_nar"};
    private static final double STREAM_CACHE_AWARE = 0.6;
    private static final double STREAM_BUFFERED = 0.17;
    /** Architectures that stream; other models stream when their name says "streaming". */
    private static final String[] STREAMING_ARCHS = {"moonshine_streaming", "voxtral_realtime"};

    /** The estimated RAM in kB to run a model file of {@code fileSize} bytes. */
    static long estimatedMemKb(long fileSize) {
        return estimatedMem(fileSize) / 1024;
    }

    /** The estimated RAM in bytes to run a model file of {@code fileSize} bytes. */
    private static long estimatedMem(long fileSize) {
        return fileSize + fileSize / 5 + 150 * ModelImport.MB;
    }

    /**
     * Whether a model of architecture {@code arch} streams: a STREAMING_ARCHS
     * one, or one whose {@code name} (its name, variant and file name) says
     * "streaming".
     */
    static boolean estimatedStreaming(String arch, String name) {
        for (String a : STREAMING_ARCHS) {
            if (a.equals(arch)) return true;
        }
        return name != null && name.toLowerCase(Locale.ROOT).contains("streaming");
    }

    /**
     * The estimated speed in x speech of a model file of {@code fileSize}
     * bytes of architecture {@code arch} on a device of speed score
     * {@code score} (0: not measured), {@code name} as for
     * {@link #estimatedStreaming}; 0 for an empty file.
     */
    static double estimatedTimes(long fileSize, String arch, boolean streaming, String name,
            int score) {
        if (fileSize <= 0) return 0;
        boolean nonAr = false;
        for (String a : NON_AR) {
            if (a.equals(arch)) nonAr = true;
        }
        double cost = fileSize * 8 / Q8_0_BITS * (nonAr ? 1 : AR_COST);
        double live = !streaming ? 1 : name != null
                && name.toLowerCase(Locale.ROOT).contains("unified")
                ? STREAM_BUFFERED : STREAM_CACHE_AWARE;
        return SPEED_C * (score > 0 ? score : CAL_SCORE) / cost * live;
    }

    /** The step of the Speed line of an estimated speed {@code times}, as {@link #speedLevel(ModelInfo)}. */
    static int speedLevel(double times, boolean streaming) {
        double tenths = times * 10;
        double medium = streaming ? STREAMING_MEDIUM : BATCH_MEDIUM;
        double slow = streaming ? STREAMING_SLOW : BATCH_SLOW;
        return tenths >= 3 * medium ? 0 : 2 * tenths >= 3 * medium ? 1
                : tenths >= medium ? 2 : tenths >= slow ? 3 : 4;
    }

    /**
     * A model card to sort: its accuracy percent (NaN without a measured
     * accuracy), its speed (audio time / run time, 0 if unknown), its memory
     * in KB (0 if unknown) and its import time.
     */
    static final class Rank {
        final String name;
        final double percent;
        final double times;
        final long memKb;
        final long added;

        Rank(String name, double percent, double times, long memKb, long added) {
            this.name = name;
            this.percent = percent;
            this.times = times;
            this.memKb = memKb;
            this.added = added;
        }
    }

    /**
     * The order of the model cards: the higher accuracy first, then the
     * higher speed, then the lower memory (unknown last); the ones without
     * an accuracy last; else the earlier import, then the name.
     */
    static final Comparator<Rank> CARD_ORDER = (a, b) -> {
        boolean na = Double.isNaN(a.percent);
        boolean nb = Double.isNaN(b.percent);
        if (na != nb) return na ? 1 : -1;
        if (!na) {
            if (a.percent != b.percent) return Double.compare(b.percent, a.percent);
            if (a.times != b.times) return Double.compare(b.times, a.times);
            long ma = a.memKb > 0 ? a.memKb : Long.MAX_VALUE;
            long mb = b.memKb > 0 ? b.memKb : Long.MAX_VALUE;
            if (ma != mb) return Long.compare(ma, mb);
        }
        if (a.added != b.added) return Long.compare(a.added, b.added);
        return a.name.compareTo(b.name);
    };

    /**
     * The card order kept while models come and go: the cards of {@code order}
     * that are still in {@code current} keep their places, and the new ones
     * follow in import order.
     */
    static List<String> keepOrder(List<String> order, List<Rank> current) {
        List<String> out = new ArrayList<>();
        List<Rank> added = new ArrayList<>();
        for (Rank rank : current) {
            if (!order.contains(rank.name)) added.add(rank);
        }
        for (String name : order) {
            for (Rank rank : current) {
                if (rank.name.equals(name)) out.add(name);
            }
        }
        added.sort((a, b) -> a.added != b.added ? Long.compare(a.added, b.added)
                : a.name.compareTo(b.name));
        for (Rank rank : added) out.add(rank.name);
        return out;
    }

    /**
     * The value of the Speed line of an estimated speed {@code times}, as
     * {@link #speedText} with "~" before the number: "Medium (~2.3x speech)".
     */
    static String estimatedSpeedText(double times, boolean streaming, String rating, String live,
            String wait) {
        if (streaming) return String.format(live, rating, "~" + decimal(times));
        return String.format(wait, rating, "~" + decimal(times), "~" + decimal(30 / times));
    }

    /** The step of the Accuracy line by ACCURACY_LIMITS. */
    static int accuracyLevel(double percent) {
        int i = 0;
        while (i < ACCURACY_LIMITS.length && percent < ACCURACY_LIMITS[i]) i++;
        return i;
    }

    /**
     * Whether a model card shows no clean result, so Test missing tests it:
     * no result {@code info}, a failed test ({@code failed}: its red note),
     * a run that something slowed, or a result of other test audio than
     * {@code audio} now (Recording.testAudio).
     */
    static boolean missing(ModelInfo info, boolean failed, String audio) {
        return info == null || failed || info.disturbed || !ModelInfo.onAudio(info, audio);
    }

    /** The number of words of the texts {@code texts} in {@code language}, counted by Accuracy.words. */
    static int words(String language, List<String> texts) {
        int words = 0;
        for (String text : texts) words += Accuracy.words(language, text);
        return words;
    }

    /**
     * The reference texts of the test audio of the result {@code info}: the
     * sentences {@code script} of My recording, else the clips
     * {@code testClip} of the test clip.
     */
    static List<String> references(ModelInfo info, List<String> testClip, List<String> script) {
        return info.audio.isEmpty() ? testClip : script;
    }

    /**
     * The accuracy in percent ({@link Accuracy#percent(String, List)}) of a
     * test of several clips in {@code language}: {@code text} holds their
     * transcripts separated by tabs, in the order of {@code references}; a
     * missing one is empty.
     */
    static double clipsPercent(String language, List<String> references, String text) {
        return Accuracy.percent(language, clips(references, text));
    }

    /**
     * The accuracy in percent of test result {@code info}, -1 when none, as
     * the errors dialog scores it: its transcript against the clips
     * {@code testClip} of the test clip, or against the recorded sentences
     * {@code sentences} when its audio is the recording {@code recording}
     * now. A result of other audio keeps its stored accuracy; a result of
     * an earlier test clip, of another length, is not rated. A scorer
     * fault keeps the stored accuracy.
     */
    static double accuracyPercent(ModelInfo info, List<String> testClip, String recording,
            List<String> sentences) {
        try {
            if (info.audio.isEmpty()) {
                return info.audioMs == TEST_CLIP_MS
                        ? clipsPercent(Languages.ENGLISH, testClip, info.text) : -1;
            }
            return info.audio.equals(recording)
                    ? clipsPercent(Recording.language(info.audio), sentences, info.text)
                    : info.accuracy;
        } catch (RuntimeException e) {
            return info.accuracy;
        }
    }

    /** The {reference, transcript} pairs of a test of several clips, as {@link #clipsPercent} pairs them. */
    private static List<String[]> clips(List<String> references, String text) {
        String[] texts = text.split("\t", -1);
        List<String[]> clips = new ArrayList<>();
        for (int i = 0; i < references.size(); i++) {
            clips.add(new String[] {references.get(i), i < texts.length ? texts[i] : ""});
        }
        return clips;
    }

    /**
     * The text of the Accuracy errors dialog of a test of several clips, by
     * the alignment of {@link #clipsPercent}: for each clip with errors its
     * heading of {@code headings}, then one line per error: "9:30 -> nine
     * thirty (50%)" with the credit of the words, {@code missing} ("missing:
     * %1$s") of a missing word, {@code extra} ("extra: %1$s") of an extra
     * one. Clips are separated by an empty line; {@code none} when no clip
     * has errors.
     */
    static String errorsText(String language, List<String> references, String text,
            List<String> headings, String missing, String extra, String none) {
        List<String[]> clips = clips(references, text);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < clips.size(); i++) {
            StringBuilder lines = new StringBuilder();
            for (Accuracy.Op op : Accuracy.ops(language, clips.get(i)[0], clips.get(i)[1])) {
                if (op.cost <= 0) continue;
                lines.append('\n').append(op.hyp.isEmpty() ? String.format(missing, op.ref)
                        : op.ref.isEmpty() ? String.format(extra, op.hyp)
                        : op.ref + " -> " + op.hyp + " ("
                                + Math.round(100 * (1 - op.cost / op.words)) + "%)");
            }
            if (lines.length() == 0) continue;
            if (out.length() > 0) out.append("\n\n");
            out.append(headings.get(i)).append(lines);
        }
        return out.length() > 0 ? out.toString() : none;
    }

    /**
     * A running test as its row follows it: timed from its first progress
     * report, run to its end, and given up {@link #watchdogMs} after its
     * start when no result came.
     */
    static final class Run {
        /** The model file under test. */
        final String path;
        private final long startMs;
        /** The expected run time: {@link #expectedMs}. */
        private final long estimateMs;
        /** When the test is given up: {@link #watchdogMs}. */
        private final long watchdogMs;
        /** When the first progress came, or -1: the timed run starts then. */
        private long firstMs = -1;
        private int percent = -1;
        /** When the countdown reached 0, or -1: the overrun counts from then. */
        private long overMs = -1;

        Run(String path, long nowMs) {
            this(path, nowMs, 0);
        }

        /** A test of {@code audioMs} of audio. */
        Run(String path, long nowMs, long audioMs) {
            this(path, nowMs, audioMs, 0);
        }

        /** A test of {@code audioMs} of audio by a model of {@code times} x speech. */
        Run(String path, long nowMs, long audioMs, double times) {
            this.path = path;
            startMs = nowMs;
            estimateMs = expectedMs(audioMs, times);
            watchdogMs = watchdogMs(audioMs);
        }

        /** A progress report at {@code nowMs}. */
        void progress(int percent, long nowMs) {
            if (firstMs < 0) firstMs = nowMs;
            this.percent = percent;
        }

        /** Whether the watchdog time passed since the start. */
        boolean timedOut(long nowMs) {
            return nowMs - startMs > watchdogMs;
        }

        /** The percent of the clip done; -1 before the run and for a batch model. */
        int percent() {
            return percent;
        }

        /**
         * The countdown at {@code nowMs}: the seconds left
         * ({@link #remainingSeconds}; a model that reports its percent
         * streams) in {@code left} ("-%ds"), then the seconds since it
         * reached 0 in {@code zero} ("%ds") for 0 and else in {@code over}
         * ("+%ds"); "" before the timed run.
         */
        String countdown(long nowMs, String left, String zero, String over) {
            if (firstMs < 0) return "";
            long s = remainingSeconds(percent >= 0, percent, nowMs - firstMs, estimateMs);
            if (s > 0) {
                overMs = -1;
                return String.format(left, s);
            }
            if (overMs < 0) overMs = nowMs;
            long since = (nowMs - overMs) / 1000;
            return String.format(since > 0 ? over : zero, since);
        }
    }

    /**
     * The step of the Memory line by its share of the device RAM
     * ({@code totalMem} bytes) and MEMORY_LIMITS.
     */
    static int memoryLevel(long memKb, long totalMem) {
        long bytesTimes100 = memKb * 1024 * 100;
        int i = 0;
        while (i < MEMORY_LIMITS.length && bytesTimes100 > MEMORY_LIMITS[i] * totalMem) i++;
        return i;
    }
}
