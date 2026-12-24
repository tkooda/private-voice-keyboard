package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class AccuracyTest {

    /** The text of the test clip (assets/bench_clip.txt). */
    private static final String CLIP = "In 1913, when Anthony Patch was twenty-five, two years"
            + " were already gone since irony, the Holy Ghost of this later day, had,"
            + " theoretically at least, descended upon him.";

    private static final double EPS = 1e-9;

    private static List<String> words(String... w) {
        return Arrays.asList(w);
    }

    @Test
    public void substitutionIsTheCharacterDistanceOverTheLongerWord() {
        assertEquals(0.25, Accuracy.cost("930", "9:30"), EPS);
        assertEquals(0.25, Accuracy.cost("9:30", "930"), EPS);
        double siobhan = Accuracy.cost("Siobhan", "Shivon");
        assertTrue(siobhan > 0 && siobhan < 1);
        assertEquals(Accuracy.substitution("siobhan", "shivon"), siobhan, EPS);
        assertEquals(1.0, Accuracy.cost("abc", "xyz"), EPS);
        assertEquals(0.0, Accuracy.substitution("same", "same"), EPS);
    }

    @Test
    public void insertionsAndDeletionsCostOne() {
        assertEquals(1.0, Accuracy.cost("a b c d", "a c d"), EPS);
        assertEquals(1.0, Accuracy.cost("a b c d", "a b b c d"), EPS);
        assertEquals(2.0, Accuracy.cost("a b", ""), EPS);
        assertEquals(0.0, Accuracy.cost("", ""), EPS);
        assertEquals(75.0, Accuracy.percent("a b c d", "a c d"), EPS);
        assertEquals(0.0, Accuracy.percent("a b", "x y z w v"), EPS);
    }

    @Test
    public void identicalAfterNormalizationCostsZero() {
        assertEquals(0.0, Accuracy.cost(CLIP, "in 1913 when anthony patch was 25 two years"
                + " were already gone since irony the holy ghost of this later day had"
                + " theoretically at least descended upon him"), EPS);
        assertEquals(0.0, Accuracy.cost("Don't stop, well-known", "dont stop well known"), EPS);
        assertEquals(0.0, Accuracy.cost("a\u2014b", "a b"), EPS);
        assertEquals(0.0, Accuracy.cost("caf\u00e9", "CAF\u00c9"), EPS);
        assertEquals(0.0, Accuracy.cost("At 9:00 a.m.", "at nine am"), EPS);
        assertEquals(0.0, Accuracy.cost("at 9:30 p.m.", "At 9:30pm."), EPS);
        assertEquals(0.0, Accuracy.cost("It costs 1,000 dollars.", "it costs one thousand dollars"),
                EPS);
        assertEquals(100.0, Accuracy.percent(CLIP, CLIP), EPS);
    }

    @Test
    public void numberWordsBecomeDigits() {
        assertEquals(words("25"), Accuracy.normalize("twenty-five"));
        assertEquals(words("25"), Accuracy.normalize("twenty five"));
        assertEquals(words("1913"), Accuracy.normalize("one thousand nine hundred thirteen"));
        assertEquals(words("19", "13"), Accuracy.normalize("nineteen thirteen"));
        assertEquals(words("112"), Accuracy.normalize("one hundred twelve"));
        assertEquals(words("500000"), Accuracy.normalize("five hundred thousand"));
        assertEquals(words("25", "2", "years"), Accuracy.normalize("twenty-five, two years"));
        assertEquals(words("1", "2"), Accuracy.normalize("one two"));
        assertEquals(words("3.5"), Accuracy.normalize("3.5."));
    }

    @Test
    public void spokenTimesBecomeClockTimes() {
        assertEquals(words("9:30"), Accuracy.normalize("nine thirty"));
        assertEquals(words("12:25", "pm"), Accuracy.normalize("twelve twenty-five p.m."));
        assertEquals(words("10:15", "am"), Accuracy.normalize("ten fifteen AM"));
        assertEquals(words("9", "am"), Accuracy.normalize("9am"));
        assertEquals(words("9"), Accuracy.normalize("9:00"));
        // Not an hour 1 to 12, or not minutes 10 to 59: plain numbers.
        assertEquals(words("19", "13"), Accuracy.normalize("nineteen thirteen"));
        assertEquals(words("9", "5"), Accuracy.normalize("nine five"));
        assertEquals(0.0, Accuracy.cost("Meet at 9:30.", "meet at nine thirty"), EPS);
    }

    @Test
    public void percentBecomesASign() {
        assertEquals(words("25%"), Accuracy.normalize("25%"));
        assertEquals(words("25%"), Accuracy.normalize("twenty five percent"));
        assertEquals(words("25%"), Accuracy.normalize("25 %"));
        assertEquals(words("3.5%"), Accuracy.normalize("3.5 percent"));
        assertEquals(words("a", "percent"), Accuracy.normalize("a percent"));
        assertEquals(0.0, Accuracy.cost("Up 25%.", "up twenty-five percent"), EPS);
    }

    @Test
    public void emailsAndUrlsKeepTheirPunctuation() {
        assertEquals(words("mail", "jo.doe@example.com"),
                Accuracy.normalize("Mail jo.doe@example.com."));
        assertEquals(words("https://example.com/a-b"),
                Accuracy.normalize("(https://example.com/a-b)"));
        assertEquals(words("www.example.com"), Accuracy.normalize("www.example.com,"));
    }

    @Test
    public void testClip() {
        assertEquals(28, Accuracy.words(CLIP));
        // The year in words: 1913 for 19 (2 of 4 letters) and 13 inserted.
        assertEquals(1.5, Accuracy.cost(CLIP, CLIP.replace("1913", "nineteen thirteen")), EPS);
        // One letter pair swapped: 2 of 5 letters.
        assertEquals(0.4, Accuracy.cost(CLIP, CLIP.replace("Patch", "Pacht")), EPS);
        assertEquals(100 * (1 - 0.4 / 28), Accuracy.percent(CLIP, CLIP.replace("Patch", "Pacht")),
                EPS);
    }

    @Test
    public void clipsSumCostAndWords() {
        List<String[]> clips = Arrays.asList(
                new String[] {"a b c d", "a c d"},                // cost 1, 4 words
                new String[] {"at 930", "at 9:30"},               // cost 0.25, 2 words
                new String[] {"one two three four", "1 2 3 4"});  // cost 0, 4 words
        assertEquals(100 * (1 - 1.25 / 10), Accuracy.percent(clips), EPS);
        assertEquals(Accuracy.percent("a b", "a b"),
                Accuracy.percent(Collections.singletonList(new String[] {"a b", "a b"})), EPS);
        // A clip without reference words adds only its cost.
        assertEquals(50.0, Accuracy.percent(Arrays.asList(new String[] {"a b", "a b"},
                new String[] {"", "x"})), EPS);
    }

    @Test
    public void emptyOrMissingText() {
        assertEquals(-1, Accuracy.percent("", "anything"), EPS);
        assertEquals(-1, Accuracy.percent(null, null), EPS);
        assertEquals(-1, Accuracy.percent("...", "a"), EPS);
        assertEquals(-1, Accuracy.percent(Collections.<String[]>emptyList()), EPS);
        assertEquals(0, Accuracy.percent("a", null), EPS);
        assertEquals(0, Accuracy.words(null));
        assertEquals(0, Accuracy.words(" ,.- "));
    }

    @Test
    public void longNumeralsAreWords() {
        assertEquals(0.0, Accuracy.cost("12345678901234567890", "12345678901234567890"), EPS);
        assertEquals(0.05, Accuracy.cost("12345678901234567890", "12345678901234567891"), EPS);
    }
}
