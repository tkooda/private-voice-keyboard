package com.ionecho.privatevoicekeyboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Word accuracy of transcripts against reference texts, for the Accuracy
 * line of a model test. Both texts are normalized: lowercased, split at
 * spaces and dashes, punctuation dropped except inside numbers ("3.5",
 * "9:30"), emails and URLs. Number words become digits: "twenty five" = 25,
 * "nine thirty" = 9:30; "percent" after a number becomes "%" ("25%"); "a.m."
 * and "p.m." become "am" and "pm"; "9:00" becomes "9". The words are then
 * aligned: a substitution costs the character edit distance of the two words
 * divided by the longer length (0 to 1), an insertion or deletion 1.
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

    /** The accuracy in percent of one transcript: {@link #percent(List)} of one clip. */
    static double percent(String reference, String hypothesis) {
        return percent(Collections.singletonList(new String[] {reference, hypothesis}));
    }

    /**
     * The accuracy in percent of several clips, each a {reference,
     * hypothesis} pair: max(0, 100 * (1 - total cost / total reference
     * words)), with cost and words summed over all clips; -1 when the
     * references have no words.
     */
    static double percent(List<String[]> clips) {
        double cost = 0;
        int words = 0;
        for (String[] clip : clips) {
            List<String> ref = normalize(clip[0]);
            cost += cost(ref, normalize(clip[1]));
            words += ref.size();
        }
        if (words == 0) return -1;
        return Math.max(0, 100 * (1 - cost / words));
    }

    /** The alignment cost of a transcript against its reference. */
    static double cost(String reference, String hypothesis) {
        return cost(normalize(reference), normalize(hypothesis));
    }

    /** The number of words in a text, counted as {@link #percent} counts them. */
    static int words(String text) {
        return normalize(text).size();
    }

    /** The least total cost of turning {@code ref} into {@code hyp}. */
    private static double cost(List<String> ref, List<String> hyp) {
        double[] prev = new double[hyp.size() + 1];
        double[] cur = new double[hyp.size() + 1];
        for (int j = 0; j <= hyp.size(); j++) prev[j] = j;
        for (int i = 1; i <= ref.size(); i++) {
            cur[0] = i;
            for (int j = 1; j <= hyp.size(); j++) {
                double sub = prev[j - 1] + substitution(ref.get(i - 1), hyp.get(j - 1));
                cur[j] = Math.min(sub, Math.min(prev[j], cur[j - 1]) + 1);
            }
            double[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[hyp.size()];
    }

    /** The character edit distance of two words over the longer length (0 to 1). */
    static double substitution(String a, String b) {
        if (a.equals(b)) return 0;
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int same = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(prev[j - 1] + same, Math.min(prev[j], cur[j - 1]) + 1);
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return (double) prev[b.length()] / Math.max(a.length(), b.length());
    }

    /** The normalized words of a text. */
    static List<String> normalize(String text) {
        List<String> pieces = new ArrayList<>();
        if (text == null) return pieces;
        for (String raw : text.toLowerCase(Locale.ROOT).split("[\\s\\p{Z}]+")) {
            if (isAddress(raw)) {
                pieces.add(trim(raw));
                continue;
            }
            for (String part : raw.split("\\p{Pd}+")) {
                if (part.equals("%")) {
                    pieces.add("percent");
                    continue;
                }
                String w = clean(part);
                int n = w.length();
                if (n > 2 && (w.endsWith("am") || w.endsWith("pm")) && isDigit(w.charAt(n - 3))) {
                    pieces.add(w.substring(0, n - 2)); // "9am" = "9 am"
                    pieces.add(w.substring(n - 2));
                } else if (!w.isEmpty()) {
                    pieces.add(w);
                }
            }
        }
        return merge(pieces);
    }

    /** Whether a word is an email or a URL. */
    private static boolean isAddress(String w) {
        return w.contains("://") || w.startsWith("www.") || w.matches(".*\\w@\\w.*\\.\\w.*");
    }

    /** A word without punctuation at its start and end (a URL keeps its last "/"). */
    private static String trim(String w) {
        int a = 0;
        int b = w.length();
        while (a < b && !Character.isLetterOrDigit(w.charAt(a))) a++;
        while (b > a && !Character.isLetterOrDigit(w.charAt(b - 1)) && w.charAt(b - 1) != '/') b--;
        return w.substring(a, b);
    }

    /**
     * A word with only its letters and digits, a "." or ":" between digits
     * and a "%" after a digit; a "," between digits is dropped ("1,000").
     */
    private static String clean(String w) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < w.length(); ) {
            int c = w.codePointAt(i);
            int next = i + Character.charCount(c);
            boolean afterDigit = out.length() > 0 && isDigit(out.charAt(out.length() - 1));
            boolean beforeDigit = next < w.length() && isDigit(w.charAt(next));
            if (Character.isLetterOrDigit(c)
                    || ((c == '.' || c == ':') && afterDigit && beforeDigit)
                    || (c == '%' && afterDigit)) {
                out.appendCodePoint(c);
            }
            i = next;
        }
        return out.toString();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * The words with each run of number words as digits, a spoken hour 1 to
     * 12 and spoken minutes 10 to 59 as "9:30", "percent" after a number as
     * "%" and a whole hour "9:00" as "9".
     */
    private static List<String> merge(List<String> pieces) {
        List<String> out = new ArrayList<>();
        List<Boolean> spoken = new ArrayList<>(); // whether a word was number words
        long thousands = 0;
        long rest = 0;
        int last = -1; // value of the previous number word; -1 = no number open
        for (int k = 0; k <= pieces.size(); k++) {
            String w = k < pieces.size() ? pieces.get(k) : null;
            Integer v = w != null ? NUMBERS.get(w) : null;
            if (last >= 0 && (v == null || !continues(v, last, rest, thousands))) {
                long value = thousands + rest;
                int n = out.size();
                long hour = n > 0 && spoken.get(n - 1) ? Long.parseLong(out.get(n - 1)) : 0;
                if (value >= 10 && value <= 59 && hour >= 1 && hour <= 12) {
                    out.set(n - 1, hour + ":" + value);
                    spoken.set(n - 1, false);
                } else {
                    out.add(Long.toString(value));
                    spoken.add(true);
                }
                thousands = 0;
                rest = 0;
                last = -1;
            }
            if (w == null) break;
            if (v == null) {
                int n = out.size();
                if (w.equals("percent") && n > 0 && out.get(n - 1).matches("[0-9.]+")) {
                    out.set(n - 1, out.get(n - 1) + "%");
                    spoken.set(n - 1, false);
                } else {
                    out.add(w.matches("[0-9]{1,2}:00") ? w.substring(0, w.length() - 3) : w);
                    spoken.add(false);
                }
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
        return out;
    }

    /** Whether number word {@code v} continues the number read so far. */
    private static boolean continues(int v, int last, long rest, long thousands) {
        if (v < 10) return last >= 20;                 // "twenty five", "hundred five"
        if (v < 100) return last >= 100;               // "hundred twelve", "thousand twenty"
        if (v == 100) return last < 100 && rest < 100; // "five hundred", not "hundred hundred"
        return last != 1000 && thousands == 0;         // "two thousand", not "thousand thousand"
    }
}
