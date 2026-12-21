package dev.notune.transcribe;

import static org.junit.Assert.assertEquals;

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
        return new TextRules(smartCaps, "", NONE);
    }

    private static TextRules replace(List<TextRules.Rule> rules) {
        return new TextRules(false, "", rules);
    }

    @Test
    public void allOffKeepsTextUnchanged() {
        assertEquals(" Hello world. ", new TextRules(false, "", NONE).apply(" Hello world. ", "x"));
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
        TextRules t = new TextRules(false, ".", NONE);
        assertEquals("Hello world", t.apply("Hello world.", ""));
        assertEquals("Hello world", t.apply("Hello world. ", ""));
        assertEquals("Wait...", t.apply("Wait...", ""));
        assertEquals("Really?", t.apply("Really?", ""));
        assertEquals("One. Two", t.apply("One. Two.", ""));
    }

    @Test
    public void stripsConfiguredChars() {
        TextRules t = new TextRules(false, ".?!", NONE);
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
        TextRules t = new TextRules(true, ".", TextRules.defaultRules());
        assertEquals("then, we go", t.apply("Then comma we go.", "and "));
    }

    @Test
    public void spokenPeriodSurvivesTrailingStrip() {
        TextRules t = new TextRules(false, ".", TextRules.defaultRules());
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
}
