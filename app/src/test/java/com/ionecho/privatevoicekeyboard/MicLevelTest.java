package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MicLevelTest {

    @Test
    public void attackIsFast() {
        MicLevel m = new MicLevel();
        m.set(1f, 1000);
        assertTrue(m.step(1016));
        assertEquals(1 - Math.exp(-16 / 30.0), m.level(), 1e-3);
        m.step(1100);
        assertTrue(m.level() > 0.95f);
        assertTrue(m.heard());
    }

    @Test
    public void releaseIsSlowAndRunsOverTime() {
        MicLevel m = new MicLevel();
        for (long t = 0; t < 1000; t += 50) m.set(1f, t);
        m.set(0f, 1000);
        float start = m.level();
        assertEquals(1f, start, 1e-3);
        assertTrue(m.step(1100));
        assertEquals(start * Math.exp(-100 / 300.0), m.level(), 1e-3);
        m.step(1300);
        assertEquals(start * Math.exp(-300 / 300.0), m.level(), 1e-3);
    }

    @Test
    public void levelHoldsBetweenLevels() {
        MicLevel m = new MicLevel();
        float low = 1f;
        for (long t = 0; t < 2000; t += 10) {
            if (t % 50 == 0) m.set(0.55f, t);
            assertTrue(m.step(t));
            if (t >= 500) low = Math.min(low, m.level());
        }
        assertEquals(0.55f, low, 0.01f);
        assertEquals(0.5f, m.shown(), 0.01f);
    }

    @Test
    public void ringRestsBelowTheNoiseFloor() {
        MicLevel m = new MicLevel();
        boolean moving = false;
        for (long t = 0; t < 2000; t += 50) {
            m.set(MicLevel.FLOOR * 0.8f, t);
            moving |= m.step(t + 16);
        }
        assertFalse(moving);
        assertFalse(m.heard());
        assertEquals(0f, m.shown(), 0f);
    }

    @Test
    public void lateLevelAfterResetComesToRest() {
        MicLevel m = new MicLevel();
        for (long t = 0; t < 1000; t += 50) m.set(0.8f, t);
        m.set(0f, 1000);
        // A level from the audio thread that arrives after the stop.
        m.set(0.6f, 1020);
        assertTrue(m.step(1036));
        long t = 1036;
        while (m.step(t) && t < 5000) t += 16;
        assertTrue(t < 2000);
        assertFalse(m.heard());
        assertEquals(0f, m.shown(), 0f);
        assertFalse(m.step(t + 1000));
    }

    @Test
    public void levelsOutsideTheRangeAreClamped() {
        MicLevel m = new MicLevel();
        m.set(5f, 0);
        m.step(140);
        assertTrue(m.level() > 0.9f && m.level() <= 1f);

        MicLevel n = new MicLevel();
        n.set(Float.NaN, 0);
        assertFalse(n.step(16));
        n.set(-1f, 16);
        assertFalse(n.step(32));
        assertEquals(0f, n.level(), 0f);
    }

    /** The engine level of a signal at {@code db} dBFS RMS: rms * 6, clamped to 1. */
    private static float engineLevel(double db) {
        return (float) Math.min(1.0, 6 * Math.pow(10, db / 20));
    }

    @Test
    public void quietSpeechMovesTheRing() {
        // Speech at -45 dBFS (a quiet voice or an insensitive mic) is far
        // below rms * 6 = 0.1, but must still lift the ring off its rest.
        MicLevel m = new MicLevel();
        for (long t = 0; t < 1000; t += 50) m.set(MicLevel.fromEngine(engineLevel(-45)), t);
        assertTrue(m.heard());
        assertTrue(m.shown() > 0.1f);
    }

    @Test
    public void engineLevelMapsByLoudness() {
        // Silence and near-silent hiss rest; loud speech fills the ring.
        assertEquals(0f, MicLevel.fromEngine(0f), 0f);
        assertEquals(0f, MicLevel.fromEngine(Float.NaN), 0f);
        assertTrue(MicLevel.fromEngine(engineLevel(-60)) <= MicLevel.FLOOR);
        assertTrue(MicLevel.fromEngine(engineLevel(-50)) > MicLevel.FLOOR);
        assertEquals(1f, MicLevel.fromEngine(1f), 0.02f);
        assertTrue(MicLevel.fromEngine(engineLevel(-30)) > MicLevel.fromEngine(engineLevel(-40)));
    }
}
