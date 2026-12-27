package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;

import org.junit.Test;

public class ExtraKeysTest {

    @Test
    public void closingPunctuationAttachesToWord() {
        assertEquals(1, ExtraKeys.spacesToRemove(",", "hello "));
        assertEquals(0, ExtraKeys.spacesToRemove(",", "hello"));
        assertEquals(1, ExtraKeys.spacesToRemove(")", "(hello "));
        assertEquals(0, ExtraKeys.spacesToRemove(".", "hello\n"));
        assertEquals(0, ExtraKeys.spacesToRemove("-", "hello "));
        assertEquals(".", ExtraKeys.textToCommit(".", "hello"));
    }

    @Test
    public void openingParenthesisGetsSpaceBefore() {
        assertEquals(" (", ExtraKeys.textToCommit("(", "hello"));
        assertEquals("(", ExtraKeys.textToCommit("(", "hello "));
        assertEquals("(", ExtraKeys.textToCommit("(", ""));
        assertEquals("(", ExtraKeys.textToCommit("(", "hello\n"));
        assertEquals(0, ExtraKeys.spacesToRemove("(", "hello "));
    }

    @Test
    public void noSeparatorRightAfterOpening() {
        assertTrue(ExtraKeys.noSpaceAfter("hello ("));
        assertFalse(ExtraKeys.noSpaceAfter("hello,"));
        assertFalse(ExtraKeys.noSpaceAfter("hello)"));
        assertFalse(ExtraKeys.noSpaceAfter(""));
    }

    @Test
    public void quoteOpensAfterEvenCount() {
        assertEquals(" \"", ExtraKeys.textToCommit("\"", "he said"));
        assertEquals("\"", ExtraKeys.textToCommit("\"", "he said "));
        assertEquals(0, ExtraKeys.spacesToRemove("\"", "he said "));
        assertEquals(" \"", ExtraKeys.textToCommit("\"", "\"a\" and"));
        assertTrue(ExtraKeys.noSpaceAfter("he said \""));
    }

    @Test
    public void quoteClosesAfterOddCount() {
        assertEquals(1, ExtraKeys.spacesToRemove("\"", "he said \"hi "));
        assertEquals("\"", ExtraKeys.textToCommit("\"", "he said \"hi "));
        assertFalse(ExtraKeys.noSpaceAfter("he said \"hi\""));
        // Only the current line counts.
        assertEquals(" \"", ExtraKeys.textToCommit("\"", "\"open\nnew"));
    }

    @Test
    public void dropsPunctuationTheModelRepeats() {
        assertEquals("and then", ExtraKeys.dropRepeated(", and then", "hello,"));
        assertEquals("and then", ExtraKeys.dropRepeated(",and then", "hello, "));
        assertEquals(". And", ExtraKeys.dropRepeated(". And", "hello,"));
        assertEquals(", and", ExtraKeys.dropRepeated(", and", "hello"));
        assertEquals("...", ExtraKeys.dropRepeated("...", "wait."));
        assertEquals("", ExtraKeys.dropRepeated(",", "hello,"));
        assertEquals("and", ExtraKeys.dropRepeated(" , and", "hello,"));
    }

    @Test
    public void deleteLastWord() {
        assertEquals(6, ExtraKeys.deleteWordLength("hello world"));
        assertEquals(7, ExtraKeys.deleteWordLength("hello world "));
        assertEquals(5, ExtraKeys.deleteWordLength("hello"));
        assertEquals(5, ExtraKeys.deleteWordLength("one\nworld"));
        assertEquals(1, ExtraKeys.deleteWordLength("one\n"));
        assertEquals(0, ExtraKeys.deleteWordLength(""));
    }

    @Test
    public void shiftCyclesCaseOfLastWord() {
        assertEquals("Maria", ExtraKeys.shiftWord("ask maria"));
        assertEquals("MARIA", ExtraKeys.shiftWord("ask Maria"));
        assertEquals("maria", ExtraKeys.shiftWord("ask MARIA"));
        // Dictated text ends with a space, which stays.
        assertEquals("Maria. ", ExtraKeys.shiftWord("ask maria. "));
        assertEquals("(\u00C9mile", ExtraKeys.shiftWord("(\u00E9mile"));
        assertEquals("I", ExtraKeys.shiftWord("i"));
        assertEquals("i", ExtraKeys.shiftWord("I"));
        assertEquals("STRA\u00DFE", ExtraKeys.shiftWord("Stra\u00DFe"));
        assertEquals("123", ExtraKeys.shiftWord("123"));
        assertEquals("", ExtraKeys.shiftWord("one\n"));
        assertEquals("", ExtraKeys.shiftWord(" "));
        assertEquals("", ExtraKeys.shiftWord(""));
    }

    @Test
    public void slotsFileRoundTrip() throws Exception {
        File dir = Files.createTempDirectory("keys").toFile();
        assertArrayEquals(ExtraKeys.defaults(), ExtraKeys.load(dir));
        String[] keys = {ExtraKeys.NONE, ExtraKeys.text("a\nb\\c"), ExtraKeys.SPACE,
                ExtraKeys.text("\uD83D\uDE18"), ExtraKeys.SHIFT, ExtraKeys.DELETE_WORD};
        ExtraKeys.save(dir, keys);
        assertArrayEquals(keys, ExtraKeys.load(dir));
        new File(dir, ExtraKeys.FILE).delete();
        dir.delete();
    }

    @Test
    public void malformedSlotsLoadAsNone() throws Exception {
        File dir = Files.createTempDirectory("extrakeys").toFile();
        Files.write(new File(dir, ExtraKeys.FILE).toPath(),
                "x\nt:\nt:a\na:bogus\na:space\n\n".getBytes("UTF-8"));
        assertArrayEquals(
                new String[] {ExtraKeys.NONE, ExtraKeys.NONE, "t:a", ExtraKeys.NONE,
                        ExtraKeys.SPACE, ExtraKeys.NONE},
                ExtraKeys.load(dir));
    }

    @Test
    public void countSkipsEmptySlots() {
        assertEquals(5, ExtraKeys.count(ExtraKeys.defaults()));
        assertEquals(1, ExtraKeys.count(new String[] {ExtraKeys.NONE, ExtraKeys.SPACE}));
        assertEquals(0, ExtraKeys.count(new String[] {ExtraKeys.NONE, ExtraKeys.NONE}));
    }
}
