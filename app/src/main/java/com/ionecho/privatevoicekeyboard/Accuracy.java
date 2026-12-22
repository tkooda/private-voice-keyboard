package com.ionecho.privatevoicekeyboard;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Word accuracy of a transcript against a reference text, for the Accuracy
 * line of a model test. Both texts are lowercased, lose their punctuation and
 * are split at spaces and hyphens. A run of number words becomes one number
 * when it reads as one: "twenty five" = 25, "nineteen thirteen" = 19 and 13.
 * A 4-digit numeral in the reference (a year) matches only the same digits;
 * every other number matches by value, in digits or in words.
 */
final class Accuracy {

    /** Number words and their values: units, teens, tens, hundred, thousand. */
    private static final Map<String, Integer> NUMBERS = new HashMap<>();
    static {
        String[] small = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight",
                "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
                "seventeen", "eighteen", "nineteen"};
        for (int i = 0; i < small.length; i++) NUMBERS.put(small[i], i);
        String[] tens = {"twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty",
                "ninety"};
        for (int i = 0; i < tens.length; i++) NUMBERS.put(tens[i], (i + 2) * 10);
        NUMBERS.put("hundred", 100);
        NUMBERS.put("thousand", 1000);
    }

    private Accuracy() {}

    /**
     * round(100 * (1 - errors / reference words)), at least 0, where errors is
     * the word-level edit distance; -1 when the reference has no words.
     */
    static int percent(String reference, String hypothesis) {
        List<Token> ref = tokens(reference);
        List<Token> hyp = tokens(hypothesis);
        if (ref.isEmpty()) return -1;
        int[] prev = new int[hyp.size() + 1];
        int[] cur = new int[hyp.size() + 1];
        for (int j = 0; j <= hyp.size(); j++) prev[j] = j;
        for (int i = 1; i <= ref.size(); i++) {
            cur[0] = i;
            for (int j = 1; j <= hyp.size(); j++) {
                int same = ref.get(i - 1).matches(hyp.get(j - 1)) ? 0 : 1;
                cur[j] = Math.min(prev[j - 1] + same, Math.min(prev[j], cur[j - 1]) + 1);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        double errors = prev[hyp.size()];
        return (int) Math.round(100 * Math.max(0, 1 - errors / ref.size()));
    }

    /** The number of words in a text, counted as {@link #percent} counts them. */
    static int words(String text) {
        return tokens(text).size();
    }

    /** A word, or a number with its value. */
    private static final class Token {
        /** The word, or the digits of a numeral. */
        final String text;
        /** The value of a number; -1 for a word. */
        final long value;
        final boolean numeral;

        Token(String text, long value, boolean numeral) {
            this.text = text;
            this.value = value;
            this.numeral = numeral;
        }

        /** Whether a word of the transcript matches this word of the reference. */
        boolean matches(Token t) {
            if (value < 0) return t.value < 0 && text.equals(t.text);
            if (numeral && text.length() == 4) return t.numeral && text.equals(t.text);
            return value == t.value;
        }
    }

    private static List<Token> tokens(String text) {
        List<Token> out = new ArrayList<>();
        long thousands = 0;
        long rest = 0;
        int last = -1; // value of the previous number word; -1 = no number open
        for (String w : split(text)) {
            Integer v = NUMBERS.get(w);
            if (last >= 0 && (v == null || !continues(v, last, rest, thousands))) {
                out.add(new Token("", thousands + rest, false));
                thousands = 0;
                rest = 0;
                last = -1;
            }
            if (v == null) {
                out.add(word(w));
                continue;
            }
            if (v == 1000) {
                thousands = Math.max(rest, 1) * 1000;
                rest = 0;
            } else if (v == 100) {
                rest = Math.max(rest, 1) * 100;
            } else {
                rest += v;
            }
            last = v;
        }
        if (last >= 0) out.add(new Token("", thousands + rest, false));
        return out;
    }

    /** Whether number word {@code v} continues the number read so far. */
    private static boolean continues(int v, int last, long rest, long thousands) {
        if (v < 10) return last >= 20;                 // "twenty five", "hundred five"
        if (v < 100) return last >= 100;               // "hundred twelve", "thousand twenty"
        if (v == 100) return last < 100 && rest < 100; // "five hundred", not "hundred hundred"
        return last != 1000 && thousands == 0;         // "two thousand", not "thousand thousand"
    }

    /** A word that is not a number word: a numeral (up to 18 digits) or plain text. */
    private static Token word(String w) {
        boolean digits = w.length() <= 18;
        for (int i = 0; i < w.length() && digits; i++) {
            digits = w.charAt(i) >= '0' && w.charAt(i) <= '9';
        }
        return digits ? new Token(w, Long.parseLong(w), true) : new Token(w, -1, false);
    }

    /** Lowercase words: split at spaces and dashes, other punctuation dropped. */
    private static List<String> split(String text) {
        List<String> words = new ArrayList<>();
        if (text == null) return words;
        String s = text.toLowerCase(Locale.ROOT);
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            int c = s.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isLetterOrDigit(c)) {
                word.appendCodePoint(c);
            } else if (Character.isWhitespace(c) || Character.isSpaceChar(c)
                    || Character.getType(c) == Character.DASH_PUNCTUATION) {
                if (word.length() > 0) words.add(word.toString());
                word.setLength(0);
            }
        }
        if (word.length() > 0) words.add(word.toString());
        return words;
    }
}
