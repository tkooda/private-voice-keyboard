package com.ionecho.privatevoicekeyboard;

/**
 * The mic level (0..1) as the level ring shows it. A louder level is reached
 * fast (attack) and a quieter one slowly (release). A level counts for
 * HOLD_MS only, so without newer levels the ring comes to rest by itself: a
 * late level after the recording stopped cannot freeze it. At or below the
 * noise floor the ring rests. Times are in ms of one clock; the view calls
 * step() once per drawn frame.
 */
final class MicLevel {

    /** Levels at or below the noise floor leave the ring at rest. */
    static final float FLOOR = 0.1f;
    /** Time constant of a rise, in ms. */
    static final float ATTACK_MS = 30f;
    /** Time constant of a fall, in ms. */
    static final float RELEASE_MS = 300f;
    /** How long a level counts without a newer one, in ms (the engine sends one every 50 ms). */
    static final long HOLD_MS = 150;

    /** Loudness (dBFS RMS) at which the ring is empty. */
    static final float MIN_DB = -60f;
    /** Loudness (dBFS RMS) at which the ring is full. */
    static final float MAX_DB = -15f;

    /**
     * The engine level (rms * 6, clamped to 1) on a loudness scale, 0..1.
     * Linear in rms, speech below about -35 dBFS never crossed FLOOR, so the
     * ring stayed at rest for a quiet voice or an insensitive mic. On this
     * scale FLOOR is about -55 dBFS, the endpointer's lowest speech level.
     */
    static float fromEngine(float level) {
        if (!(level > 0f)) return 0f;
        float db = 20f * (float) Math.log10(level / 6f);
        return Math.max(0f, Math.min(1f, (db - MIN_DB) / (MAX_DB - MIN_DB)));
    }

    private float input;
    private long inputAt;
    private float smoothed;
    private long steppedAt;

    /** A new level at {@code now}: clamped to 0..1; NaN counts as 0. */
    void set(float level, long now) {
        advance(now);
        input = level > 0f ? Math.min(level, 1f) : 0f;
        inputAt = now;
    }

    /** Moves the smoothed level on to {@code now}; true while the ring still moves. */
    boolean step(long now) {
        advance(now);
        return smoothed > FLOOR || target(now) > FLOOR;
    }

    /** The smoothed level, 0..1. */
    float level() {
        return smoothed;
    }

    /** Whether the smoothed level is above the noise floor: the voice is heard. */
    boolean heard() {
        return smoothed > FLOOR;
    }

    /** How far the ring is out of rest, 0..1: the smoothed level above the noise floor. */
    float shown() {
        return heard() ? (smoothed - FLOOR) / (1f - FLOOR) : 0f;
    }

    private float target(long now) {
        return now - inputAt < HOLD_MS ? input : 0f;
    }

    private void advance(long now) {
        long dt = now - steppedAt;
        if (dt <= 0) return;
        steppedAt = now;
        float target = target(now);
        float tau = target > smoothed ? ATTACK_MS : RELEASE_MS;
        smoothed += (target - smoothed) * (1f - (float) Math.exp(-dt / tau));
    }
}
