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
    private static final String WAIT = "%1$s (%2$sx, ~%3$ss wait / 30s)";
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
    public void stopsAfterTheLimit() {
        assertFalse(ModelTest.shouldStop(-1, 0));
        assertFalse(ModelTest.shouldStop(-1, 10000));
        assertTrue(ModelTest.shouldStop(-1, 10001));
        assertTrue(ModelTest.shouldStop(99, 10001));
    }

    @Test
    public void stopsFromTenPercentWhenTheProjectionIsTooLong() {
        // Before 10% only the limit counts, whatever the projection.
        assertFalse(ModelTest.shouldStop(0, 9000));
        assertFalse(ModelTest.shouldStop(9, 5000));
        // From 10%: projected run time = elapsed * 100 / percent.
        assertFalse(ModelTest.shouldStop(10, 1000));
        assertTrue(ModelTest.shouldStop(10, 1001));
        assertFalse(ModelTest.shouldStop(50, 5000));
        assertTrue(ModelTest.shouldStop(50, 5001));
        assertFalse(ModelTest.shouldStop(100, 10000));
    }

    @Test
    public void remainingSeconds() {
        // Batch model: the time left to the 10 s limit, rounded up.
        assertEquals(10, ModelTest.remainingSeconds(false, -1, 0));
        assertEquals(10, ModelTest.remainingSeconds(false, -1, 1));
        assertEquals(7, ModelTest.remainingSeconds(false, -1, 3000));
        assertEquals(0, ModelTest.remainingSeconds(false, -1, 12000));
        // Streaming model: elapsed * (100 - percent) / percent.
        assertEquals(3, ModelTest.remainingSeconds(true, 40, 2000));
        assertEquals(1, ModelTest.remainingSeconds(true, 90, 4500));
        assertEquals(0, ModelTest.remainingSeconds(true, 100, 4000));
        // No progress yet, or a projection past the limit: the time left to the limit.
        assertEquals(10, ModelTest.remainingSeconds(true, 0, 0));
        assertEquals(9, ModelTest.remainingSeconds(true, 5, 1000));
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
                "%1$s (%2$sx speech)", "%1$s (%2$sx, ~%3$ss wait / 30s)"));
        assertEquals("Fast (~12x, ~2.5s wait / 30s)", ModelTest.estimatedSpeedText(12, false,
                "Fast", "%1$s (%2$sx speech)", "%1$s (%2$sx, ~%3$ss wait / 30s)"));
    }

    @Test
    public void speedText() {
        // A streaming model: the 10.85 s clip in 3 s is 3.6 times.
        assertEquals("Fast (3.6x speech)", speed(run(true, 3000, 10850, false)));
        assertEquals("Fast (4x speech)", speed(run(true, 2713, 10850, false)));
        // A batch model: 14.3 times is a wait of 2.1 s per 30 s.
        assertEquals("Fast (14.3x, ~2.1s wait / 30s)", speed(run(false, 760, 0, false)));
        assertEquals("Fast (7.2x, ~4.2s wait / 30s)", speed(run(false, 1507, 0, false)));
        // Whole numbers without ".0"; one decimal also from 10 s of wait.
        assertEquals("Fast (10x, ~3s wait / 30s)", speed(run(false, 1085, 0, false)));
        assertEquals("Fast (2.8x, ~10.6s wait / 30s)", speed(run(false, 3830, 0, false)));
        assertEquals("Fast (1x, ~30s wait / 30s)", speed(run(false, 10850, 0, false)));
        Locale.setDefault(Locale.GERMANY);
        assertEquals("Fast (3,6x speech)", speed(run(true, 3000, 10850, false)));
        assertEquals("Fast (7,2x, ~4,2s wait / 30s)", speed(run(false, 1507, 0, false)));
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
        String format = "%1$s (%2$d%%)";
        String na = "n/a (English clip)";
        ModelInfo english = ModelInfo.parse("languages=en,de\naudio_ms=10850\nrun_ms=2000");
        assertEquals("Very high (96%)", ModelTest.accuracyText(english, 96, "Very high", format, na));
        assertEquals("Low (0%)", ModelTest.accuracyText(english, 0, "Low", format, na));
        assertEquals("High (95%)", ModelTest.accuracyText(english, 95.49, "High", format, na));
        assertEquals("Very high (96%)",
                ModelTest.accuracyText(english, 95.5, "Very high", format, na));
        assertNull(ModelTest.accuracyText(english, -1, null, format, na));
        ModelInfo german = ModelInfo.parse("languages=de\naudio_ms=10850\nrun_ms=2000");
        assertEquals(na, ModelTest.accuracyText(german, 12, null, format, na));
        // No Accuracy line after a stopped test.
        assertNull(ModelTest.accuracyText(run(true, 10000, 8400, true), 96, null, format, na));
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
        // Loading: no countdown, and no stop however long it takes.
        assertEquals(-1, run.secondsLeft(60000));
        assertFalse(run.stopNow(60000));
        assertEquals(-1, run.percent());
        // A streaming run reports 0% first.
        assertFalse(run.progress(0, 61000));
        assertEquals(10, run.secondsLeft(61000));
        // Half done after 3 s: 3 s left.
        assertFalse(run.progress(50, 64000));
        assertEquals(50, run.percent());
        assertEquals(3, run.secondsLeft(64000));
    }

    @Test
    public void slowStreamingRunStopsOnceFromTenPercent() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 0);
        assertFalse(run.progress(0, 1000));
        // Below 10% there is no projection.
        assertFalse(run.progress(5, 3000));
        // 10% in 2001 ms: 20 s projected.
        assertTrue(run.progress(10, 3001));
        assertFalse(run.progress(11, 3200));
        assertFalse(run.stopNow(20000));
    }

    @Test
    public void batchRunStopsAtTheLimitOnTheTimer() {
        ModelTest.Run run = new ModelTest.Run("/m.gguf", 0);
        assertFalse(run.progress(-1, 2000));
        assertEquals(-1, run.percent());
        assertEquals(10, run.secondsLeft(2000));
        assertEquals(1, run.secondsLeft(11000));
        assertFalse(run.stopNow(12000));
        assertEquals(-1, run.secondsLeft(12000));
        assertTrue(run.stopNow(12001));
        assertFalse(run.stopNow(13000));
        assertEquals(-1, run.secondsLeft(13000));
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
    public void noProjectionBeforeTheFirstClipEnds() {
        assertEquals(25, ModelTest.firstClipPercent(new int[] {1, 3}));
        assertEquals(33, ModelTest.firstClipPercent(new int[] {1, 2}));
        assertEquals(100, ModelTest.firstClipPercent(new int[] {5}));
        assertEquals(0, ModelTest.firstClipPercent(new int[] {0}));
        // A slow start: 20% after 5 s projects 25 s, but the first clip is 25%.
        assertFalse(ModelTest.shouldStop(20, 5000, 10000, 25));
        assertTrue(ModelTest.shouldStop(25, 5000, 10000, 25));
        assertFalse(ModelTest.shouldStop(25, 2500, 10000, 25));
        // A short first clip: the projection starts at PROJECT_PERCENT.
        assertTrue(ModelTest.shouldStop(10, 1001, 10000, 5));
        // The stop time holds before the first clip ends.
        assertTrue(ModelTest.shouldStop(20, 10001, 10000, 25));
        ModelTest.Run run = new ModelTest.Run("m", 0, 10000);
        run.clips(new int[] {1, 3});
        assertFalse(run.progress(0, 0));
        assertFalse(run.progress(20, 5000));
        assertTrue(run.progress(25, 5000));
    }

    @Test
    public void stopTimeFollowsLongAudio() {
        assertEquals(ModelTest.STOP_MS, ModelTest.stopMs(5000));
        assertEquals(45000, ModelTest.stopMs(45000));
        assertFalse(ModelTest.shouldStop(-1, 40000, 45000));
        assertTrue(ModelTest.shouldStop(-1, 45001, 45000));
        assertTrue(ModelTest.shouldStop(10, 4501, 45000));
        assertEquals(35, ModelTest.remainingSeconds(false, -1, 10000, 45000));
        ModelTest.Run run = new ModelTest.Run("m", 0, 45000);
        assertFalse(run.progress(0, 1000));
        assertFalse(run.stopNow(40000));
        assertTrue(run.stopNow(46001));
        // The watchdog waits the extra stop time too.
        assertFalse(run.timedOut(ModelTest.WATCHDOG_MS + 35000));
        assertTrue(run.timedOut(ModelTest.WATCHDOG_MS + 35001));
    }

    @Test
    public void clipsScoredTogether() {
        java.util.List<String> refs = java.util.Arrays.asList("one two", "three four");
        assertEquals(100, ModelTest.clipsPercent(refs, "one two\tthree four"), 1e-9);
        // A missing transcript counts as empty: half the words missed.
        assertEquals(50, ModelTest.clipsPercent(refs, "one two"), 1e-9);
        assertEquals(50, ModelTest.clipsPercent(refs, "\tthree four"), 1e-9);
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
        assertTrue(ModelTest.words(texts) > 0);
    }

    @Test
    public void myRecordingIsRatedByTheWordsOfTheScript() {
        List<String> testClip = new ArrayList<>();
        List<String> script = Arrays.asList("one two", "three");
        ModelInfo mine = ModelInfo.parse("streaming=1\naudio_ms=10850\ndone_ms=10850"
                + "\nrun_ms=1000\nstopped=0\naudio=" + Recording.SCRIPT_ID + "\naccuracy=90");
        assertEquals(3, ModelTest.words(ModelTest.references(mine, testClip, script)));
        assertEquals(0, ModelTest.lineLevels(mine,
                ModelTest.words(ModelTest.references(mine, testClip, script)), 90, 0)[0]);
        ModelInfo clip = run(true, 1000, 10850, false);
        assertEquals(testClip, ModelTest.references(clip, testClip, script));
    }

    @Test
    public void scoreWeighsAccuracySpeedAndRam() {
        assertEquals(0.9, ModelTest.score(100, 30, false, 0), 1e-9);
        assertEquals(1.0, ModelTest.score(100, 6, true, 1), 1e-6);
        // 95%: half; batch 4x: Slow, 0; 750 MB: half.
        assertEquals(0.6 * 0.5 + 0.1 * 0.5, ModelTest.score(95, 4, false, 750 * 1024), 1e-9);
        // sqrt of the range: half the log scale.
        assertEquals(0.3 * 0.5, ModelTest.score(80, Math.sqrt(4 * 30), false, 2000 * 1024), 1e-9);
        assertEquals(0.0, ModelTest.score(-1, 0, false, 0), 1e-9);
    }

    @Test
    public void cardOrderIsScoreThenUntestedByImport() {
        List<ModelTest.Rank> ranks = new ArrayList<>(Arrays.asList(
                new ModelTest.Rank("untested-new", Double.NaN, 300),
                new ModelTest.Rank("low", 0.2, 100),
                new ModelTest.Rank("untested-old", Double.NaN, 50),
                new ModelTest.Rank("high", 0.8, 400),
                new ModelTest.Rank("tie-b", 0.5, 20),
                new ModelTest.Rank("tie-a", 0.5, 20),
                new ModelTest.Rank("tie-old", 0.5, 10)));
        ranks.sort(ModelTest.CARD_ORDER);
        List<String> names = new ArrayList<>();
        for (ModelTest.Rank r : ranks) names.add(r.name);
        assertEquals(Arrays.asList("high", "tie-old", "tie-a", "tie-b", "low", "untested-old",
                "untested-new"), names);
    }

    @Test
    public void keepOrderKeepsPlacesAndAppendsNewInImportOrder() {
        List<String> order = Arrays.asList("b", "a", "gone", "c");
        List<ModelTest.Rank> current = Arrays.asList(
                new ModelTest.Rank("a", 0.9, 1),
                new ModelTest.Rank("new2", 0.99, 30),
                new ModelTest.Rank("b", 0.1, 2),
                new ModelTest.Rank("c", Double.NaN, 3),
                new ModelTest.Rank("new1", 0.5, 20));
        assertEquals(Arrays.asList("b", "a", "c", "new1", "new2"),
                ModelTest.keepOrder(order, current));
    }
}
