package com.ionecho.privatevoicekeyboard;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Language codes as the models report them and the language settings store
 * them: BCP 47 tags such as "de" or "pt-BR", where "_" counts as "-" and case
 * does not count. Two codes are the same language when their primary
 * subtags match: "de-DE" matches "de". Names come from {@link Locale}; a code
 * it has no name for shows as it is.
 */
final class Languages {

    /** The translation target of a model that lists none: Whisper translates only to English. */
    static final String ENGLISH = "en";
    /** What the former Translate to English switch wrote into model_translate. */
    private static final String OLD_SWITCH_ON = "1";

    private Languages() {}

    /** The primary subtag of a code in lower case: "de" for "de-DE"; "" for none. */
    static String primary(String code) {
        String c = code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
        int end = 0;
        while (end < c.length() && c.charAt(end) != '-' && c.charAt(end) != '_') end++;
        return c.substring(0, end);
    }

    /**
     * The index of {@code code} in {@code codes}: the same code (case does
     * not count), else the first one of its language; -1 when there is none.
     */
    static int indexOf(List<String> codes, String code) {
        for (int i = 0; i < codes.size(); i++) {
            if (codes.get(i).equalsIgnoreCase(code)) return i;
        }
        String language = primary(code);
        if (language.isEmpty()) return -1;
        for (int i = 0; i < codes.size(); i++) {
            if (language.equals(primary(codes.get(i)))) return i;
        }
        return -1;
    }

    /**
     * The Spoken language a new install starts with: the code of
     * {@code tags} for the device language {@code device} ({@link #indexOf}),
     * or "" (Auto) when the list has none.
     */
    static String deviceDefault(List<String> tags, String device) {
        int i = indexOf(tags, device);
        return i < 0 ? "" : tags.get(i);
    }

    /**
     * Whether the Spoken language setting {@code spoken} names a language
     * that is not in {@code languages}, the languages of a model. Never for
     * Auto ("" or "auto") or a model that lists no languages.
     */
    static boolean missing(List<String> languages, String spoken) {
        return !languages.isEmpty() && !primary(spoken).isEmpty()
                && !spoken.trim().equalsIgnoreCase("auto") && indexOf(languages, spoken) < 0;
    }

    /**
     * The code of the Spoken language setting {@code spoken} in the keyboard
     * status: its primary subtag in upper case, "DE" for "de-DE"; "" for
     * Auto ("" or "auto") or a value that is not a language code.
     */
    static String statusCode(String spoken) {
        String language = primary(spoken);
        return language.matches("[a-z]{2,3}") ? language.toUpperCase(Locale.ROOT) : "";
    }

    /** The name of a code in {@code display}: "German (Germany)" for "de-DE". */
    static String name(String code, Locale display) {
        String name = locale(code).getDisplayName(display);
        return name.isEmpty() ? code : name;
    }

    /** The name of the language of a code, without its region: "German" for "de-DE". */
    static String languageName(String code, Locale display) {
        String name = locale(code).getDisplayLanguage(display);
        return name.isEmpty() ? code : name;
    }

    private static Locale locale(String code) {
        return Locale.forLanguageTag(code.trim().replace('_', '-'));
    }

    /**
     * {@code codes} without blanks and repeats ("_" as "-", case does not
     * count), sorted by their names in {@code display}.
     */
    static List<String> sorted(List<String> codes, Locale display) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Map<String, String> names = new HashMap<>();
        for (String code : codes) {
            String c = code.trim();
            if (!c.isEmpty() && seen.add(c.replace('_', '-').toLowerCase(Locale.ROOT))) {
                out.add(c);
                names.put(c, name(c, display));
            }
        }
        Collator collator = Collator.getInstance(display);
        out.sort((a, b) -> collator.compare(names.get(a), names.get(b)));
        return out;
    }

    /**
     * The codes of a pick list: "" first (Auto, or Same as spoken), then
     * {@code codes} as {@link #sorted} gives them.
     */
    static List<String> choices(List<String> codes, Locale display) {
        List<String> out = sorted(codes, display);
        out.add(0, "");
        return out;
    }

    /** The translation targets of a model: the ones the engine lists, else English. */
    static List<String> targets(List<String> listed) {
        return listed.isEmpty() ? Collections.singletonList(ENGLISH) : listed;
    }

    /**
     * The target code of a stored typed language: "" is same as spoken, and
     * "1", which the former Translate to English switch wrote, is English.
     */
    static String typedTarget(String value) {
        String v = value == null ? "" : value.trim();
        return v.equals(OLD_SWITCH_ON) ? ENGLISH : v;
    }
}
