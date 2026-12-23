package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ModelTestTest {

    // The English texts of R.string.model_speed_live, model_speed_wait,
    // model_too_slow and model_too_slow_speed.
    private static final String LIVE = "keeps up live (%1$sx)";
    private static final String WAIT = "about %1$s s wait per 30 s of speech (%2$sx)";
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

    /** The Speed line. */
    private static String speed(ModelInfo info) {
        return ModelTest.speedText(info, LIVE, WAIT, TOO_SLOW, TOO_SLOW_SPEED);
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
    public void pillValues() {
        ModelInfo ok = ModelInfo.parse("audio_ms=10850\nrun_ms=760\nmem_kb=295936\ntext=hello");
        assertArrayEquals(new String[] {" (14.3x)", " (100%)", " (289 MB)"},
                ModelTest.pillValues(ok, 100));
        ModelInfo big = ModelInfo.parse("audio_ms=10850\nrun_ms=760\nmem_kb=1250000\ntext=hello");
        assertEquals(" (1.2 GB)", ModelTest.pillValues(big, 90)[2]);
        // No accuracy and no RAM measured: no parenthesis on those pills.
        assertArrayEquals(new String[] {" (14.3x)", "", ""},
                ModelTest.pillValues(ModelInfo.parse("audio_ms=10850\nrun_ms=760"), -1));
    }

    @Test
    public void speedText() {
        // A streaming model: the 10.85 s clip in 3 s is 3.6 times.
        assertEquals("keeps up live (3.6x)", speed(run(true, 3000, 10850, false)));
        assertEquals("keeps up live (4x)", speed(run(true, 2713, 10850, false)));
        // A batch model: 7.2 times is a wait of 4.2 s per 30 s.
        assertEquals("about 4.2 s wait per 30 s of speech (7.2x)",
                speed(run(false, 1507, 0, false)));
        // A whole wait below 10 s, then whole seconds from 10 s.
        assertEquals("about 3 s wait per 30 s of speech (10x)", speed(run(false, 1085, 0, false)));
        assertEquals("about 10 s wait per 30 s of speech (3x)", speed(run(false, 3617, 0, false)));
        assertEquals("about 30 s wait per 30 s of speech (1x)",
                speed(run(false, 10850, 0, false)));
        Locale.setDefault(Locale.GERMANY);
        assertEquals("keeps up live (3,6x)", speed(run(true, 3000, 10850, false)));
        assertEquals("about 4,2 s wait per 30 s of speech (7,2x)",
                speed(run(false, 1507, 0, false)));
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
        String format = "%1$d%%";
        String na = "n/a (English clip)";
        ModelInfo english = ModelInfo.parse("languages=en,de\naudio_ms=10850\nrun_ms=2000");
        assertEquals("96%", ModelTest.accuracyText(english, 96, format, na));
        assertEquals("0%", ModelTest.accuracyText(english, 0, format, na));
        assertNull(ModelTest.accuracyText(english, -1, format, na));
        ModelInfo german = ModelInfo.parse("languages=de\naudio_ms=10850\nrun_ms=2000");
        assertEquals(na, ModelTest.accuracyText(german, 12, format, na));
        // No Accuracy line after a stopped test.
        assertNull(ModelTest.accuracyText(run(true, 10000, 8400, true), 96, format, na));
    }

    @Test
    public void accuracyLevel() {
        // The website's WER limits 5, 8, 12 and 20 with WER = 100 - percent:
        // Very high from 96, High from 93, Medium from 89, Fair from 81.
        int[] percents = {100, 96, 95, 93, 92, 89, 88, 81, 80, 0};
        int[] levels = {0, 0, 1, 1, 2, 2, 3, 3, 4, 4};
        for (int i = 0; i < percents.length; i++) {
            assertEquals("at " + percents[i], levels[i], ModelTest.accuracyLevel(percents[i]));
        }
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
        assertTrue(run.stopNow(12001));
        assertFalse(run.stopNow(13000));
        assertEquals(0, run.secondsLeft(13000));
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
    public void pillLevelsFollowTheMeasuredLines() {
        long gb = 1L << 30;
        ModelInfo info = ModelInfo.parse("streaming=1\naudio_ms=10850\nrun_ms=1808"
                + "\nlanguages=en\nmem_kb=1048576");
        assertArrayEquals(new int[] {0, 1, 2}, ModelTest.pillLevels(info, 28, 95, 8 * gb));
        // No clip text, no accuracy and an unknown RAM: no pills.
        assertArrayEquals(new int[] {-1, -1, -1}, ModelTest.pillLevels(info, 0, -1, 0));
        // Without English the accuracy is not rated.
        ModelInfo german = ModelInfo.parse("streaming=1\naudio_ms=10850\nrun_ms=1808"
                + "\nlanguages=de");
        assertArrayEquals(new int[] {0, -1, -1}, ModelTest.pillLevels(german, 28, 97, 8 * gb));
        // A stopped test is Very slow, without accuracy.
        assertArrayEquals(new int[] {4, -1, -1},
                ModelTest.pillLevels(run(true, 9000, 5000, true), 28, 50, 8 * gb));
    }
}
