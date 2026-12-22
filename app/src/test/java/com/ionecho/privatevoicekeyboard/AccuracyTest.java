package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class AccuracyTest {

    /** The text of the test clip (assets/bench_clip.txt). */
    private static final String CLIP = "In 1913, when Anthony Patch was twenty-five, two years"
            + " were already gone since irony, the Holy Ghost of this later day, had,"
            + " theoretically at least, descended upon him.";

    @Test
    public void yearMatchesOnlyTheSameDigits() {
        assertEquals(100, Accuracy.percent("1913", "1913"));
        assertEquals(0, Accuracy.percent("1913", "nineteen thirteen"));
        assertEquals(0, Accuracy.percent("1913", "nineteen-thirteen"));
        assertEquals(0, Accuracy.percent("1913", "one thousand nine hundred thirteen"));
        assertEquals(0, Accuracy.percent("1913", "1914"));
    }

    @Test
    public void otherNumbersMatchByValue() {
        assertEquals(100, Accuracy.percent("twenty-five", "twenty-five"));
        assertEquals(100, Accuracy.percent("twenty-five", "twenty five"));
        assertEquals(100, Accuracy.percent("twenty-five", "25"));
        assertEquals(100, Accuracy.percent("25", "twenty five"));
        assertEquals(0, Accuracy.percent("twenty-five", "26"));
        assertEquals(100, Accuracy.percent("one thousand nine hundred thirteen", "1913"));
        assertEquals(100, Accuracy.percent("two thousand nineteen", "2019"));
        assertEquals(100, Accuracy.percent("nineteen hundred", "1900"));
        assertEquals(100, Accuracy.percent("one hundred twelve", "112"));
        assertEquals(100, Accuracy.percent("hundred", "100"));
        assertEquals(100, Accuracy.percent("five hundred thousand", "500000"));
    }

    @Test
    public void numberWordsMergeOnlyWhileTheyReadAsOneNumber() {
        // "twenty-five, two years" = 25, 2 and "years".
        assertEquals(3, Accuracy.words("twenty-five, two years"));
        assertEquals(100, Accuracy.percent("twenty-five, two years", "25 2 years"));
        assertEquals(100, Accuracy.percent("twenty-five, two years", "twenty five two years"));
        assertEquals(33, Accuracy.percent("twenty-five, two years", "27 years"));
        assertEquals(2, Accuracy.words("nineteen thirteen"));
        assertEquals(1, Accuracy.words("one hundred twenty five"));
        assertEquals(2, Accuracy.words("thousand thousand"));
        assertEquals(2, Accuracy.words("hundred hundred"));
        assertEquals(2, Accuracy.words("one two"));
    }

    @Test
    public void testClip() {
        assertEquals(28, Accuracy.words(CLIP));
        assertEquals(100, Accuracy.percent(CLIP, CLIP));
        // Case, punctuation and the way numbers are written do not count.
        assertEquals(100, Accuracy.percent(CLIP, "in 1913 when anthony patch was 25 two years"
                + " were already gone since irony the holy ghost of this later day had"
                + " theoretically at least descended upon him"));
        // The year in words: 1 substitution and 1 insertion in 28 words.
        assertEquals(93, Accuracy.percent(CLIP, CLIP.replace("1913", "nineteen thirteen")));
        // One wrong word.
        assertEquals(96, Accuracy.percent(CLIP, CLIP.replace("Patch", "Pacht")));
    }

    @Test
    public void errorsAreTheWordEditDistance() {
        assertEquals(75, Accuracy.percent("a b c d", "a x c d"));
        assertEquals(75, Accuracy.percent("a b c d", "a c d"));
        assertEquals(75, Accuracy.percent("a b c d", "a b b c d"));
        assertEquals(0, Accuracy.percent("a b", "x y z w v"));
        assertEquals(0, Accuracy.percent("a b", ""));
    }

    @Test
    public void normalization() {
        assertEquals(100, Accuracy.percent("Don't stop, well-known", "dont stop well known"));
        assertEquals(100, Accuracy.percent("a\u2014b", "a b"));
        assertEquals(100, Accuracy.percent("caf\u00e9", "CAF\u00c9"));
    }

    @Test
    public void emptyOrMissingText() {
        assertEquals(-1, Accuracy.percent("", "anything"));
        assertEquals(-1, Accuracy.percent(null, null));
        assertEquals(-1, Accuracy.percent("...", "a"));
        assertEquals(0, Accuracy.percent("a", null));
        assertEquals(0, Accuracy.words(null));
        assertEquals(0, Accuracy.words(" ,.- "));
    }

    @Test
    public void longNumeralsAreWords() {
        assertEquals(100, Accuracy.percent("12345678901234567890", "12345678901234567890"));
        assertEquals(0, Accuracy.percent("12345678901234567890", "12345678901234567891"));
    }
}
