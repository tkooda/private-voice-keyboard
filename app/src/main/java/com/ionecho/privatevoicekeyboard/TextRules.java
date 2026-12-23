package com.ionecho.privatevoicekeyboard;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional clean-up of each dictated chunk before it is inserted: first-letter
 * case, "replace X with Y" rules, then trailing punctuation. Settings live in
 * files in filesDir, like the other keyboard settings.
 */
final class TextRules {

    // Default ON: these marker files are the opt-outs.
    static final String SMART_CAPS_OFF = "smart_caps_off";
    static final String STRIP_TRAILING_OFF = "strip_trailing_off";
    static final String STRIP_CHARS = "strip_trailing_chars";
    static final String REPLACE_OFF = "replace_rules_off";
    static final String REPLACE_RULES = "replace_rules";
    static final String DEFAULT_STRIP_CHARS = ".";
    // More marks to remove from the end, separated by spaces; a mark may have
    // several characters.
    static final String STRIP_OTHER = "strip_trailing_other";
    // The marks that have a name, in the order of the check boxes: period,
    // comma, question mark, exclamation, colon, semicolon.
    static final String NAMED_MARKS = ".,?!:;";
    // First-letter mode: a value file holding one of the modes below.
    static final String FIRST_LETTER = "first_letter";
    static final String FIRST_UNCHANGED = "unchanged";
    static final String FIRST_SMART = "smart";
    static final String FIRST_LOWER = "lower";

    static final class Rule {
        final String from;
        final String to;
        // Replace even after "a", "the", ... or before "of".
        final boolean always;

        Rule(String from, String to) {
            this(from, to, false);
        }

        Rule(String from, String to, boolean always) {
            this.from = from;
            this.to = to;
            this.always = always;
        }
    }

    // A letter, digit or underscore next to a match means it is part of a
    // longer word.
    private static final String WORD_CHAR = "[\\p{L}\\p{N}_]";
    private static final String SENTENCE_END = ".?!";
    // Punctuation the model adds after a word; spoken punctuation replaces it.
    static final String MODEL_PUNCTUATION = ",.?!:;";
    // A rule word after one of these, or before "of", is used as a noun
    // ("a period of time"), so a guarded rule leaves it alone.
    private static final List<String> DETERMINERS = Arrays.asList(
            "a", "an", "the", "this", "that", "each", "every", "one", "no", "my", "your",
            "his", "her", "its", "our", "their", "some", "any");

    private final String firstLetter;
    private final String stripChars;
    // Marks of more than one character to remove from the end, longest first.
    private final List<String> stripMarks = new ArrayList<>();
    private final List<Rule> rules;
    private final Pattern pattern;

    /**
     * @param firstLetter FIRST_UNCHANGED; FIRST_SMART to lowercase the model's
     *     capital at the start of a chunk unless the chunk starts a sentence;
     *     FIRST_LOWER to lowercase it always
     * @param stripChars characters to remove from the end of a chunk ("" = off)
     * @param stripOther more marks to remove from the end, separated by spaces
     *     ("" = none); a mark may have several characters
     * @param rules replace rules (empty = off)
     */
    TextRules(String firstLetter, String stripChars, String stripOther, List<Rule> rules) {
        this.firstLetter = firstLetter;
        StringBuilder chars = new StringBuilder(stripChars);
        splitMarks(stripOther, chars, stripMarks);
        // Longest first, so "..." wins over "..".
        Collections.sort(stripMarks, (a, b) -> b.length() - a.length());
        this.stripChars = chars.toString();
        this.rules = new ArrayList<>(rules);
        // Longest first, so "question mark" wins over "mark".
        Collections.sort(this.rules, (a, b) -> b.from.length() - a.from.length());
        StringBuilder sb = new StringBuilder();
        for (Rule r : this.rules) {
            if (sb.length() > 0) sb.append('|');
            sb.append('(');
            for (String word : r.from.trim().split("\\s+")) {
                if (sb.charAt(sb.length() - 1) != '(') sb.append("\\s+");
                appendWord(sb, word);
            }
            sb.append(')');
        }
        pattern = this.rules.isEmpty() ? null : Pattern.compile(
                "(?<!" + WORD_CHAR + ")(?:" + sb + ")(?!" + WORD_CHAR + ")",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    /** Appends the word as a pattern; straight and curly apostrophes match each other. */
    private static void appendWord(StringBuilder sb, String word) {
        int start = 0;
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c != '\'' && c != '\u2018' && c != '\u2019') continue;
            if (i > start) sb.append(Pattern.quote(word.substring(start, i)));
            sb.append("['\u2018\u2019]");
            start = i + 1;
        }
        if (start < word.length()) sb.append(Pattern.quote(word.substring(start)));
    }

    /** Reads the settings from filesDir. */
    static TextRules load(File dir) {
        String[] strip = readStripMarks(dir);
        List<Rule> rules = new File(dir, REPLACE_OFF).exists()
                ? Collections.<Rule>emptyList() : loadRules(dir);
        return new TextRules(readFirstLetter(dir), strip[0], strip[1], rules);
    }

    /**
     * Applies the rules to one new chunk of dictated text.
     *
     * @param before the text before the cursor where the chunk goes
     */
    String apply(String text, CharSequence before) {
        if (FIRST_UNCHANGED.equals(firstLetter) && stripChars.isEmpty() && stripMarks.isEmpty()
                && pattern == null) {
            return text;
        }
        if (FIRST_LOWER.equals(firstLetter)
                || (FIRST_SMART.equals(firstLetter) && !startsSentence(before))) {
            int i = 0;
            while (i < text.length() && !Character.isLetterOrDigit(text.charAt(i))) i++;
            text = lowerWordAt(text, i);
        }
        // Strip before replacing, so a spoken "period" at the end is kept.
        if (!stripChars.isEmpty() || !stripMarks.isEmpty()) text = stripTrailing(text);
        if (pattern != null) text = replace(text, before);
        return text;
    }

    private String replace(String text, CharSequence before) {
        Matcher m = pattern.matcher(text);
        StringBuilder out = new StringBuilder();
        int pos = 0;
        boolean lowerNext = false;
        while (m.find()) {
            Rule rule = null;
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) != null) {
                    rule = rules.get(g - 1);
                    break;
                }
            }
            if (!rule.always && isNounUse(text, m.start(), m.end(), before)) continue;
            String to = rule.to;
            appendSegment(out, text, pos, m.start(), lowerNext);
            lowerNext = false;
            pos = m.end();
            if (!isPunctuation(to)) {
                if (to.isEmpty()) {
                    // Deleted word: keep a single space between its neighbors.
                    trimEnd(out);
                    if (out.length() == 0) {
                        while (pos < text.length()
                                && MODEL_PUNCTUATION.indexOf(text.charAt(pos)) >= 0) pos++;
                    }
                    pos = skipSpaces(text, pos);
                    if (out.length() > 0 && pos < text.length()
                            && !isPunctuation(text.substring(pos, pos + 1))) {
                        out.append(' ');
                    }
                } else {
                    out.append(to);
                }
                continue;
            }
            // Spoken punctuation replaces the model's own: "hello Comma, world"
            // becomes "hello, world".
            trimEnd(out);
            out.append(to);
            boolean absorbedEnd = false;
            while (pos < text.length() && MODEL_PUNCTUATION.indexOf(text.charAt(pos)) >= 0) {
                if (SENTENCE_END.indexOf(text.charAt(pos)) >= 0) absorbedEnd = true;
                pos++;
            }
            pos = skipSpaces(text, pos);
            if (pos < text.length()) {
                out.append(' ');
                // The model ended a sentence at the spoken word, but it goes on.
                lowerNext = absorbedEnd && SENTENCE_END.indexOf(to.charAt(to.length() - 1)) < 0;
            }
        }
        appendSegment(out, text, pos, text.length(), lowerNext);
        return out.toString();
    }

    /**
     * Whether the match at {@code start..end} follows a determiner or comes
     * before "of". At the chunk start, the previous word is in {@code before}.
     */
    private static boolean isNounUse(String text, int start, int end, CharSequence before) {
        CharSequence left = start > 0 || before == null ? text.substring(0, start) : before;
        int i = left.length();
        while (i > 0 && left.charAt(i - 1) == ' ') i--;
        int wordEnd = i;
        while (i > 0 && Character.isLetter(left.charAt(i - 1))) i--;
        if (i < wordEnd && DETERMINERS.contains(left.subSequence(i, wordEnd).toString()
                .toLowerCase(Locale.ROOT))) {
            return true;
        }
        int j = skipSpaces(text, end);
        return j > end && text.regionMatches(true, j, "of", 0, 2)
                && (j + 2 == text.length() || !Character.isLetterOrDigit(text.charAt(j + 2)));
    }

    private static void appendSegment(StringBuilder out, String text, int start, int end,
            boolean lowerFirst) {
        String segment = text.substring(start, end);
        out.append(lowerFirst ? lowerWordAt(segment, 0) : segment);
    }

    private String stripTrailing(String text) {
        int end = text.length();
        while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) end--;
        // When the text ends with a longer mark, remove only that mark.
        for (String mark : stripMarks) {
            if (text.startsWith(mark, end - mark.length())) {
                return text.substring(0, end - mark.length());
            }
        }
        // Keep an ellipsis.
        if (end >= 2 && text.startsWith("..", end - 2)) return text.substring(0, end);
        while (end > 0 && stripChars.indexOf(text.charAt(end - 1)) >= 0) end--;
        return text.substring(0, end);
    }

    /**
     * Splits marks separated by spaces: single characters go to {@code chars},
     * longer marks to {@code longer}.
     */
    private static void splitMarks(String marks, StringBuilder chars, List<String> longer) {
        for (String mark : marks.trim().split("\\s+")) {
            if (mark.length() == 1) {
                chars.append(mark);
            } else if (!mark.isEmpty()) {
                longer.add(mark);
            }
        }
    }

    /** Whether text after {@code before} starts a new sentence. */
    private static boolean startsSentence(CharSequence before) {
        if (before == null) return true;
        int i = before.length();
        while (i > 0 && Character.isWhitespace(before.charAt(i - 1))) {
            if (before.charAt(i - 1) == '\n') return true;
            i--;
        }
        return i == 0 || SENTENCE_END.indexOf(before.charAt(i - 1)) >= 0;
    }

    /**
     * Lowercases the word at {@code i} unless it is "I" (or I'm, I'll, ...)
     * or written in all caps.
     */
    private static String lowerWordAt(String text, int i) {
        if (i >= text.length() || !Character.isUpperCase(text.charAt(i))) return text;
        int end = i;
        boolean hasLower = false;
        while (end < text.length() && (Character.isLetter(text.charAt(end))
                || text.charAt(end) == '\'' || text.charAt(end) == '\u2019')) {
            if (Character.isLowerCase(text.charAt(end))) hasLower = true;
            end++;
        }
        String word = text.substring(i, end);
        if (word.matches("I(['\u2019](m|ll|ve|d))?")) return text;
        if (!hasLower && word.length() > 1) return text;
        return text.substring(0, i) + Character.toLowerCase(text.charAt(i)) + text.substring(i + 1);
    }

    /** Whether the text is only closing punctuation (so it sticks to the word before). */
    static boolean isPunctuation(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            switch (Character.getType(s.charAt(i))) {
                case Character.END_PUNCTUATION:
                case Character.FINAL_QUOTE_PUNCTUATION:
                case Character.OTHER_PUNCTUATION:
                    break;
                default:
                    return false;
            }
        }
        return true;
    }

    /**
     * Whether a new rule that types {@code to} starts in the "Always" mode.
     * Only a punctuation rule starts as "Smart match", so "a period of time"
     * is left alone.
     */
    static boolean startsAlways(String to) {
        return !isPunctuation(to);
    }

    private static void trimEnd(StringBuilder sb) {
        while (sb.length() > 0 && Character.isWhitespace(sb.charAt(sb.length() - 1))) {
            sb.setLength(sb.length() - 1);
        }
    }

    private static int skipSpaces(String text, int pos) {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        return pos;
    }

    // --- Settings files ----------------------------------------------------

    private static String readStripChars(File dir) {
        String s = readFile(new File(dir, STRIP_CHARS));
        return s == null ? DEFAULT_STRIP_CHARS : s;
    }

    static void writeStripChars(File dir, String chars) {
        writeFile(new File(dir, STRIP_CHARS), chars);
    }

    /**
     * The marks removed from the end of a chunk: {characters, other marks}.
     * Both are empty while the marker file strip_trailing_off exists.
     */
    static String[] readStripMarks(File dir) {
        if (new File(dir, STRIP_TRAILING_OFF).exists()) return new String[] {"", ""};
        String other = readFile(new File(dir, STRIP_OTHER));
        return new String[] {readStripChars(dir), other == null ? "" : other.trim()};
    }

    /**
     * The value shown for the trailing punctuation setting: "Period",
     * "Period, comma", or "Period +2" for more than two marks. Marks without a
     * name are shown as typed.
     *
     * @param chars characters to remove ("" = none)
     * @param other more marks, separated by spaces
     * @param names the names of NAMED_MARKS in that order ("period", "comma", ...)
     * @param none the value when nothing is removed
     */
    static String stripSummary(String chars, String other, String[] names, String none) {
        StringBuilder sb = new StringBuilder(chars);
        List<String> longer = new ArrayList<>();
        splitMarks(other, sb, longer);
        String singles = sb.toString();
        Set<String> shown = new LinkedHashSet<>();
        for (int i = 0; i < NAMED_MARKS.length(); i++) {
            if (singles.indexOf(NAMED_MARKS.charAt(i)) < 0) continue;
            String name = names[i];
            if (shown.isEmpty() && !name.isEmpty()) {
                // Only the first name starts with a capital: "Period, comma".
                name = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            }
            shown.add(name);
        }
        addUnnamed(singles, shown);
        shown.addAll(longer);
        if (shown.isEmpty()) return none;
        if (shown.size() <= 2) return String.join(", ", shown);
        return shown.iterator().next() + " +" + (shown.size() - 1);
    }

    /**
     * The text of the "Other" field of the trailing punctuation dialog: the
     * saved marks without a check box, separated by spaces. The characters
     * of {@code chars} without a name come first, then {@code other} as saved.
     */
    static String otherMarks(String chars, String other) {
        Set<String> marks = new LinkedHashSet<>();
        addUnnamed(chars, marks);
        for (String mark : other.trim().split("\\s+")) {
            if (!mark.isEmpty()) marks.add(mark);
        }
        return String.join(" ", marks);
    }

    /** Adds each character of {@code singles} that has no name, as typed. */
    private static void addUnnamed(String singles, Set<String> out) {
        for (int i = 0; i < singles.length(); ) {
            int c = singles.codePointAt(i);
            i += Character.charCount(c);
            if (!Character.isWhitespace(c) && NAMED_MARKS.indexOf(c) < 0) {
                out.add(new String(Character.toChars(c)));
            }
        }
    }

    /**
     * The first-letter mode. Without a valid saved mode: FIRST_SMART, or
     * FIRST_UNCHANGED when the old marker of the smart capitals switch exists.
     */
    static String readFirstLetter(File dir) {
        String s = readFile(new File(dir, FIRST_LETTER));
        s = s == null ? "" : s.trim();
        if (s.equals(FIRST_UNCHANGED) || s.equals(FIRST_SMART) || s.equals(FIRST_LOWER)) return s;
        return new File(dir, SMART_CAPS_OFF).exists() ? FIRST_UNCHANGED : FIRST_SMART;
    }

    static List<Rule> defaultRules() {
        List<Rule> rules = new ArrayList<>();
        rules.add(new Rule("colon", ":"));
        rules.add(new Rule("comma", ","));
        rules.add(new Rule("exclamation point", "!"));
        rules.add(new Rule("period", "."));
        rules.add(new Rule("question mark", "?"));
        return rules;
    }

    /** The saved replace rules, or the defaults if none were saved yet. */
    static List<Rule> loadRules(File dir) {
        String s = readFile(new File(dir, REPLACE_RULES));
        return s == null ? defaultRules() : parseRules(s);
    }

    static void saveRules(File dir, List<Rule> rules) {
        writeFile(new File(dir, REPLACE_RULES), formatRules(rules));
    }

    /**
     * One rule per line: X, a tab, Y, with backslash escapes for \t \n \\.
     * An "always" rule has a third field "always".
     */
    static String formatRules(List<Rule> rules) {
        StringBuilder sb = new StringBuilder();
        for (Rule r : rules) {
            sb.append(escape(r.from)).append('\t').append(escape(r.to));
            if (r.always) sb.append("\talways");
            sb.append('\n');
        }
        return sb.toString();
    }

    static List<Rule> parseRules(String s) {
        List<Rule> rules = new ArrayList<>();
        for (String line : s.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab < 0) continue;
            String from = unescape(line.substring(0, tab)).trim();
            String to = line.substring(tab + 1);
            int tab2 = to.indexOf('\t');
            boolean always = tab2 >= 0 && to.substring(tab2 + 1).equals("always");
            if (tab2 >= 0) to = to.substring(0, tab2);
            if (!from.isEmpty()) rules.add(new Rule(from, unescape(to), always));
        }
        return rules;
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n");
    }

    static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(n == 't' ? '\t' : n == 'n' ? '\n' : n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** The file's content, or null if it doesn't exist. */
    static String readFile(File f) {
        if (!f.exists()) return null;
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    static void writeFile(File f, String value) {
        try (OutputStream os = new FileOutputStream(f)) {
            os.write(value.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            // Nothing to do; the previous setting stays.
        }
    }
}
