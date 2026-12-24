package com.ionecho.privatevoicekeyboard;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Word accuracy of transcripts against reference texts, for the Accuracy
 * line of a model test. Both texts are split into tokens at spaces, and at
 * dashes in tokens without digits; a token is lowercased and loses the
 * punctuation at its ends ("$", "%" and a degree sign stay, and the last "."
 * of "a.m."). The tokens are then aligned. A hypothesis that writes a
 * reference token the same way costs 0, and so does "am" or "pm" with or
 * without dots, and a written form with digits or symbols for reference
 * words that say it ("20%" for "20 percent", "14th" for "fourteenth"); with
 * the same letters and digits but other punctuation or spacing ("930" for
 * "9:30", "a m" for "a.m.") 0.25, but a contraction without its apostrophe
 * ("dont" for "don't") 1; as the same spoken words ("nine thirty",
 * "example dot com", "doctor" for "Dr.") 0.5; else, for one word, the
 * character edit distance of the two over the longer length (0 to 1).
 * Several hypothesis words can so stand for one reference token, and one
 * hypothesis token for several reference words (at that cost per reference
 * word). An insertion or deletion costs 1. A keyboard is to write the
 * written form, so reference words for a percent, degrees, money, an
 * ordinal, or a spaced "a m" or "p m" after a number are first taken as
 * their written form ("20 percent" as "20%", "Twentieth" as "20th").
 * Last, a run of steps of the alignment that pairs a reference text and a
 * hypothesis text of {@link CreditOverrides} as written gets its credit, and
 * else a time whose "am" or "pm" is written "aM", "a.M." or spaced "a m" (in
 * any case) gets none. The spoken words, written forms, "am" and "pm",
 * contractions and credits are English: for another language (the
 * {@code language} of a call, a code such as "de") only the as-written and
 * punctuation tiers and the character edit distance count.
 */
final class Accuracy {

    /** The most words that one token can stand for. */
    private static final int SPAN = 10;
    /** The most spoken forms of a span. */
    private static final int FORMS = 64;
    /** Steps of an alignment that are no match: a missing and an extra hypothesis token. */
    private static final int DELETE = 0;
    private static final int INSERT = Integer.MIN_VALUE;

    private static final String[] UNITS = {"zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
            "sixteen", "seventeen", "eighteen", "nineteen"};
    private static final String[] TENS = {"", "", "twenty", "thirty", "forty", "fifty", "sixty",
            "seventy", "eighty", "ninety"};
    /** Ordinals that do not just add "th" (a "y" becomes "ieth"). */
    private static final Map<String, String> ORDINALS = new HashMap<>();
    /** Abbreviations and their spoken words. */
    private static final Map<String, String[]> ABBREVIATIONS = new HashMap<>();
    /** Symbols and their spoken words; other symbols are not spoken. */
    private static final Map<Character, String> SYMBOLS = new HashMap<>();
    static {
        String[] ordinals = {"one", "first", "two", "second", "three", "third", "five", "fifth",
                "eight", "eighth", "nine", "ninth", "twelve", "twelfth"};
        for (int i = 0; i < ordinals.length; i += 2) ORDINALS.put(ordinals[i], ordinals[i + 1]);
        ABBREVIATIONS.put("dr", new String[] {"doctor"});
        ABBREVIATIONS.put("mr", new String[] {"mister"});
        ABBREVIATIONS.put("mrs", new String[] {"missus"});
        ABBREVIATIONS.put("st", new String[] {"street", "saint"});
        SYMBOLS.put('.', "dot");
        SYMBOLS.put('@', "at");
        SYMBOLS.put('/', "slash");
        SYMBOLS.put('%', "percent");
    }

    private static final Pattern AM_PM = Pattern.compile("(\\d[\\d:.]*)([ap]m)");
    private static final Pattern MONEY = Pattern.compile("\\$(\\d[\\d,]*)(?:\\.(\\d\\d))?");
    private static final Pattern PERCENT = Pattern.compile("([\\d.,]+)%");
    private static final Pattern DEGREES = Pattern.compile("([\\d.,]+)\u00b0");
    private static final Pattern ORDINAL = Pattern.compile("(\\d+)(?:st|nd|rd|th)");
    private static final Pattern TIME = Pattern.compile("(\\d{1,2}):(\\d\\d)");
    private static final Pattern DECIMAL = Pattern.compile("(\\d+)\\.(\\d+)");
    // Compiled once: String.matches and split compile their regex at each call.
    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern WORD = Pattern.compile("[^\\s\\p{Z}]+");
    private static final Pattern DASH_PART = Pattern.compile("[^\\p{Pd}]+");
    private static final Pattern ENDS =
            Pattern.compile("^[\\s\\p{Z}.,;:!?\"'()]+|[\\s\\p{Z}.,;:!?\"'()]+$");
    private static final Pattern HAS_DIGIT = Pattern.compile(".*\\d.*");
    private static final Pattern EMAIL = Pattern.compile(".*\\w@\\w.*\\.\\w.*");
    private static final Pattern DOTTED = Pattern.compile("\\p{L}(\\.\\p{L})+");
    private static final Pattern LETTERS = Pattern.compile("[\\p{L}']+");
    private static final Pattern CAPITALS = Pattern.compile("\\p{Lu}{2,5}");
    private static final Pattern ONE = Pattern.compile("0*1");
    private static final Pattern GROUPED = Pattern.compile("\\d{1,3}(,\\d{3})+");
    private static final Pattern DASHED = Pattern.compile("\\d+(-\\d+)+");
    private static final Pattern DIGITS = Pattern.compile("\\d+");
    private static final Pattern NUMERAL = Pattern.compile("\\d+([.,]\\d+)*");
    /** A contraction: "don't", "they're", "it's" (but no possessive "planet's"). */
    private static final Pattern CONTRACTION = Pattern.compile(
            "\\p{L}+(n't|'re|'ve|'ll|'d|'m)|(it|he|she|that|what|there|here|who|let)'s");
    /** An "am" or "pm" in mixed case ("pM", "p.M.") or spaced ("p m", "P m"). */
    private static final Pattern MISWRITTEN_AM_PM =
            Pattern.compile("[ap]\\.?M\\.?|[aApP] [mM]\\.?");
    private static final Pattern WHOLE = Pattern.compile("\\d{1,3}(,?\\d{3})*");

    /** A token: as written, its letters and digits, and its spoken forms. */
    private static final class Token {
        /** The token as written, without end punctuation. */
        final String written;
        final String exact;
        final String plain;
        /** The places in {@code plain} where punctuation or a letter-digit change was. */
        final BitSet breaks = new BitSet();
        final List<String> spoken;
        /** Whether the token is only letters, as spoken words are. */
        final boolean letters;
        /** Where the token starts and ends in its text. */
        final int start;
        final int end;

        Token(String written, int start, int end, boolean english) {
            this.written = written;
            this.start = start;
            this.end = end;
            exact = written.toLowerCase(Locale.ROOT);
            StringBuilder p = new StringBuilder();
            int type = 0; // 1 letter, 2 digit, 0 punctuation or start
            for (int i = 0; i < exact.length(); ) {
                int c = exact.codePointAt(i);
                i += Character.charCount(c);
                int t = Character.isDigit(c) ? 2 : Character.isLetter(c) ? 1 : 0;
                if (t == 0) {
                    type = 0;
                    continue;
                }
                if (p.length() > 0 && t != type) breaks.set(p.length());
                p.appendCodePoint(c);
                type = t;
            }
            plain = p.toString();
            spoken = english ? spoken(written) : Collections.emptyList();
            letters = LETTERS.matcher(exact).matches();
        }
    }

    /** A run of tokens: one token as written, its letters and digits, and its spoken forms. */
    private static final class Span {
        final String exact; // null for several tokens
        final String plain;
        /** A token's breaks, or the places between the tokens of several. */
        final BitSet breaks;
        final Set<String> spoken;
        /** Whether one token is only letters; false for several. */
        final boolean letters;

        Span(String exact, String plain, BitSet breaks, Set<String> spoken, boolean letters) {
            this.exact = exact;
            this.plain = plain;
            this.breaks = breaks;
            this.spoken = spoken;
            this.letters = letters;
        }
    }

    /**
     * One step of the alignment of a transcript against its reference: the
     * reference words {@code ref} as the hypothesis words {@code hyp}, each
     * as written and space-separated, at {@code cost}. A missing reference
     * word has {@code hyp} "", an extra hypothesis word {@code ref} "".
     */
    static final class Op {
        final String ref;
        final String hyp;
        /** The number of reference words: 0 for an extra word. */
        final int words;
        final double cost;

        Op(String ref, String hyp, int words, double cost) {
            this.ref = ref;
            this.hyp = hyp;
            this.words = words;
            this.cost = cost;
        }
    }

    private Accuracy() {}

    /** The accuracy in percent of one transcript: {@link #percent(String, List)} of one clip. */
    static double percent(String language, String reference, String hypothesis) {
        return percent(language, Collections.singletonList(new String[] {reference, hypothesis}));
    }

    /**
     * The accuracy in percent of several clips, each a {reference,
     * hypothesis} pair: max(0, 100 * (1 - total cost / total reference
     * words)), with cost and words summed over all clips; -1 when the
     * references have no words.
     */
    static double percent(String language, List<String[]> clips) {
        double cost = 0;
        int words = 0;
        for (String[] clip : clips) {
            for (Op op : ops(language, clip[0], clip[1])) {
                cost += op.cost;
                words += op.words;
            }
        }
        if (words == 0) return -1;
        return Math.max(0, 100 * (1 - cost / words));
    }

    /** The alignment cost of a transcript against its reference. */
    static double cost(String language, String reference, String hypothesis) {
        double cost = 0;
        for (Op op : ops(language, reference, hypothesis)) cost += op.cost;
        return cost;
    }

    /**
     * The steps of the least-cost alignment of a transcript against its
     * reference, in text order; their costs sum to {@link #cost}, and their
     * words to {@link #words} of the reference.
     */
    static List<Op> ops(String language, String reference, String hypothesis) {
        boolean english = english(language);
        List<Token> ref = reference(reference, english);
        List<Token> hyp = tokens(hypothesis, english);
        int[][] step = new int[ref.size() + 1][hyp.size() + 1];
        double[][] stepCost = new double[ref.size() + 1][hyp.size() + 1];
        table(ref, hyp, step, stepCost, english);
        List<Op> steps = new ArrayList<>();
        List<int[]> at = new ArrayList<>(); // the first reference and hypothesis token of each
        int i = ref.size();
        int j = hyp.size();
        while (i > 0 || j > 0) {
            int s = step[i][j];
            int m = s == INSERT ? 0 : s < 0 ? -s : 1; // reference tokens
            int n = s == DELETE ? 0 : s > 0 ? s : 1; // hypothesis tokens
            steps.add(new Op(join(ref, i - m, i), join(hyp, j - n, j), m, stepCost[i][j]));
            i -= m;
            j -= n;
            at.add(new int[] {i, j});
        }
        Collections.reverse(steps);
        Collections.reverse(at);
        at.add(new int[] {ref.size(), hyp.size()});
        // The longest run of steps from each that has a credit of CreditOverrides is one step.
        List<Op> out = new ArrayList<>();
        for (int a = 0; a < steps.size(); ) {
            int[] from = at.get(a);
            int b = english ? Math.min(steps.size(), a + 2 * SPAN) : a;
            double credit = -1;
            for (; b > a; b--) {
                int[] to = at.get(b);
                if (to[0] == from[0]) continue; // no reference words
                Map<String, Double> hyps =
                        CreditOverrides.HYPOTHESES.get(text(reference, ref, from[0], to[0]));
                Double c = hyps == null ? null : hyps.get(text(hypothesis, hyp, from[1], to[1]));
                if (c != null) {
                    credit = c;
                    break;
                }
            }
            if (credit < 0) {
                Op s = steps.get(a++);
                if (english && miswrittenAmPm(ref, from[0], s) && !out.isEmpty()
                        && out.get(out.size() - 1).words > 0) {
                    // No credit for the whole time, its number too.
                    Op time = out.remove(out.size() - 1);
                    int words = time.words + s.words;
                    s = new Op(time.ref + " " + s.ref, time.hyp + " " + s.hyp, words, words);
                }
                out.add(s);
                continue;
            }
            int[] to = at.get(b);
            int words = to[0] - from[0];
            out.add(new Op(join(ref, from[0], to[0]), join(hyp, from[1], to[1]), words,
                    words * (1 - credit / 100)));
            a = b;
        }
        return out;
    }

    /**
     * Whether step {@code s} at reference token {@code i} is the "am" or "pm"
     * of a time written as {@link #MISWRITTEN_AM_PM}.
     */
    private static boolean miswrittenAmPm(List<Token> ref, int i, Op s) {
        if (s.words != 1 || i == 0) return false;
        String plain = ref.get(i).plain;
        return (plain.equals("am") || plain.equals("pm"))
                && HAS_DIGIT.matcher(ref.get(i - 1).plain).matches()
                && MISWRITTEN_AM_PM.matcher(s.hyp).matches();
    }

    /** Whether {@code language} is English, the language of the spoken-word tier. */
    private static boolean english(String language) {
        return Languages.primary(language).equals(Languages.ENGLISH);
    }

    /** A text as {@link CreditOverrides} matches it ({@link #text}). */
    static String span(String text) {
        List<Token> t = tokens(text, true);
        return text(text, t, 0, t.size());
    }

    /**
     * The text of the tokens {@code from} to {@code to} (exclusive) of
     * {@code tokens} of {@code text} as it is written there, with what is
     * between them and the tokens before and after ("20 %"), but without
     * spaces and sentence punctuation at its ends, with single spaces and a
     * straight apostrophe; "" for none.
     */
    private static String text(String text, List<Token> tokens, int from, int to) {
        if (from == to) return "";
        String t = text.substring(from > 0 ? tokens.get(from - 1).end : 0,
                to < tokens.size() ? tokens.get(to).start : text.length());
        t = ENDS.matcher(t.replace('\u2019', '\'')).replaceAll("");
        return SPACES.matcher(t).replaceAll(" ");
    }

    /** The tokens {@code from} to {@code to} (exclusive) of {@code tokens} as written. */
    private static String join(List<Token> tokens, int from, int to) {
        StringBuilder out = new StringBuilder();
        for (int k = from; k < to; k++) {
            if (k > from) out.append(' ');
            out.append(tokens.get(k).written);
        }
        return out.toString();
    }

    /** The number of words in a reference text, counted as {@link #percent} counts them. */
    static int words(String language, String text) {
        return reference(text, english(language)).size();
    }

    /** The tokens of a text as written (lowercased, without end punctuation). */
    static List<String> normalize(String text) {
        List<String> out = new ArrayList<>();
        for (Token t : tokens(text, true)) out.add(t.exact);
        return out;
    }

    /**
     * The least total costs of turning the first i tokens of {@code ref}
     * into the first j of {@code hyp}, [i][j]; {@code step} gets the last
     * step of each: {@link #DELETE}, {@link #INSERT},
     * n for one reference token as n hypothesis tokens, or -m for m
     * reference tokens as one; and {@code stepCost} its cost.
     */
    private static double[][] table(List<Token> ref, List<Token> hyp, int[][] step,
            double[][] stepCost, boolean english) {
        Span[][] r = spans(ref);
        Span[][] h = spans(hyp);
        double[][] d = new double[ref.size() + 1][hyp.size() + 1];
        for (int j = 0; j <= hyp.size(); j++) {
            d[0][j] = j;
            if (j > 0) {
                step[0][j] = INSERT;
                stepCost[0][j] = 1;
            }
        }
        for (int i = 1; i <= ref.size(); i++) {
            d[i][0] = i;
            step[i][0] = DELETE;
            stepCost[i][0] = 1;
            for (int j = 1; j <= hyp.size(); j++) {
                boolean delete = d[i - 1][j] <= d[i][j - 1];
                double best = (delete ? d[i - 1][j] : d[i][j - 1]) + 1;
                int last = delete ? DELETE : INSERT;
                double lastCost = 1;
                for (int n = 1; n <= Math.min(SPAN, j); n++) {
                    double c = match(r[i - 1][0], h[j - n][n - 1], 1, english);
                    if (d[i - 1][j - n] + c < best) {
                        best = d[i - 1][j - n] + c;
                        last = n;
                        lastCost = c;
                    }
                }
                for (int m = 2; m <= Math.min(SPAN, i); m++) {
                    double c = match(h[j - 1][0], r[i - m][m - 1], m, english);
                    if (d[i - m][j - 1] + c < best) {
                        best = d[i - m][j - 1] + c;
                        last = -m;
                        lastCost = c;
                    }
                }
                d[i][j] = best;
                step[i][j] = last;
                stepCost[i][j] = lastCost;
            }
        }
        return d;
    }

    /**
     * The cost of {@code many} (a span of {@code words} reference words, or
     * of hypothesis words when {@code words} is 1) for the one token
     * {@code one}; infinite when several tokens do not match. A written
     * hypothesis token with digits or symbols for reference words that say
     * it costs 0.
     */
    private static double match(Span one, Span many, int words, boolean english) {
        if (many.exact != null) { // one token each: one is the reference
            if (one.exact.equals(many.exact)) return 0;
            if (one.plain.equals(many.plain)) {
                if (!english) return 0.25;
                if (CONTRACTION.matcher(one.exact).matches() && many.exact.indexOf('\'') < 0) {
                    return 1; // "dont" for "don't"
                }
                return one.plain.equals("am") || one.plain.equals("pm") ? 0 : 0.25;
            }
            if (meet(one.spoken, many.spoken)) return one.letters && !many.letters ? 0 : 0.5;
            return substitution(one.exact, many.exact);
        }
        BitSet cuts = (BitSet) many.breaks.clone();
        cuts.andNot(one.breaks);
        // "p m" for "pm" too, so a time with it is found (miswrittenAmPm).
        boolean amPm = english && (one.plain.equals("am") || one.plain.equals("pm"));
        if ((cuts.isEmpty() || amPm) && one.plain.equals(many.plain)) return 0.25 * words;
        if (meet(one.spoken, many.spoken)) return words > 1 && !one.letters ? 0 : 0.5 * words;
        return Double.POSITIVE_INFINITY;
    }

    private static boolean meet(Set<String> a, Set<String> b) {
        for (String s : a) if (b.contains(s)) return true;
        return false;
    }

    /** The spans of {@code tokens}: [start][length - 1], up to SPAN long. */
    private static Span[][] spans(List<Token> tokens) {
        Span[][] out = new Span[tokens.size()][];
        for (int k = 0; k < tokens.size(); k++) {
            int max = Math.min(SPAN, tokens.size() - k);
            out[k] = new Span[max];
            StringBuilder plain = new StringBuilder();
            BitSet cuts = new BitSet();
            List<String> forms = Collections.singletonList("");
            for (int len = 1; len <= max; len++) {
                Token t = tokens.get(k + len - 1);
                if (len > 1) cuts.set(plain.length());
                plain.append(t.plain);
                forms = product(forms, t.spoken);
                boolean several = len > 1;
                Set<String> spoken = new HashSet<>();
                // Several words that start or end with "and" are no number.
                if (!several || !(tokens.get(k).exact.equals("and") || t.exact.equals("and"))) {
                    for (String f : forms) {
                        String c = canonical(f, several);
                        if (!c.isEmpty()) spoken.add(c);
                    }
                }
                out[k][len - 1] = new Span(several ? null : t.exact, plain.toString(),
                        several ? (BitSet) cuts.clone() : t.breaks, spoken, !several && t.letters);
            }
        }
        return out;
    }

    /** Each form of {@code a} followed by each of {@code b}, at most FORMS. */
    private static List<String> product(List<String> a, List<String> b) {
        List<String> out = new ArrayList<>();
        for (String x : a) {
            for (String y : b) {
                if (out.size() < FORMS) out.add(x.isEmpty() ? y : y.isEmpty() ? x : x + " " + y);
            }
        }
        return out;
    }

    /**
     * Spoken words with "oh" as "zero" and "a hundred" as "one hundred";
     * in several words, without "and" ("one hundred and twenty").
     */
    private static String canonical(String words, boolean several) {
        String[] w = words.split(" ");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < w.length; i++) {
            String s = w[i];
            if (s.isEmpty() || (several && s.equals("and"))) continue;
            if (s.equals("oh")) s = "zero";
            if (s.equals("a") && i + 1 < w.length
                    && (w[i + 1].equals("hundred") || w[i + 1].equals("thousand"))) {
                s = "one";
            }
            if (out.length() > 0) out.append(' ');
            out.append(s);
        }
        return out.toString();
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

    /** The tokens of a text; "9am" is "9" and "am". */
    private static List<Token> tokens(String text, boolean english) {
        List<Token> out = new ArrayList<>();
        if (text == null) return out;
        Matcher words = WORD.matcher(text.replace('\u2019', '\''));
        while (words.find()) {
            String raw = words.group();
            boolean whole = isAddress(raw) || HAS_DIGIT.matcher(raw).matches();
            Matcher parts = (whole ? WORD : DASH_PART).matcher(raw);
            while (parts.find()) {
                String part = parts.group();
                String w = trim(part);
                // The trimmed start is all punctuation, so w is first found where it is.
                int start = words.start() + parts.start() + part.indexOf(w);
                Matcher m = AM_PM.matcher(w.toLowerCase(Locale.ROOT));
                if (english && m.matches()) {
                    out.add(new Token(m.group(1), start, start + m.end(1), true));
                    out.add(new Token(m.group(2), start + m.start(2), start + m.end(2), true));
                    continue;
                }
                Token t = new Token(w, start, start + w.length(), english);
                if (!t.plain.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    /**
     * The tokens of a reference text, with the words of a percent, degrees,
     * money and an ordinal, and a spaced "a m" or "p m" after a number, as
     * one token of their written form.
     */
    private static List<Token> reference(String text, boolean english) {
        List<Token> in = tokens(text, english);
        if (!english) return in;
        List<Token> out = new ArrayList<>();
        int[] end = new int[1];
        for (int i = 0; i < in.size(); ) {
            String w = written(in, i, end);
            if (w == null) {
                out.add(in.get(i++));
            } else {
                out.add(new Token(w, in.get(i).start, in.get(end[0] - 1).end, true));
                i = end[0];
            }
        }
        return out;
    }

    /**
     * The written form of the words from {@code i} of {@code t} (end in
     * {@code end[0]}): "20%", "72" and a degree sign, "$12.50", "20th", "a.m.";
     * null for none.
     */
    private static String written(List<Token> t, int i, int[] end) {
        String first = t.get(i).exact;
        if ((first.equals("a") || first.equals("p")) && i > 0 && i + 1 < t.size()
                && t.get(i + 1).exact.equals("m")
                && (HAS_DIGIT.matcher(t.get(i - 1).exact).matches()
                        || number(t, i - 1, i) != null)) {
            end[0] = i + 2;
            return first + ".m.";
        }
        for (int n = Math.min(SPAN, t.size() - i); n >= 1; n--) {
            int k = i + n;
            String next = k < t.size() ? t.get(k).exact : "";
            String num = number(t, i, k);
            if (num != null && next.equals("percent")) {
                end[0] = k + 1;
                return num + "%";
            }
            if (num != null && (next.equals("degrees") || next.equals("degree"))) {
                end[0] = k + 1;
                return num + "\u00b0";
            }
            if (num != null && (next.equals("dollars") || next.equals("dollar"))
                    && WHOLE.matcher(num).matches()) {
                end[0] = k + 1;
                int c = k + 1 < t.size() && t.get(k + 1).exact.equals("and") ? k + 2 : k + 1;
                for (int m = Math.min(2, t.size() - c - 1); m >= 1; m--) {
                    String cents = number(t, c, c + m);
                    String unit = t.get(c + m).exact;
                    if (cents != null && DIGITS.matcher(cents).matches() && cents.length() <= 2
                            && (unit.equals("cents") || unit.equals("cent"))) {
                        end[0] = c + m + 1;
                        return "$" + num + "." + (cents.length() == 1 ? "0" : "") + cents;
                    }
                }
                return "$" + num;
            }
            String ordinal = ordinal(t, i, k);
            if (ordinal != null) {
                end[0] = k;
                return ordinal;
            }
        }
        return null;
    }

    /**
     * The numeral of the tokens {@code from} to {@code to} (exclusive) of
     * {@code t}: one written numeral, or cardinal words; null for none.
     */
    private static String number(List<Token> t, int from, int to) {
        if (to - from == 1 && NUMERAL.matcher(t.get(from).exact).matches()) {
            return t.get(from).exact;
        }
        List<String> words = new ArrayList<>();
        for (int k = from; k < to; k++) words.add(t.get(k).exact);
        int n = value(words);
        return n < 0 ? null : Integer.toString(n);
    }

    /** The written ordinal ("20th") of the words {@code from} to {@code to} of {@code t}; else null. */
    private static String ordinal(List<Token> t, int from, int to) {
        List<String> words = new ArrayList<>();
        for (int k = from; k < to; k++) words.add(t.get(k).exact);
        String last = words.get(words.size() - 1);
        String cardinal = null;
        for (Map.Entry<String, String> e : ORDINALS.entrySet()) {
            if (e.getValue().equals(last)) cardinal = e.getKey();
        }
        if (cardinal == null && last.endsWith("ieth")) {
            cardinal = last.substring(0, last.length() - 4) + "y";
        } else if (cardinal == null && last.endsWith("th")) {
            cardinal = last.substring(0, last.length() - 2);
        }
        if (cardinal == null) return null;
        words.set(words.size() - 1, cardinal);
        int n = value(words);
        if (n < 0) return null;
        int tens = n % 100;
        int units = n % 10;
        String suffix = tens >= 11 && tens <= 13 ? "th"
                : units == 1 ? "st" : units == 2 ? "nd" : units == 3 ? "rd" : "th";
        return n + suffix;
    }

    /** The value of cardinal words ("one hundred and twenty"); -1 for no number. */
    private static int value(List<String> words) {
        if (words.isEmpty() || words.get(0).equals("and")
                || words.get(words.size() - 1).equals("and")) {
            return -1;
        }
        String c = canonical(String.join(" ", words), words.size() > 1);
        long total = 0;
        long current = 0;
        for (String s : c.split(" ")) {
            int u = Arrays.asList(UNITS).indexOf(s);
            int d = Arrays.asList(TENS).indexOf(s);
            if (u >= 0) {
                current += u;
            } else if (d >= 2) {
                current += 10 * d;
            } else if (s.equals("hundred")) {
                current *= 100;
            } else if (s.equals("thousand")) {
                total += 1000 * current;
                current = 0;
            } else {
                return -1;
            }
            if (total + current > 999999) return -1;
        }
        int n = (int) (total + current);
        return cardinal(n).equals(c) ? n : -1;
    }

    /** Whether a word is an email or a URL. */
    private static boolean isAddress(String w) {
        return w.contains("://") || w.startsWith("www.") || EMAIL.matcher(w).matches();
    }

    /**
     * A word without punctuation at its start (but "$") and end (but "%", a
     * degree sign, and the last "." of "a.m.").
     */
    private static String trim(String w) {
        int a = 0;
        int b = w.length();
        while (a < b && !Character.isLetterOrDigit(w.charAt(a)) && w.charAt(a) != '$') a++;
        while (b > a && !Character.isLetterOrDigit(w.charAt(b - 1)) && w.charAt(b - 1) != '%'
                && w.charAt(b - 1) != '\u00b0') {
            b--;
        }
        boolean dotted = DOTTED.matcher(w.substring(a, b)).matches();
        if (dotted && b < w.length() && w.charAt(b) == '.') b++;
        return w.substring(a, b);
    }

    /** The spoken forms of a written token. */
    private static List<String> spoken(String written) {
        String w = written.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        if (LETTERS.matcher(w).matches()) {
            String plain = w.replace("'", "");
            out.add(plain);
            String[] abbreviation = ABBREVIATIONS.get(plain);
            if (abbreviation != null) Collections.addAll(out, abbreviation);
            if (CAPITALS.matcher(written).matches()) out.add(spelled(plain)); // "PDF" = "p d f"
            return out;
        }
        Matcher m;
        if ((m = MONEY.matcher(w)).matches()) {
            String units = m.group(1).replace(",", "");
            String d = cardinal(units) + (ONE.matcher(units).matches() ? " dollar" : " dollars");
            String cents = m.group(2);
            if (cents == null || cents.equals("00")) {
                out.add(d);
            } else {
                String c = cardinal(cents);
                out.add(d + " " + c + (cents.equals("01") ? " cent" : " cents"));
                out.add(d + " " + c);
            }
        } else if ((m = PERCENT.matcher(w)).matches()) {
            for (String n : spoken(m.group(1))) out.add(n + " percent");
        } else if ((m = DEGREES.matcher(w)).matches()) {
            String d = ONE.matcher(m.group(1)).matches() ? " degree" : " degrees";
            for (String n : spoken(m.group(1))) out.add(n + d);
        } else if ((m = ORDINAL.matcher(w)).matches()) {
            out.add(ordinal(cardinal(m.group(1))));
        } else if ((m = TIME.matcher(w)).matches()) {
            String h = cardinal(m.group(1));
            int minutes = Integer.parseInt(m.group(2));
            if (minutes == 0) {
                out.add(h);
                out.add(h + " oclock");
            } else {
                out.add(h + (minutes < 10 ? " oh " : " ") + cardinal(m.group(2)));
            }
        } else if ((m = DECIMAL.matcher(w)).matches()) {
            for (String n : numbers(m.group(1))) out.add(n + " point " + digits(m.group(2)));
        } else if (GROUPED.matcher(w).matches()) {
            out.addAll(numbers(w.replace(",", "")));
        } else if (DASHED.matcher(w).matches()) {
            out.add(digits(w.replace("-", ""))); // "555-0148"
        } else if (DIGITS.matcher(w).matches()) {
            out.addAll(numbers(w));
        } else { // letters, numbers and symbols: "example.com", "f1"
            out.add("");
            for (int i = 0; i < w.length(); ) {
                int j = i + 1;
                char c = w.charAt(i);
                if (Character.isLetter(c) || isDigit(c)) {
                    boolean digit = isDigit(c);
                    while (j < w.length() && (digit ? isDigit(w.charAt(j))
                            : Character.isLetter(w.charAt(j)))) {
                        j++;
                    }
                    String run = w.substring(i, j);
                    out = product(out, digit ? numbers(run) : Collections.singletonList(run));
                } else if (SYMBOLS.containsKey(c)) {
                    out = product(out, Collections.singletonList(SYMBOLS.get(c)));
                }
                i = j;
            }
        }
        return out;
    }

    /**
     * The spoken forms of a numeral: its cardinal, and for 4 digits the
     * year forms ("nineteen thirteen", "nineteen hundred thirteen"); digit
     * by digit with a leading zero or more than 6 digits.
     */
    private static List<String> numbers(String numeral) {
        List<String> out = new ArrayList<>();
        if ((numeral.length() > 1 && numeral.charAt(0) == '0') || numeral.length() > 6) {
            out.add(digits(numeral));
            return out;
        }
        int n = Integer.parseInt(numeral);
        Set<String> forms = new LinkedHashSet<>();
        forms.add(cardinal(n));
        if (numeral.length() == 4) {
            int hi = n / 100;
            int lo = n % 100;
            String rest = lo == 0 ? "" : " " + cardinal(lo);
            if (hi % 10 != 0) forms.add(cardinal(hi) + " hundred" + rest);
            if (lo != 0) forms.add(cardinal(hi) + (lo < 10 ? " oh" : "") + rest);
        }
        out.addAll(forms);
        return out;
    }

    /** The cardinal words of a numeral, digit by digit above 6 digits. */
    private static String cardinal(String numeral) {
        return numeral.length() > 6 ? digits(numeral) : cardinal(Integer.parseInt(numeral));
    }

    /** The cardinal words of 0 to 999999. */
    private static String cardinal(int n) {
        if (n < 20) return UNITS[n];
        if (n < 100) return TENS[n / 10] + (n % 10 > 0 ? " " + UNITS[n % 10] : "");
        if (n < 1000) {
            return UNITS[n / 100] + " hundred" + (n % 100 > 0 ? " " + cardinal(n % 100) : "");
        }
        return cardinal(n / 1000) + " thousand" + (n % 1000 > 0 ? " " + cardinal(n % 1000) : "");
    }

    /** Cardinal words with the last as an ordinal ("twenty first"). */
    private static String ordinal(String cardinal) {
        int space = cardinal.lastIndexOf(' ');
        String last = cardinal.substring(space + 1);
        String o = ORDINALS.get(last);
        if (o == null) {
            o = last.endsWith("y") ? last.substring(0, last.length() - 1) + "ieth" : last + "th";
        }
        return cardinal.substring(0, space + 1) + o;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /** Each digit as a word. */
    private static String digits(String numeral) {
        StringBuilder out = new StringBuilder();
        for (char c : numeral.toCharArray()) {
            if (out.length() > 0) out.append(' ');
            out.append(UNITS[c - '0']);
        }
        return out.toString();
    }

    /** Each letter apart. */
    private static String spelled(String letters) {
        StringBuilder out = new StringBuilder();
        for (char c : letters.toCharArray()) {
            if (out.length() > 0) out.append(' ');
            out.append(c);
        }
        return out.toString();
    }
}
