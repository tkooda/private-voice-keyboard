package com.ionecho.privatevoicekeyboard;

import java.io.File;

/**
 * The extra keys beside the record button: which key is in each slot, and
 * how a key's text is spaced against the text before the cursor.
 */
final class ExtraKeys {

    static final String FILE = "extra_keys";
    /** Left 1-3, then right 1-3. */
    static final int SLOTS = 6;

    // A slot holds "" (no key), an action, or TEXT_PREFIX + the text it types.
    static final String NONE = "";
    static final String SPACE = "a:space";
    static final String NEWLINE = "a:newline";
    static final String DELETE_WORD = "a:delete_word";
    static final String BACKSPACE = "a:backspace";
    static final String SHIFT = "a:shift";
    static final String TEXT_PREFIX = "t:";

    // Punctuation that sticks to the word before it.
    private static final String CLOSING = ".,?!:;)";
    // Punctuation the model may repeat after the same key was tapped.
    private static final String REPEATABLE = ".,?!:;";

    private ExtraKeys() {}

    static String text(String s) {
        return TEXT_PREFIX + s;
    }

    static boolean isText(String key) {
        return key.startsWith(TEXT_PREFIX);
    }

    static String textOf(String key) {
        return key.substring(TEXT_PREFIX.length());
    }

    static String[] defaults() {
        return new String[] {text("("), text(")"), text("\""), text("."), text(","), NONE};
    }

    /** The saved slots, or the defaults if none were saved yet. */
    static String[] load(File dir) {
        String s = TextRules.readFile(new File(dir, FILE));
        if (s == null) return defaults();
        String[] keys = new String[SLOTS];
        String[] lines = s.split("\n", -1);
        for (int i = 0; i < SLOTS; i++) {
            keys[i] = i < lines.length ? valid(TextRules.unescape(lines[i])) : NONE;
        }
        return keys;
    }

    /** {@code key} if it is a known action or a text key, else NONE. */
    private static String valid(String key) {
        if (key.equals(SPACE) || key.equals(NEWLINE) || key.equals(DELETE_WORD)
                || key.equals(BACKSPACE) || key.equals(SHIFT)) return key;
        if (key.startsWith(TEXT_PREFIX) && key.length() > TEXT_PREFIX.length()) return key;
        return NONE;
    }

    /** One slot per line, with backslash escapes for \n \\. */
    static void save(File dir, String[] keys) {
        StringBuilder sb = new StringBuilder();
        for (String key : keys) sb.append(TextRules.escape(key)).append('\n');
        TextRules.writeFile(new File(dir, FILE), sb.toString());
    }

    /** How many slots hold a key. */
    static int count(String[] keys) {
        int n = 0;
        for (String key : keys) {
            if (!key.equals(NONE)) n++;
        }
        return n;
    }

    /** Whether {@code key} sticks to the word before it, like ")". */
    static boolean closes(String key, CharSequence before) {
        if (key.equals("\"")) return quoteIsOpen(before);
        if (key.isEmpty()) return false;
        for (int i = 0; i < key.length(); i++) {
            if (CLOSING.indexOf(key.charAt(i)) < 0) return false;
        }
        return true;
    }

    /** Whether {@code key} starts a new part, like "(". */
    static boolean opens(String key, CharSequence before) {
        return key.equals("(") || (key.equals("\"") && !quoteIsOpen(before));
    }

    /** How many chars before the cursor to delete before typing {@code key}. */
    static int spacesToRemove(String key, CharSequence before) {
        int n = before.length();
        return closes(key, before) && n > 0 && before.charAt(n - 1) == ' ' ? 1 : 0;
    }

    /** The text to type for {@code key}: "(" gets a space before it after a word. */
    static String textToCommit(String key, CharSequence before) {
        int n = before.length();
        return opens(key, before) && n > 0 && !Character.isWhitespace(before.charAt(n - 1))
                ? " " + key : key;
    }

    /** Whether dictated text right after {@code before} must not get a space before it. */
    static boolean noSpaceAfter(CharSequence before) {
        int n = before.length();
        if (n == 0) return false;
        char c = before.charAt(n - 1);
        // An odd count includes this quote, so it opened a quotation.
        return c == '(' || (c == '"' && quoteIsOpen(before));
    }

    /**
     * Drops punctuation at the start of {@code text} that is already right
     * before the cursor (the key was tapped, then the model wrote it too).
     */
    static String dropRepeated(String text, CharSequence before) {
        if (before == null) return text;
        int first = 0;
        while (first < text.length() && Character.isWhitespace(text.charAt(first))) first++;
        if (first == text.length()) return text;
        char c = text.charAt(first);
        if (REPEATABLE.indexOf(c) < 0 || text.startsWith("..", first)) return text;
        int i = before.length();
        while (i > 0 && before.charAt(i - 1) == ' ') i--;
        if (i == 0 || before.charAt(i - 1) != c) return text;
        int start = first + 1;
        while (start < text.length() && Character.isWhitespace(text.charAt(start))) start++;
        return text.substring(start);
    }

    /**
     * How many chars "Delete last word" removes: the spaces before the
     * cursor, the word, and the spaces before the word. A line break alone
     * is removed by itself.
     */
    static int deleteWordLength(CharSequence before) {
        int i = before.length();
        while (i > 0 && before.charAt(i - 1) == ' ') i--;
        while (i > 0 && !Character.isWhitespace(before.charAt(i - 1))) i--;
        while (i > 0 && before.charAt(i - 1) == ' ') i--;
        if (i == before.length() && i > 0) i--;
        return before.length() - i;
    }

    /**
     * The last word of {@code before}, and any spaces after it, in its next
     * case: word, Word, WORD, then word again. "" if there is no word. It is
     * always as long as the text it replaces ("ß" stays, not "SS").
     */
    static String shiftWord(CharSequence before) {
        int end = before.length();
        while (end > 0 && before.charAt(end - 1) == ' ') end--;
        int start = end;
        while (start > 0 && !Character.isWhitespace(before.charAt(start - 1))) start--;
        if (start == end) return "";
        String word = before.subSequence(start, end).toString();
        String lower = mapChars(word, false);
        String upper = mapChars(word, true);
        String next = word.equals(lower) ? capitalize(lower) : word.equals(upper) ? lower : upper;
        return next + before.subSequence(end, before.length());
    }

    private static String mapChars(String word, boolean upper) {
        char[] chars = word.toCharArray();
        for (int i = 0; i < chars.length; i++) {
            chars[i] = upper ? Character.toUpperCase(chars[i]) : Character.toLowerCase(chars[i]);
        }
        return new String(chars);
    }

    /** {@code word} with its first letter as a capital, also after "(" or a quote. */
    private static String capitalize(String word) {
        int i = 0;
        while (i < word.length() && !Character.isLetter(word.charAt(i))) i++;
        if (i == word.length()) return word;
        return word.substring(0, i) + Character.toTitleCase(word.charAt(i)) + word.substring(i + 1);
    }

    /** Whether the current line before the cursor has an odd number of '"'. */
    private static boolean quoteIsOpen(CharSequence before) {
        boolean open = false;
        for (int i = before.length() - 1; i >= 0 && before.charAt(i) != '\n'; i--) {
            if (before.charAt(i) == '"') open = !open;
        }
        return open;
    }
}
