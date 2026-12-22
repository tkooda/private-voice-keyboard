package dev.notune.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ModelTestTest {

    // The English texts of R.string.model_speed, model_too_slow and model_too_slow_speed.
    private static final String SPEED = "%1$d words/s (%2$sx normal speech)";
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

    /** The Speed line for the 28 words of the clip. */
    private static String speed(ModelInfo info) {
        return ModelTest.speedText(info, 28, SPEED, TOO_SLOW, TOO_SLOW_SPEED);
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
    public void speedText() {
        // 28 words in 2.8 s: 10 words/s, 4 times 2.5 words/s.
        assertEquals("10 words/s (4x normal speech)", speed(run(true, 2800, 10850, false)));
        assertEquals("7 words/s (2.8x normal speech)", speed(run(true, 4000, 10850, false)));
        assertEquals("3 words/s (1.2x normal speech)", speed(run(false, 10850, 10850, false)));
        assertEquals("15 words/s (6x normal speech)", speed(run(false, 1900, 0, false)));
        Locale.setDefault(Locale.GERMANY);
        assertEquals("7 words/s (2,8x normal speech)", speed(run(true, 4000, 10850, false)));
    }

    @Test
    public void stoppedTestIsTooSlow() {
        // Stopped at 10 s with 8.4 s of the clip done: 2 words/s so far.
        assertEquals("Too slow: 2 words/s (0.8x normal speech)",
                speed(run(true, 10000, 8400, true)));
        // A batch run measures no speed, nor does a run with little done.
        assertEquals("Too slow", speed(run(false, 10000, 0, true)));
        assertEquals("Too slow", speed(run(true, 10000, 1000, true)));
    }

    @Test
    public void speedColor() {
        // Streaming model: green from 2.0 times the clip length, orange from 1.3.
        assertEquals(ModelTest.GREEN, ModelTest.speedColor(run(true, 5425, 10850, false)));
        assertEquals(ModelTest.ORANGE, ModelTest.speedColor(run(true, 5426, 10850, false)));
        assertEquals(ModelTest.ORANGE, ModelTest.speedColor(run(true, 8346, 10850, false)));
        assertEquals(ModelTest.RED, ModelTest.speedColor(run(true, 8347, 10850, false)));
        // Batch model: green from 10, orange from 4.
        assertEquals(ModelTest.GREEN, ModelTest.speedColor(run(false, 1085, 10850, false)));
        assertEquals(ModelTest.ORANGE, ModelTest.speedColor(run(false, 1086, 10850, false)));
        assertEquals(ModelTest.ORANGE, ModelTest.speedColor(run(false, 2712, 10850, false)));
        assertEquals(ModelTest.RED, ModelTest.speedColor(run(false, 2713, 10850, false)));
        // A stopped test is red.
        assertEquals(ModelTest.RED, ModelTest.speedColor(run(true, 1000, 5000, true)));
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
    public void accuracyColor() {
        assertEquals(ModelTest.GREEN, ModelTest.accuracyColor(100));
        assertEquals(ModelTest.GREEN, ModelTest.accuracyColor(95));
        assertEquals(ModelTest.ORANGE, ModelTest.accuracyColor(94));
        assertEquals(ModelTest.ORANGE, ModelTest.accuracyColor(85));
        assertEquals(ModelTest.RED, ModelTest.accuracyColor(84));
        assertEquals(ModelTest.RED, ModelTest.accuracyColor(0));
    }

    @Test
    public void memoryColor() {
        // 1% of this RAM is 10000 kB.
        long total = 1_024_000_000L;
        assertEquals(ModelTest.GREEN, ModelTest.memoryColor(150000, total));
        assertEquals(ModelTest.ORANGE, ModelTest.memoryColor(150001, total));
        assertEquals(ModelTest.ORANGE, ModelTest.memoryColor(300000, total));
        assertEquals(ModelTest.RED, ModelTest.memoryColor(300001, total));
        // 610 MB of 4 GB: green; 1.2 GB of 4 GB: orange.
        assertEquals(ModelTest.GREEN, ModelTest.memoryColor(624640, 4L << 30));
        assertEquals(ModelTest.ORANGE, ModelTest.memoryColor(1258291, 4L << 30));
    }
}
