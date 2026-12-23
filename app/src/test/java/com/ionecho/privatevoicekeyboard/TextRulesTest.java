package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class TextRulesTest {

    private static final List<TextRules.Rule> NONE = Collections.emptyList();

    private static List<TextRules.Rule> rules(String... pairs) {
        List<TextRules.Rule> list = new ArrayList<>();
        for (int i = 0; i < pairs.length; i += 2) list.add(new TextRules.Rule(pairs[i], pairs[i + 1]));
        return list;
    }

    private static TextRules caps(boolean smartCaps) {
        return caps(smartCaps ? TextRules.FIRST_SMART : TextRules.FIRST_UNCHANGED);
    }

    private static TextRules caps(String firstLetter) {
        return new TextRules(firstLetter, "", "", NONE);
    }

    private static TextRules replace(List<TextRules.Rule> rules) {
        return new TextRules(TextRules.FIRST_UNCHANGED, "", "", rules);
    }

    @Test
    public void allOffKeepsTextUnchanged() {
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, "", "", NONE);
        assertEquals(" Hello world. ", t.apply(" Hello world. ", "x"));
    }

    @Test
    public void smartCapsLowercasesMidSentence() {
        assertEquals("how are you", caps(true).apply("How are you", "Hello "));
    }

    @Test
    public void smartCapsKeepsCapitalAtStartOrAfterSentence() {
        assertEquals("How are you", caps(true).apply("How are you", ""));
        assertEquals("How are you", caps(true).apply("How are you", null));
        assertEquals("How are you", caps(true).apply("How are you", "  \n"));
        assertEquals("How are you", caps(true).apply("How are you", "Hi. "));
        assertEquals("How are you", caps(true).apply("How are you", "Really?\n"));
        assertEquals("How are you", caps(true).apply("How are you", "Wow!"));
    }

    @Test
    public void smartCapsKeepsIAndAllCaps() {
        assertEquals("I think so", caps(true).apply("I think so", "and "));
        assertEquals("I'm here", caps(true).apply("I'm here", "and "));
        assertEquals("I'll go", caps(true).apply("I'll go", "and "));
        assertEquals("I've been", caps(true).apply("I've been", "and "));
        assertEquals("I'd say", caps(true).apply("I'd say", "and "));
        assertEquals("NASA said", caps(true).apply("NASA said", "and "));
        assertEquals("a dog", caps(true).apply("A dog", "and "));
        assertEquals("it", caps(true).apply("It", "and "));
    }

    @Test
    public void smartCapsOffKeepsModelCapital() {
        assertEquals("How are you", caps(false).apply("How are you", "Hello "));
    }

    @Test
    public void stripsTrailingPeriodButKeepsEllipsis() {
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, ".", "", NONE);
        assertEquals("Hello world", t.apply("Hello world.", ""));
        assertEquals("Hello world", t.apply("Hello world. ", ""));
        assertEquals("Wait...", t.apply("Wait...", ""));
        assertEquals("Really?", t.apply("Really?", ""));
        assertEquals("One. Two", t.apply("One. Two.", ""));
    }

    @Test
    public void stripsConfiguredChars() {
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, ".?!", "", NONE);
        assertEquals("Really", t.apply("Really?", ""));
        assertEquals("Wow", t.apply("Wow!", ""));
    }

    @Test
    public void spokenPunctuationAbsorbsModelPunctuation() {
        TextRules t = replace(TextRules.defaultRules());
        assertEquals("hello, world", t.apply("hello Comma, world", ""));
        assertEquals("hello, world", t.apply("hello comma world", ""));
        assertEquals("Hello.", t.apply("Hello Period.", ""));
        assertEquals("Hello.", t.apply("Hello period", ""));
        assertEquals("Are you there?", t.apply("Are you there question mark", ""));
        assertEquals("Stop! Now", t.apply("Stop exclamation point. Now", ""));
        assertEquals("Note: milk", t.apply("Note colon milk", ""));
    }

    @Test
    public void lowercasesModelCapitalAfterAbsorbedSentenceEnd() {
        TextRules t = replace(TextRules.defaultRules());
        assertEquals("hello, how are you", t.apply("hello comma. How are you", ""));
        assertEquals("hello, I think", t.apply("hello comma. I think", ""));
        assertEquals("Hi. How", t.apply("Hi period. How", ""));
    }

    @Test
    public void multiWordAndLongestFirst() {
        TextRules t = replace(rules("mark", "M", "question mark", "?"));
        assertEquals("Why?", t.apply("Why question   mark", ""));
        assertEquals("Why M", t.apply("Why mark", ""));
    }

    @Test
    public void wholeWordsOnly() {
        TextRules t = replace(TextRules.defaultRules());
        assertEquals("periodic commas", t.apply("periodic commas", ""));
    }

    @Test
    public void emojiReplacement() {
        String kiss = "\uD83D\uDE18";
        TextRules t = replace(rules("kissy face emoji", kiss));
        assertEquals("love you " + kiss, t.apply("love you Kissy face emoji", ""));
    }

    @Test
    public void replacementIsNotMatchedAgain() {
        TextRules t = replace(rules("foo", "bar", "bar", "baz"));
        assertEquals("bar baz", t.apply("foo bar", ""));
    }

    @Test
    public void emptyReplacementDeletesWord() {
        TextRules t = replace(rules("um", ""));
        assertEquals("so I think", t.apply("so um I think", ""));
        assertEquals("I think", t.apply("Um I think", ""));
    }

    @Test
    public void pipelineOrder() {
        TextRules t = new TextRules(TextRules.FIRST_SMART, ".", "", TextRules.defaultRules());
        assertEquals("then, we go", t.apply("Then comma we go.", "and "));
    }

    @Test
    public void spokenPeriodSurvivesTrailingStrip() {
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, ".", "", TextRules.defaultRules());
        assertEquals("I am done.", t.apply("I am done period", ""));
        assertEquals("I am done.", t.apply("I am done period.", ""));
        assertEquals("Well...", t.apply("Well... ", ""));
    }

    @Test
    public void openingPunctuationIsLiteral() {
        TextRules t = replace(rules("dash", "-"));
        assertEquals("hello - world", t.apply("hello dash world", ""));
    }

    @Test
    public void deletedFirstWordTakesItsPunctuation() {
        assertEquals("hello", replace(rules("um", "")).apply("Um, hello", ""));
    }

    @Test
    public void rulesFileRoundTrip() {
        List<TextRules.Rule> in = rules("tab\there", "a\nb\\c", "kissy face emoji", "\uD83D\uDE18",
                "x => y", "");
        List<TextRules.Rule> out = TextRules.parseRules(TextRules.formatRules(in));
        assertEquals(in.size(), out.size());
        for (int i = 0; i < in.size(); i++) {
            assertEquals(in.get(i).from, out.get(i).from);
            assertEquals(in.get(i).to, out.get(i).to);
        }
    }

    @Test
    public void punctuationDetection() {
        assertEquals(Arrays.asList(true, true, false, false, false),
                Arrays.asList(TextRules.isPunctuation(","), TextRules.isPunctuation("?!"),
                        TextRules.isPunctuation(""), TextRules.isPunctuation("\uD83D\uDE18"),
                        TextRules.isPunctuation("abc")));
    }

    @Test
    public void newRuleStartsAlwaysUnlessItTypesPunctuation() {
        assertTrue(TextRules.startsAlways(""));
        assertTrue(TextRules.startsAlways("hello"));
        assertTrue(TextRules.startsAlways("\uD83D\uDE18"));
        assertTrue(TextRules.startsAlways(", ok"));
        assertTrue(TextRules.startsAlways("("));
        assertFalse(TextRules.startsAlways(","));
        assertFalse(TextRules.startsAlways("?!"));
        assertFalse(TextRules.startsAlways("..."));
    }

    @Test
    public void presetRulesAreThePunctuationRulesThatStartSmart() {
        for (TextRules.Rule r : TextRules.defaultRules()) {
            assertEquals(r.from, r.always, TextRules.startsAlways(r.to));
        }
    }

    @Test
    public void smartCapsKeepsCapitalAfterNewline() {
        assertEquals("How are you", caps(true).apply("How are you", "hello,\n"));
        assertEquals("How are you", caps(true).apply("How are you", "hello,\n  "));
    }

    @Test
    public void apostrophesMatchEitherForm() {
        assertEquals("do not go", replace(rules("don't", "do not")).apply("don\u2019t go", ""));
        assertEquals("do not go", replace(rules("don\u2019t", "do not")).apply("don't go", ""));
        assertEquals("it\u2019s do not", replace(rules("don't", "do not")).apply("it\u2019s don\u2019t", ""));
    }

    @Test
    public void smartMatchSkipsNounUse() {
        TextRules t = replace(rules("period", "."));
        assertEquals("a period of time", t.apply("a period of time", ""));
        assertEquals("the period of", t.apply("the period of", ""));
        assertEquals("The Period ends", t.apply("The Period ends", ""));
        assertEquals("period ends", t.apply("period ends", "it was the"));
        assertEquals("done.", t.apply("done period", ""));
    }

    @Test
    public void alwaysModeReplacesNounUse() {
        List<TextRules.Rule> always = new ArrayList<>();
        always.add(new TextRules.Rule("period", ".", true));
        assertEquals("a.", replace(always).apply("a period", ""));
        assertEquals("a. of", replace(always).apply("a period of", ""));
    }

    @Test
    public void rulesFileKeepsModeAndReadsOldFormat() {
        List<TextRules.Rule> in = new ArrayList<>();
        in.add(new TextRules.Rule("period", ".", true));
        in.add(new TextRules.Rule("comma", ",", false));
        List<TextRules.Rule> out = TextRules.parseRules(TextRules.formatRules(in));
        assertEquals(true, out.get(0).always);
        assertEquals(".", out.get(0).to);
        assertEquals(false, out.get(1).always);
        TextRules.Rule old = TextRules.parseRules("comma\t,\n").get(0);
        assertEquals("comma", old.from);
        assertEquals(",", old.to);
        assertEquals(false, old.always);
    }

    @Test
    public void firstLetterUnchangedKeepsEveryCapital() {
        TextRules t = caps(TextRules.FIRST_UNCHANGED);
        assertEquals("How are you", t.apply("How are you", "Hello "));
        assertEquals("How are you", t.apply("How are you", "Hi. "));
        assertEquals("I think so", t.apply("I think so", "and "));
        assertEquals("I'm here", t.apply("I'm here", "and "));
        assertEquals("NASA said", t.apply("NASA said", "and "));
        assertEquals("A dog", t.apply("A dog", "and "));
    }

    @Test
    public void firstLetterSmartLowercasesOnlyMidSentence() {
        TextRules t = caps(TextRules.FIRST_SMART);
        assertEquals("how are you", t.apply("How are you", "Hello "));
        assertEquals("How are you", t.apply("How are you", "Hi. "));
        assertEquals("I think so", t.apply("I think so", "and "));
        assertEquals("I'm here", t.apply("I'm here", "and "));
        assertEquals("NASA said", t.apply("NASA said", "and "));
        assertEquals("a dog", t.apply("A dog", "and "));
    }

    @Test
    public void firstLetterLowerAlsoLowercasesSentenceStart() {
        TextRules t = caps(TextRules.FIRST_LOWER);
        assertEquals("how are you", t.apply("How are you", "Hello "));
        assertEquals("how are you", t.apply("How are you", "Hi. "));
        assertEquals("how are you", t.apply("How are you", null));
        assertEquals("I think so", t.apply("I think so", ""));
        assertEquals("I'm here", t.apply("I'm here", ""));
        assertEquals("NASA said", t.apply("NASA said", ""));
        assertEquals("a dog", t.apply("A dog", ""));
    }

    @Test
    public void stripsOneLongerMarkBeforeSingleCharacters() {
        String smile = "\uD83D\uDE00";
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, ".", " ... ?! " + smile, NONE);
        assertEquals("Wait", t.apply("Wait...", ""));
        assertEquals("Wait", t.apply("Wait... ", ""));
        assertEquals("Wait.", t.apply("Wait....", ""));
        assertEquals("Really", t.apply("Really?!", ""));
        assertEquals("Nice", t.apply("Nice" + smile, ""));
        assertEquals("Done", t.apply("Done.", ""));
        assertEquals("Hm..", t.apply("Hm..", ""));
        assertEquals("..", t.apply("..", ""));
    }

    @Test
    public void longestMarkWinsAndSingleMarksJoinTheCharacters() {
        assertEquals("Wait", new TextRules(TextRules.FIRST_UNCHANGED, "", ".. ...", NONE)
                .apply("Wait...", ""));
        TextRules t = new TextRules(TextRules.FIRST_UNCHANGED, ".", "~", NONE);
        assertEquals("Hi", t.apply("Hi.~", ""));
        assertEquals("Hi", t.apply("Hi~", ""));
    }

    @Test
    public void firstLetterFallsBackToOldMarker() throws Exception {
        File dir = Files.createTempDirectory("rules").toFile();
        File marker = new File(dir, TextRules.SMART_CAPS_OFF);
        File mode = new File(dir, TextRules.FIRST_LETTER);
        assertEquals(TextRules.FIRST_SMART, TextRules.readFirstLetter(dir));
        assertEquals("how are you", TextRules.load(dir).apply("How are you", "Hello "));
        assertTrue(marker.createNewFile());
        assertEquals(TextRules.FIRST_UNCHANGED, TextRules.readFirstLetter(dir));
        assertEquals("How are you", TextRules.load(dir).apply("How are you", "Hello "));
        Files.write(mode.toPath(), " lower\n".getBytes("UTF-8"));
        assertEquals(TextRules.FIRST_LOWER, TextRules.readFirstLetter(dir));
        assertEquals("how are you", TextRules.load(dir).apply("How are you", ""));
        Files.write(mode.toPath(), "bogus".getBytes("UTF-8"));
        assertEquals(TextRules.FIRST_UNCHANGED, TextRules.readFirstLetter(dir));
        marker.delete();
        assertEquals(TextRules.FIRST_SMART, TextRules.readFirstLetter(dir));
        mode.delete();
        dir.delete();
    }

    @Test
    public void loadReadsOtherMarksUnlessStripIsOff() throws Exception {
        File dir = Files.createTempDirectory("rules").toFile();
        File other = new File(dir, TextRules.STRIP_OTHER);
        File off = new File(dir, TextRules.STRIP_TRAILING_OFF);
        Files.write(other.toPath(), "...\n".getBytes("UTF-8"));
        assertEquals("Wait", TextRules.load(dir).apply("Wait...", ""));
        assertTrue(off.createNewFile());
        assertEquals("Wait...", TextRules.load(dir).apply("Wait...", ""));
        other.delete();
        off.delete();
        dir.delete();
    }

    @Test
    public void readStripMarksIsEmptyWhileStripIsOff() throws Exception {
        File dir = Files.createTempDirectory("rules").toFile();
        File chars = new File(dir, TextRules.STRIP_CHARS);
        File other = new File(dir, TextRules.STRIP_OTHER);
        File off = new File(dir, TextRules.STRIP_TRAILING_OFF);
        assertEquals(Arrays.asList(".", ""), Arrays.asList(TextRules.readStripMarks(dir)));
        Files.write(chars.toPath(), ",?".getBytes("UTF-8"));
        Files.write(other.toPath(), "... :)\n".getBytes("UTF-8"));
        assertEquals(Arrays.asList(",?", "... :)"), Arrays.asList(TextRules.readStripMarks(dir)));
        // An empty characters file means no characters, not the default.
        Files.write(chars.toPath(), new byte[0]);
        assertEquals(Arrays.asList("", "... :)"), Arrays.asList(TextRules.readStripMarks(dir)));
        assertTrue(off.createNewFile());
        assertEquals(Arrays.asList("", ""), Arrays.asList(TextRules.readStripMarks(dir)));
        chars.delete();
        other.delete();
        off.delete();
        dir.delete();
    }

    private static String summary(String chars, String other) {
        String[] names = {"period", "comma", "question mark", "exclamation", "colon", "semicolon"};
        return TextRules.stripSummary(chars, other, names, "None");
    }

    @Test
    public void stripSummaryNamesTheMarks() {
        assertEquals("None", summary("", ""));
        assertEquals("None", summary(" ", "  "));
        assertEquals("Period", summary(".", ""));
        assertEquals("Period, comma", summary(",.", ""));
        assertEquals("Period +2", summary("?,.", ""));
        assertEquals("Question mark", summary("", "?"));
        assertEquals("Period", summary(".", "."));
        assertEquals("Period, ...", summary(".", " ... "));
        assertEquals("Period +2", summary(".", "... :)"));
        assertEquals("-, ...", summary("-", "... ..."));
        assertEquals("Colon, semicolon", summary(";:", ""));
    }

    @Test
    public void otherMarksKeepTheMarksWithoutABox() {
        assertEquals("", TextRules.otherMarks(".", ""));
        assertEquals("", TextRules.otherMarks(". ,;", "  "));
        assertEquals("- )", TextRules.otherMarks(".-)", ""));
        assertEquals("... :)", TextRules.otherMarks("", " ...  :) "));
        assertEquals("- ...", TextRules.otherMarks("-.", "- ..."));
        assertEquals(",", TextRules.otherMarks("", ","));
        assertEquals("\uD83D\uDE00", TextRules.otherMarks("\uD83D\uDE00", ""));
    }

    @Test
    public void otherMarksRemoveTheSameAsTheOldCharacters() {
        // An old ".)" saved again from the dialog: "." checked, ")" in Other.
        TextRules before = new TextRules(TextRules.FIRST_UNCHANGED, ".)", "", NONE);
        TextRules after = new TextRules(TextRules.FIRST_UNCHANGED, ".",
                TextRules.otherMarks(".)", ""), NONE);
        for (String text : new String[] {"Hi.)", "Hi)", "Hi.", "Wait...", "Hi .) "}) {
            assertEquals(before.apply(text, ""), after.apply(text, ""));
        }
    }
}
