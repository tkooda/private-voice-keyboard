package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ModelTestTest {

    // The English texts of R.string.model_speed_live, model_speed_wait,
    // model_too_slow and model_too_slow_speed.
    private static final String LIVE = "%1$s (%2$sx speech)";
    private static final String WAIT = "%1$s (%2$sx, %3$ss wait / 30s)";
    private static final String TOO_SLOW = "Too slow";
    private static final String TOO_SLOW_SPEED = "Too slow: %1$s";

    private Locale locale;

    @Before
    public void setUp() {
        locale = Locale.getDefault();
        Locale.setDefault(Locale.US);
    }

    @After
    public void tearDown() {
        Locale.setDefault(locale);
    }

    /** A test of the 10.85 s clip. */
    private static ModelInfo run(boolean streaming, long runMs, long doneMs, boolean stopped) {
        return ModelInfo.parse("streaming=" + (streaming ? 1 : 0) + "\naudio_ms=10850\ndone_ms="
                + doneMs + "\nrun_ms=" + runMs + "\nstopped=" + (stopped ? 1 : 0));
    }

    /** The Speed line, rated Fast. */
    private static String speed(ModelInfo info) {
        return ModelTest.speedText(info, "Fast", LIVE, WAIT, TOO_SLOW, TOO_SLOW_SPEED);
    }

    @Test
    public void remainingSeconds() {
        // Batch model: the time left to the 10 s estimate, rounded up.
        assertEquals(10, ModelTest.remainingSeconds(false, -1, 0));
        assertEquals(10, ModelTest.remainingSeconds(false, -1, 1));
        assertEquals(7, ModelTest.remainingSeconds(false, -1, 3000));
        assertEquals(0, ModelTest.remainingSeconds(false, -1, 12000));
        // Streaming model: elapsed * (100 - percent) / percent.
        assertEquals(3, ModelTest.remainingSeconds(true, 40, 2000));
        assertEquals(1, ModelTest.remainingSeconds(true, 90, 4500));
        assertEquals(0, ModelTest.remainingSeconds(true, 100, 4000));
        // No progress yet: the time left to the estimate.
        assertEquals(10, ModelTest.remainingSeconds(true, 0, 0));
        // A slow run: the projection, past the estimate.
        assertEquals(19, ModelTest.remainingSeconds(true, 5, 1000));
        assertEquals(90, ModelTest.remainingSeconds(true, 10, 10000));
    }

    @Test
    public void ramText() {
        assertEquals("Small (289 MB)", ModelTest.ramText(295936, "Small"));
        assertEquals("999 MB", ModelTest.ramText(1022976, null));
        // GB with one decimal from 1000 MB.
        assertEquals("Large (1.2 GB)", ModelTest.ramText(1250000, "Large"));
        assertEquals("1.0 GB", ModelTest.ramText(1024000, null));
        // An estimate has "~" before the size.
        assertEquals("Small (~1.3 GB)", ModelTest.ramText(1411891, "Small", true));
        assertEquals("~289 MB", ModelTest.ramText(295936, null, true));
    }

    @Test
    public void estimatedMemKb() {
        // 1.2 times the file size + 150 MB.
        assertEquals(1411891, ModelTest.estimatedMemKb(1L << 30));
        assertEquals(153600, ModelTest.estimatedMemKb(0));
    }

    @Test
    public void estimatedStreaming() {
        assertTrue(ModelTest.estimatedStreaming("moonshine_streaming", "Moonshine"));
        assertTrue(ModelTest.estimatedStreaming("parakeet", "Nemotron ASR Streaming 0.6B"));
        assertFalse(ModelTest.estimatedStreaming("parakeet", "Parakeet TDT 0.6B v3"));
        assertFalse(ModelTest.estimatedStreaming("", null));
    }

    @Test
    public void estimatedTimes() {
        // parakeet-tdt-0.6b-v3 Q4_K_M, measured 7.2x on a device of score 27.
        assertEquals(6.88, ModelTest.estimatedTimes(512000000, "parakeet", false, "", 0), 0.01);
        assertEquals(6.88, ModelTest.estimatedTimes(512000000, "parakeet", false, "", 27), 0.01);
        assertEquals(13.76, ModelTest.estimatedTimes(512000000, "parakeet", false, "", 54), 0.01);
        // An autoregressive arch costs 4 times: whisper turbo Q8_0 at 1x.
        assertEquals(1.0, ModelTest.estimatedTimes(880875000, "whisper", false, "", 0), 0.01);
        // Live dictation: 0.6 of the offline speed, 0.17 for a "unified" model.
        assertEquals(4.47, ModelTest.estimatedTimes(473000000, "parakeet", true, "x", 0), 0.01);
        assertEquals(1.27, ModelTest.estimatedTimes(473000000, "parakeet", true, "Unified", 0),
                0.01);
        assertEquals(0, ModelTest.estimatedTimes(0, "parakeet", false, "", 0), 0);
    }

    @Test
    public void speedLevelOfEstimate() {
        assertEquals(0, ModelTest.speedLevel(6.0, true));
        assertEquals(1, ModelTest.speedLevel(5.9, true));
        assertEquals(1, ModelTest.speedLevel(3.0, true));
        assertEquals(2, ModelTest.speedLevel(2.0, true));
        assertEquals(3, ModelTest.speedLevel(1.3, true));
        assertEquals(4, ModelTest.speedLevel(1.2, true));
        assertEquals(0, ModelTest.speedLevel(30, false));
        assertEquals(1, ModelTest.speedLevel(15, false));
        assertEquals(2, ModelTest.speedLevel(10, false));
        assertEquals(3, ModelTest.speedLevel(4, false));
        assertEquals(4, ModelTest.speedLevel(3.9, false));
    }

    @Test
    public void estimatedSpeedText() {
        assertEquals("Medium (~2.3x speech)", ModelTest.estimatedSpeedText(2.3, true, "Medium",
                "%1$s (%2$sx speech)", "%1$s (%2$sx, %3$ss wait / 30s)"));
        assertEquals("Fast (~12x, ~2.5s wait / 30s)", ModelTest.estimatedSpeedText(12, false,
                "Fast", "%1$s (%2$sx speech)", "%1$s (%2$sx, %3$ss wait / 30s)"));
    }

    @Test
    public void speedText() {
        // A streaming model: the 10.85 s clip in 3 s is 3.6 times.
        assertEquals("Fast (3.6x speech)", speed(run(true, 3000, 10850, false)));
        assertEquals("Fast (4x speech)", speed(run(true, 2713, 10850, false)));
        // A batch model: 14.3 times is a wait of 2.1 s per 30 s.
        assertEquals("Fast (14.3x, 2.1s wait / 30s)", speed(run(false, 760, 0, false)));
        assertEquals("Fast (7.2x, 4.2s wait / 30s)", speed(run(false, 1507, 0, false)));
        // Whole numbers without ".0"; one decimal also from 10 s of wait.
        assertEquals("Fast (10x, 3s wait / 30s)", speed(run(false, 1085, 0, false)));
        assertEquals("Fast (2.8x, 10.6s wait / 30s)", speed(run(false, 3830, 0, false)));
        assertEquals("Fast (1x, 30s wait / 30s)", speed(run(false, 10850, 0, false)));
        Locale.setDefault(Locale.GERMANY);
        assertEquals("Fast (3,6x speech)", speed(run(true, 3000, 10850, false)));
        assertEquals("Fast (7,2x, 4,2s wait / 30s)", speed(run(false, 1507, 0, false)));
    }

    @Test
    public void stoppedTestIsTooSlow() {
        // Stopped at 10 s with 8.4 s of the clip done: 0.84 times so far.
        assertEquals("Too slow: 0.8x", speed(run(true, 10000, 8400, true)));
        // A batch run measures no speed, nor does a run with nothing done.
        assertEquals("Too slow", speed(run(false, 10000, 0, true)));
        assertEquals("Too slow", speed(run(true, 10000, 0, true)));
    }

    @Test
    public void speedLevel() {
        // Streaming model: Very fast from 6 times the clip length, Fast from
        // 3, Medium from 2, Slow from 1.3.
        assertEquals(0, ModelTest.speedLevel(run(true, 1808, 10850, false)));
        assertEquals(1, ModelTest.speedLevel(run(true, 1809, 10850, false)));
        assertEquals(1, ModelTest.speedLevel(run(true, 3616, 10850, false)));
        assertEquals(2, ModelTest.speedLevel(run(true, 3617, 10850, false)));
        assertEquals(2, ModelTest.speedLevel(run(true, 5425, 10850, false)));
        assertEquals(3, ModelTest.speedLevel(run(true, 5426, 10850, false)));
        assertEquals(3, ModelTest.speedLevel(run(true, 8346, 10850, false)));
        assertEquals(4, ModelTest.speedLevel(run(true, 8347, 10850, false)));
        // Batch model: 30, 15, 10 and 4.
        assertEquals(0, ModelTest.speedLevel(run(false, 361, 10850, false)));
        assertEquals(1, ModelTest.speedLevel(run(false, 362, 10850, false)));
        assertEquals(1, ModelTest.speedLevel(run(false, 723, 10850, false)));
        assertEquals(2, ModelTest.speedLevel(run(false, 724, 10850, false)));
        assertEquals(2, ModelTest.speedLevel(run(false, 1085, 10850, false)));
        assertEquals(3, ModelTest.speedLevel(run(false, 1086, 10850, false)));
        assertEquals(3, ModelTest.speedLevel(run(false, 2712, 10850, false)));
        assertEquals(4, ModelTest.speedLevel(run(false, 2713, 10850, false)));
        // A stopped test is the last step.
        assertEquals(4, ModelTest.speedLevel(run(true, 1000, 5000, true)));
    }

    @Test
    public void accuracyText() {
        String format = "%1$s (%2$s%%)";
        String na = "n/a (English clip)";
        ModelInfo english = ModelInfo.parse("languages=en,de\naudio_ms=10850\nrun_ms=2000");
        assertEquals("Very high (96%)", ModelTest.accuracyText(english, 96, "Very high", format, na, false));
        assertEquals("Low (0%)", ModelTest.accuracyText(english, 0, "Low", format, na, false));
        assertEquals("High (95%)", ModelTest.accuracyText(english, 95.49, "High", format, na, false));
        assertEquals("Very high (96%)",
                ModelTest.accuracyText(english, 95.5, "Very high", format, na, false));
        assertNull(ModelTest.accuracyText(english, -1, null, format, na, false));
        // A result of other audio than the test audio now is an estimate.
        assertEquals("Fair (~92%)", ModelTest.accuracyText(english, 92, "Fair", format, na, true));
        ModelInfo german = ModelInfo.parse("languages=de\naudio_ms=10850\nrun_ms=2000");
        assertEquals(na, ModelTest.accuracyText(german, 12, null, format, na, false));
        // No Accuracy line after a stopped test.
        assertNull(ModelTest.accuracyText(run(true, 10000, 8400, true), 96, null, format, na, false));
    }

    @Test
    public void accuracyLevel() {
        // Very high from 95.5, High from 94.5, Medium from 93, Fair from 90.
        double[] percents = {100, 95.5, 95.49, 94.5, 94.49, 93, 92.99, 90, 89.99, 0};
        int[] levels = {0, 0, 1, 1, 2, 2, 3, 3, 4, 4};
        for (int i = 0; i < percents.length; i++) {
            assertEquals("at " + percents[i], levels[i], ModelTest.accuracyLevel(percents[i]));
        }
        // The shown percent, rounded, has the same step.
        assertEquals(0, ModelTest.accuracyLevel(Math.round(95.5)));
        assertEquals(1, ModelTest.accuracyLevel(Math.round(95.49)));
    }

    @Test
    public void memoryLevel() {
        // 1% of this RAM is 10000 kB: steps up to 5%, 10%, 15% and 30%.
        long total = 1_024_000_000L;
        long[] kb = {1, 50000, 50001, 100000, 100001, 150000, 150001, 300000, 300001};
        int[] levels = {0, 0, 1, 1, 2, 2, 3, 3, 4};
        for (int i = 0; i < kb.length; i++) {
            assertEquals("at " + kb[i], levels[i], ModelTest.memoryLevel(kb[i], total));
        }
        // 610 MB of 4 GB: Medium; 1.2 GB of 4 GB: Large.
        assertEquals(2, ModelTest.memoryLevel(624640, 4L << 30));
        assertEquals(3, ModelTest.memoryLevel(1258291, 4L << 30));
    }

    @Test
    public void everyScaleHasFiveSteps() {
        assertEquals(5, ModelTest.STEPS);
        assertEquals(ModelTest.STEPS - 1, ModelTest.ACCURACY_LIMITS.length);
        assertEquals(ModelTest.STEPS - 1, ModelTest.MEMORY_LIMITS.length);
    }

    /** Every locale has a word for each step (run from the app module). */
    @Test
    public void everyLocaleHasFiveRatingWords() throws Exception {
        File[] dirs = new File("src/main/res").listFiles((d, n) -> n.startsWith("values"));
        int locales = 0;
        for (File dir : dirs) {
            File file = new File(dir, "strings.xml");
            if (!file.exists()) continue;
            locales++;
            String xml = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            for (String name : new String[] {"rating_speed", "rating_accuracy", "rating_memory"}) {
                Matcher m = Pattern.compile("<string-array name=\"" + name
                        + "\">(.*?)</string-array>", Pattern.DOTALL).matcher(xml);
                assertTrue(file + " " + name, m.find());
                assertEquals(file + " " + name, ModelTest.STEPS,
                        m.group(1).split("<item>", -1).length - 1);
            }
        }
        assertEquals(7, locales);
    }

    @Test
    public void busyErrorsAreTheTwoOfTheNativeTest() {
        assertTrue(ModelTest.isBusy("a model test is already running"));
        assertTrue(ModelTest.isBusy("the active model is in use"));
        assertFalse(ModelTest.isBusy(null));
        assertFalse(ModelTest.isBusy(""));
        assertFalse(ModelTest.isBusy("no test audio"));
        assertFalse(ModelTest.isBusy("the model test failed unexpectedly"));
    }

    @Test
    public void failNoteOfATestThatMeasuredNothing() {
        assertEquals(R.string.model_test_busy, ModelTest.failNote("a model test is already running"));
        assertEquals(R.string.model_test_busy, ModelTest.failNote("the active model is in use"));
        assertEquals(R.string.model_test_timeout, ModelTest.failNote(ModelTest.TIMEOUT));
        assertEquals(R.string.model_test_no_audio, ModelTest.failNote(ModelTest.NO_AUDIO));
        assertEquals(0, ModelTest.failNote(null));
        assertEquals(0, ModelTest.failNote(""));
        assertEquals(0, ModelTest.failNote("the model test failed unexpectedly"));
        assertTrue(ModelTest.isFailNote(R.string.model_test_timeout));
        assertFalse(ModelTest.isFailNote(R.string.model_cant_load));
        assertFalse(ModelTest.isFailNote(0));
    }

    /** Little-endian bytes of a GGUF field: an int is a u32, a long a u64, a String a GGUF string. */
    private static void put(ByteArrayOutputStream out, Object v) {
        if (v instanceof String) {
            byte[] b = ((String) v).getBytes(StandardCharsets.UTF_8);
            put(out, (long) b.length);
            out.write(b, 0, b.length);
            return;
        }
        long n = ((Number) v).longValue();
        for (int i = 0; i < (v instanceof Integer ? 4 : 8); i++) out.write((int) (n >>> (8 * i)));
    }

    /** The header of a GGUF file with an arch, a variant ("" = none) and one tensor of 4 bytes. */
    private static GgufInfo header(String arch, String variant) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean hasVariant = !variant.isEmpty();
        for (Object v : new Object[] {0x46554747, 3, 1L, hasVariant ? 2L : 1L,
                "general.architecture", 8, arch}) put(out, v);
        if (hasVariant) for (Object v : new Object[] {"stt.variant", 8, variant}) put(out, v);
        for (Object v : new Object[] {"w", 1, 4L, 0, 0L}) put(out, v);
        return GgufInfo.read(new ByteArrayInputStream(out.toByteArray()));
    }

    @Test
    public void loadReasonFromTheEngineStatusAndTheHeader() {
        GgufInfo v4 = header("gigaam", "gigaam-v4-e2e-rnnt");
        long whole = v4.minSize + 4;
        // The error of the GigaAM v4 file that transcribe.cpp 0.4.0 can't load.
        String gguf = "model load failed: load /data/models/gigaam-v4-e2e-rnnt-Q4_K_M.gguf:"
                + " gguf load error (status 4)";
        assertEquals(R.string.model_reason_type, ModelTest.loadReason(gguf, v4, whole));
        assertEquals("gigaam-v4-e2e-rnnt", ModelTest.modelType(v4));
        assertEquals("whisper", ModelTest.modelType(header("whisper", "")));
        assertEquals(R.string.model_reason_type, ModelTest.loadReason(
                "model load failed: load x: unsupported architecture (status 5)", header("foo", ""), whole));
        assertEquals(R.string.model_reason_type, ModelTest.loadReason(
                "model load failed: load x: unsupported variant (status 6)", v4, whole));
        // A file cut before its last tensor, or with no GGUF header, is damaged.
        assertEquals(R.string.model_reason_damaged, ModelTest.loadReason(gguf, v4, v4.minSize - 1));
        assertEquals(R.string.model_reason_damaged, ModelTest.loadReason(gguf, null, whole));
        assertEquals(R.string.model_reason_memory, ModelTest.loadReason(
                "out of memory: load x: out of memory (status 7)", v4, whole));
        // Other errors give no reason.
        assertEquals(0, ModelTest.loadReason("backend error: load x: backend error (status 8)", v4, whole));
        assertEquals(0, ModelTest.loadReason("the model test failed unexpectedly", v4, whole));
        assertEquals(0, ModelTest.loadReason(null, v4, whole));
    }

    @Test
    public void enoughMemoryIsTheFileTimes1Point2Plus150Megabytes() {
        long file = 495831520L;
        long need = file + file / 5 + 150L * 1048576;
        assertTrue(ModelTest.enoughMemory(need, file));
        assertFalse(ModelTest.enoughMemory(need - 1, file));
        assertTrue(ModelTest.enoughMemory(150L * 1048576, 0));
        assertFalse(ModelTest.enoughMemory(150L * 1048576 - 1, 0));
    }

    @Test
    public void runIsTimedFromItsFirstProgress() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 1000);
        // Loading: no countdown.
        assertEquals("", countdown(run, 60000));
        assertEquals(-1, run.percent());
        // A streaming run reports 0% first.
        run.progress(0, 61000);
        assertEquals("-10s", countdown(run, 61000));
        // Half done after 3 s: 3 s left.
        run.progress(50, 64000);
        assertEquals(50, run.percent());
        assertEquals("-3s", countdown(run, 64000));
    }

    @Test
    public void slowStreamingRunCountsDownItsProjection() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 0);
        run.progress(0, 1000);
        // 10% in 20 s: 180 s left, far past the estimate.
        run.progress(10, 21000);
        assertEquals("-180s", countdown(run, 21000));
        assertFalse(run.timedOut(21000));
    }

    @Test
    public void batchRunCountsUpPastTheEstimate() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 0);
        run.progress(-1, 2000);
        assertEquals(-1, run.percent());
        assertEquals("-10s", countdown(run, 2000));
        assertEquals("-1s", countdown(run, 11000));
        // Spent: 0, then the overrun counts up.
        assertEquals("0s", countdown(run, 12000));
        assertEquals("0s", countdown(run, 12999));
        assertEquals("+1s", countdown(run, 13000));
        assertEquals("+12s", countdown(run, 24000));
        assertFalse(run.timedOut(24000));
    }

    @Test
    public void countdownStartsFromTheAudioLengthOverTheSpeed() {
        // No speed: the old estimate.
        assertEquals(45000, ModelTest.expectedMs(45000, 0));
        assertEquals(ModelTest.ESTIMATE_MS, ModelTest.expectedMs(5000, 0));
        assertEquals(ModelTest.ESTIMATE_MS, ModelTest.expectedMs(5000, Double.POSITIVE_INFINITY));
        // 1.2x speech: the test clip takes 42.9 s, less than its audio length.
        assertEquals(42917, ModelTest.expectedMs(ModelTest.TEST_CLIP_MS, 1.2));
        assertEquals(1717, ModelTest.expectedMs(ModelTest.TEST_CLIP_MS, 30));
        // Whisper Large v3 at 0.5x: 103 s, then the overrun.
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 0, ModelTest.TEST_CLIP_MS, 0.5);
        run.progress(-1, 1000);
        assertEquals("-103s", countdown(run, 1000));
        assertEquals("-1s", countdown(run, 103999));
        assertEquals("0s", countdown(run, 104000));
        assertEquals("+5s", countdown(run, 109000));
    }

    /** The countdown of {@code run} at {@code nowMs} in the English formats. */
    private static String countdown(ModelTest.Run run, long nowMs) {
        return run.countdown(nowMs, "-%ds", "%ds", "+%ds");
    }

    @Test
    public void watchdogCountsFromTheStartNotTheFirstProgress() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 5000);
        assertFalse(run.timedOut(95000));
        assertTrue(run.timedOut(95001));
        run.progress(0, 90000);
        assertTrue(run.timedOut(95001));
    }

    @Test
    public void lineLevelsFollowTheMeasuredLines() {
        long gb = 1L << 30;
        ModelInfo info = ModelInfo.parse("streaming=1\naudio_ms=10850\nrun_ms=1808"
                + "\nlanguages=en\nmem_kb=1048576");
        assertArrayEquals(new int[] {0, 1, 2}, ModelTest.lineLevels(info, 28, 95, 8 * gb));
        // No clip text, no accuracy and an unknown RAM: no ratings.
        assertArrayEquals(new int[] {-1, -1, -1}, ModelTest.lineLevels(info, 0, -1, 0));
        // Without English the accuracy is not rated.
        ModelInfo german = ModelInfo.parse("streaming=1\naudio_ms=10850\nrun_ms=1808"
                + "\nlanguages=de");
        assertArrayEquals(new int[] {0, -1, -1}, ModelTest.lineLevels(german, 28, 97, 8 * gb));
        // A stopped test is Very slow, without accuracy.
        assertArrayEquals(new int[] {4, -1, -1},
                ModelTest.lineLevels(run(true, 9000, 5000, true), 28, 50, 8 * gb));
    }

    @Test
    public void estimateAndWatchdogFollowLongAudio() {
        assertEquals(ModelTest.ESTIMATE_MS, ModelTest.estimateMs(5000));
        assertEquals(45000, ModelTest.estimateMs(45000));
        assertEquals(35, ModelTest.remainingSeconds(false, -1, 10000, 45000));
        // The watchdog: at least 90 s, else 5 x the audio + 30 s.
        assertEquals(90000, ModelTest.watchdogMs(0));
        assertEquals(90000, ModelTest.watchdogMs(12000));
        assertEquals(287500, ModelTest.watchdogMs(ModelTest.TEST_CLIP_MS));
        ModelTest.Run run = new ModelTest.Run("m", 0, 45000);
        run.progress(0, 1000);
        assertFalse(run.timedOut(255000));
        assertTrue(run.timedOut(255001));
    }

    @Test
    public void clipsScoredTogether() {
        java.util.List<String> refs = java.util.Arrays.asList("one two", "three four");
        assertEquals(100, ModelTest.clipsPercent("en", refs, "one two\tthree four"), 1e-9);
        // A missing transcript counts as empty: half the words missed.
        assertEquals(50, ModelTest.clipsPercent("en", refs, "one two"), 1e-9);
        assertEquals(50, ModelTest.clipsPercent("en", refs, "\tthree four"), 1e-9);
    }

    @Test
    public void errorsTextListsTheErrorsOfEachClip() {
        java.util.List<String> refs = java.util.Arrays.asList("At 9:30 the end.",
                "Anthony Patch", "one two");
        java.util.List<String> headings = java.util.Arrays.asList("Clip 1", "Clip 2", "Clip 3");
        assertEquals("Clip 1\n9:30 -> nine thirty (50%)\nmissing: the\n\n"
                        + "Clip 2\nAnthony -> Antony (86%)\nextra: um",
                ModelTest.errorsText("en", refs, "at nine thirty end\tAntony Patch um\tone two",
                        headings, "missing: %1$s", "extra: %1$s", "No errors."));
        assertEquals("No errors.", ModelTest.errorsText("en", refs, "At 9:30 the end.\tAnthony"
                + " patch\tone, two", headings, "missing: %1$s", "extra: %1$s", "No errors."));
    }

    @Test
    public void missingIsNoCleanResultOnTheTestAudioNow() {
        String clip = "audio_ms=" + ModelTest.TEST_CLIP_MS + "\nrun_ms=1000";
        ModelInfo clean = ModelInfo.parse(clip);
        assertFalse(ModelTest.missing(clean, false, ""));
        assertTrue(ModelTest.missing(null, false, ""));
        assertTrue(ModelTest.missing(clean, true, ""));
        assertTrue(ModelTest.missing(clean.disturbed(), false, ""));
        // Other test audio, or an earlier test clip of another length.
        assertTrue(ModelTest.missing(clean, false, "en-1/abc"));
        assertTrue(ModelTest.missing(ModelInfo.parse("audio_ms=1000\nrun_ms=1000"), false, ""));
        ModelInfo mine = clean.scored("en-1/abc", 90);
        assertFalse(ModelTest.missing(mine, false, "en-1/abc"));
        assertTrue(ModelTest.missing(mine, false, ""));
    }

    @Test
    public void testClipHasOneTranscriptPerClip() throws Exception {
        byte[] wav = Files.readAllBytes(new File("src/main/assets/bench_clip.wav").toPath());
        List<String> texts = new ArrayList<>();
        for (String line : Files.readAllLines(new File("src/main/assets/bench_clip.txt").toPath(),
                StandardCharsets.UTF_8)) {
            if (!line.trim().isEmpty()) texts.add(line);
        }
        List<float[]> clips = Recording.clipSamples(wav);
        assertEquals(7, texts.size());
        assertEquals(texts.size(), clips.size());
        long samples = 0;
        for (float[] clip : clips) samples += clip.length;
        assertEquals(ModelTest.TEST_CLIP_MS, samples * 1000 / Recording.RATE);
        assertTrue(ModelTest.words("en", texts) > 0);
    }

    @Test
    public void myRecordingIsRatedByTheWordsOfTheScript() {
        List<String> testClip = new ArrayList<>();
        List<String> script = Arrays.asList("one two", "three");
        ModelInfo mine = ModelInfo.parse("streaming=1\naudio_ms=10850\ndone_ms=10850"
                + "\nrun_ms=1000\nstopped=0\naudio=" + Recording.ENGLISH_SCRIPT + "\naccuracy=90");
        assertEquals(3, ModelTest.words("en", ModelTest.references(mine, testClip, script)));
        assertEquals(0, ModelTest.lineLevels(mine,
                ModelTest.words("en", ModelTest.references(mine, testClip, script)), 90, 0)[0]);
        ModelInfo clip = run(true, 1000, 10850, false);
        assertEquals(testClip, ModelTest.references(clip, testClip, script));
    }

    @Test
    public void myRecordingAccuracyIsScoredFromItsTranscript() {
        List<String> sentences = Arrays.asList("one two", "three four");
        String recording = Recording.ENGLISH_SCRIPT + "/aa";
        ModelInfo mine = ModelInfo.parse("streaming=1\naudio_ms=9000\nrun_ms=900\naudio="
                + recording + "\naccuracy=90\ntext=one two\tthree four");
        // The stored accuracy disagrees with the transcript: the transcript wins.
        assertEquals(100, ModelTest.accuracyPercent(mine, new ArrayList<>(), recording,
                sentences), 1e-9);
        // Of another recording now: the stored accuracy.
        assertEquals(90, ModelTest.accuracyPercent(mine, new ArrayList<>(),
                Recording.ENGLISH_SCRIPT + "/bb", sentences), 1e-9);
    }

    @Test
    public void cardOrderIsAccuracySpeedRamThenUntestedByImport() {
        List<ModelTest.Rank> ranks = new ArrayList<>(Arrays.asList(
                new ModelTest.Rank("untested-new", Double.NaN, 50, 1, 300),
                new ModelTest.Rank("low", 90.5, 50, 1, 100),
                new ModelTest.Rank("untested-old", Double.NaN, 0, 0, 50),
                new ModelTest.Rank("high", 96.25, 1, 900000, 400),
                new ModelTest.Rank("fast", 95.5, 20, 900000, 500),
                new ModelTest.Rank("slow-ram-unknown", 95.5, 10, 0, 1),
                new ModelTest.Rank("slow-big", 95.5, 10, 800000, 2),
                new ModelTest.Rank("slow-small", 95.5, 10, 100000, 600),
                new ModelTest.Rank("tie-b", 93, 10, 1000, 20),
                new ModelTest.Rank("tie-a", 93, 10, 1000, 20),
                new ModelTest.Rank("tie-old", 93, 10, 1000, 10)));
        ranks.sort(ModelTest.CARD_ORDER);
        List<String> names = new ArrayList<>();
        for (ModelTest.Rank r : ranks) names.add(r.name);
        assertEquals(Arrays.asList("high", "fast", "slow-small", "slow-big", "slow-ram-unknown",
                "tie-old", "tie-a", "tie-b", "low", "untested-old", "untested-new"), names);
    }

    @Test
    public void keepOrderKeepsPlacesAndAppendsNewInImportOrder() {
        List<String> order = Arrays.asList("b", "a", "gone", "c");
        List<ModelTest.Rank> current = Arrays.asList(
                new ModelTest.Rank("a", 95, 10, 1, 1),
                new ModelTest.Rank("new2", 99, 10, 1, 30),
                new ModelTest.Rank("b", 91, 10, 1, 2),
                new ModelTest.Rank("c", Double.NaN, 0, 0, 3),
                new ModelTest.Rank("new1", 93, 10, 1, 20));
        assertEquals(Arrays.asList("b", "a", "c", "new1", "new2"),
                ModelTest.keepOrder(order, current));
    }

    @Test
    public void disturbedSpeedIsAnEstimate() {
        assertEquals("Fast (~3.6x speech)", speed(run(true, 3000, 10850, false).disturbed()));
        assertEquals("Fast (~14.3x, ~2.1s wait / 30s)",
                speed(run(false, 760, 0, false).disturbed()));
    }

    @Test
    public void cpuStarvedBelowThreeQuartersOfTheThreads() {
        // 4 threads for 1 s ask for 4 s of CPU; below 3 s is starved.
        assertTrue(ModelTest.cpuStarved(2999, 1000, 4));
        assertFalse(ModelTest.cpuStarved(3000, 1000, 4));
        assertFalse(ModelTest.cpuStarved(3900, 1000, 4));
        // Not known: not starved.
        assertFalse(ModelTest.cpuStarved(-1, 1000, 4));
        assertFalse(ModelTest.cpuStarved(100, 0, 4));
        assertFalse(ModelTest.cpuStarved(100, 1000, 0));
    }
}
