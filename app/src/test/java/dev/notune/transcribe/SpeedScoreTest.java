package dev.notune.transcribe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

public class SpeedScoreTest {

    private static final long GIB = 1L << 30;
    private static final String SITE = "https://privatevoicekeyboard.ionecho.com/models";

    @Test
    public void sendsTheHigherOfNewAndStoredScore() {
        assertEquals(42, SpeedScore.best(30, "42 fp", "fp"));
        assertEquals(50, SpeedScore.best(50, "42 fp", "fp"));
        assertEquals(7, SpeedScore.best(7, null, "fp"));
        assertEquals(7, SpeedScore.best(7, "", "fp"));
    }

    @Test
    public void failedRunKeepsTheStoredScore() {
        assertEquals(42, SpeedScore.best(0, "42 fp", "fp"));
        assertEquals(0, SpeedScore.best(0, null, "fp"));
        assertEquals(0, SpeedScore.best(0, "42 old", "fp"));
    }

    @Test
    public void storedScoreResetsOnAnotherFingerprint() {
        assertEquals(30, SpeedScore.best(30, "42 brand/p/d:14/AP1A/1:user/release-keys",
                "brand/p/d:15/AP3A/2:user/release-keys"));
        assertEquals(30, SpeedScore.best(30, "42 fp", null));
        // The fingerprint is all after the first space.
        assertEquals(42, SpeedScore.best(30, "42 a b", "a b"));
        assertEquals(30, SpeedScore.best(30, "42 a b", "a"));
    }

    @Test
    public void corruptStoredValueCountsAsNone() {
        for (String stored : new String[] {"abc", "42", "42 ", " 42 fp", "x fp", "4.5 fp",
                "99999999999 fp", "-5 fp", "0 fp"}) {
            assertEquals(stored, 3, SpeedScore.best(3, stored, "fp"));
            assertEquals(stored, 0, SpeedScore.best(0, stored, "fp"));
        }
    }

    @Test
    public void storedValueHoldsScoreAndFingerprint() {
        assertEquals("42 fp", SpeedScore.value(42, "fp"));
        assertEquals(42, SpeedScore.best(0, SpeedScore.value(42, "fp"), "fp"));
        // No score: the file is deleted.
        assertEquals("", SpeedScore.value(0, "fp"));
    }

    @Test
    public void ramRoundsUpToWholeGb() {
        assertEquals(8, SpeedScore.ramGb(0, (long) (7.4 * GIB)));
        assertEquals(8, SpeedScore.ramGb(0, 8 * GIB));
        assertEquals(9, SpeedScore.ramGb(0, 8 * GIB + 1));
        assertEquals(6, SpeedScore.ramGb(-1, (long) (5.5 * GIB)));
        assertEquals(1, SpeedScore.ramGb(0, 1));
        assertEquals(0, SpeedScore.ramGb(0, 0));
    }

    @Test
    public void advertisedRamComesFirst() {
        assertEquals(8, SpeedScore.ramGb(8 * GIB, (long) (7.4 * GIB)));
        assertEquals(12, SpeedScore.ramGb(12 * GIB, (long) (10.9 * GIB)));
        assertEquals(8, SpeedScore.ramGb(8_000_000_000L, (long) (7.4 * GIB)));
    }

    @Test
    public void linkWithAndWithoutScore() {
        assertEquals(SITE + "#e=0.4.0&ram=8&bench=42", SpeedScore.link(8, 42));
        assertEquals(SITE + "#e=0.4.0&ram=8", SpeedScore.link(8, 0));
        assertEquals(SITE + "#e=0.4.0&bench=42", SpeedScore.link(0, 42));
        assertEquals(SITE + "#e=0.4.0", SpeedScore.link(0, 0));
    }

    @Test
    public void scoreIsRoundedAndAtLeastOne() {
        assertEquals(42, SpeedScore.round(41.5f));
        assertEquals(42, SpeedScore.round(42.49f));
        assertEquals(1, SpeedScore.round(1.4f));
        assertEquals(1, SpeedScore.round(0.2f));
        // A failed measurement.
        assertEquals(0, SpeedScore.round(0f));
        assertEquals(0, SpeedScore.round(-1f));
        assertEquals(0, SpeedScore.round(Float.NaN));
    }

    @Test
    public void engineVersionMatchesCargoToml() throws Exception {
        // Unit tests run in the app module; Cargo.toml is in the project root.
        String cargo = new String(Files.readAllBytes(new File("../Cargo.toml").toPath()),
                StandardCharsets.UTF_8);
        assertTrue(cargo.contains("\ntranscribe-cpp = \"=" + ModelStore.ENGINE_VERSION + "\""));
    }
}
