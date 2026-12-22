package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AutoStopTest {

    @Test
    public void pickListOrder() {
        assertArrayEquals(new int[] {1, 2, 3, 5, 10, 0}, AutoStop.CHOICES);
    }

    @Test
    public void storedValuesGiveMilliseconds() {
        assertEquals(1000, AutoStop.millis("1", AutoStop.KEYBOARD_DEFAULT));
        assertEquals(2000, AutoStop.millis("2", AutoStop.KEYBOARD_DEFAULT));
        assertEquals(3000, AutoStop.millis("3", AutoStop.KEYBOARD_DEFAULT));
        assertEquals(5000, AutoStop.millis("5", AutoStop.OTHER_DEFAULT));
        assertEquals(10000, AutoStop.millis("10", AutoStop.OTHER_DEFAULT));
        assertEquals(0, AutoStop.millis("never", AutoStop.OTHER_DEFAULT));
        assertEquals(0, AutoStop.millis("never", AutoStop.KEYBOARD_DEFAULT));
    }

    @Test
    public void missingValueGivesDefault() {
        // Keyboard: never; other apps: 3 seconds.
        assertEquals(0, AutoStop.millis(null, AutoStop.KEYBOARD_DEFAULT));
        assertEquals(0, AutoStop.millis("", AutoStop.KEYBOARD_DEFAULT));
        assertEquals(3000, AutoStop.millis(null, AutoStop.OTHER_DEFAULT));
        assertEquals(3000, AutoStop.millis("", AutoStop.OTHER_DEFAULT));
    }

    @Test
    public void invalidValueGivesDefault() {
        for (String bad : new String[] {"0", "4", "-1", "1000000", "3s", "Never", "abc"}) {
            assertEquals(bad, 3000, AutoStop.millis(bad, AutoStop.OTHER_DEFAULT));
            assertEquals(bad, 0, AutoStop.millis(bad, AutoStop.KEYBOARD_DEFAULT));
        }
    }

    @Test
    public void indexOfStoredValue() {
        assertEquals(3, AutoStop.index("5", AutoStop.OTHER_DEFAULT));
        assertEquals(5, AutoStop.index("never", AutoStop.OTHER_DEFAULT));
        assertEquals(2, AutoStop.index(null, AutoStop.OTHER_DEFAULT));
        assertEquals(5, AutoStop.index(null, AutoStop.KEYBOARD_DEFAULT));
        assertEquals(5, AutoStop.index("x", AutoStop.KEYBOARD_DEFAULT));
    }

    @Test
    public void defaultIsStoredAsNoFile() {
        // Keyboard: seconds only; never = no file.
        assertEquals("", AutoStop.value(5, AutoStop.KEYBOARD_DEFAULT));
        assertEquals("3", AutoStop.value(2, AutoStop.KEYBOARD_DEFAULT));
        assertEquals("10", AutoStop.value(4, AutoStop.KEYBOARD_DEFAULT));
        // Other apps: 3 seconds = no file; never is saved.
        assertEquals("", AutoStop.value(2, AutoStop.OTHER_DEFAULT));
        assertEquals("never", AutoStop.value(5, AutoStop.OTHER_DEFAULT));
        assertEquals("1", AutoStop.value(0, AutoStop.OTHER_DEFAULT));
    }

    @Test
    public void savedChoiceReadsBack() {
        for (int def : new int[] {AutoStop.KEYBOARD_DEFAULT, AutoStop.OTHER_DEFAULT}) {
            for (int i = 0; i < AutoStop.CHOICES.length; i++) {
                String saved = AutoStop.value(i, def);
                assertEquals(i, AutoStop.index(saved, def));
                assertEquals(AutoStop.CHOICES[i] * 1000, AutoStop.millis(saved, def));
            }
        }
    }
}
