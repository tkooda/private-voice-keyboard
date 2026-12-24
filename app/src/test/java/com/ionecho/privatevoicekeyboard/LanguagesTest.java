package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.junit.Test;

public class LanguagesTest {

    private static List<String> list(String... codes) {
        return Arrays.asList(codes);
    }

    @Test
    public void primarySubtag() {
        assertEquals("de", Languages.primary("de-DE"));
        assertEquals("en", Languages.primary(" EN_us "));
        assertEquals("yue", Languages.primary("yue"));
        assertEquals("", Languages.primary(""));
        assertEquals("", Languages.primary(null));
        assertEquals("", Languages.primary("-DE"));
    }

    @Test
    public void matchesByPrimarySubtag() {
        List<String> model = list("en", "de", "pt-BR");
        assertEquals(1, Languages.indexOf(model, "de-DE"));
        assertEquals(1, Languages.indexOf(model, "DE"));
        assertEquals(2, Languages.indexOf(model, "pt-PT"));
        assertEquals(0, Languages.indexOf(model, "en_GB"));
        assertEquals(-1, Languages.indexOf(model, "fr-FR"));
        assertEquals(-1, Languages.indexOf(model, ""));
        assertEquals(-1, Languages.indexOf(model, null));
    }

    @Test
    public void sameCodeBeforeSameLanguage() {
        List<String> codes = list("", "pt-PT", "pt-BR");
        assertEquals(2, Languages.indexOf(codes, "pt-br"));
        assertEquals(1, Languages.indexOf(codes, "pt"));
        assertEquals(0, Languages.indexOf(codes, ""));
    }

    @Test
    public void missingSpokenLanguage() {
        List<String> model = list("en", "de");
        assertFalse(Languages.missing(model, "de-DE"));
        assertTrue(Languages.missing(model, "fr-FR"));
        assertTrue(Languages.missing(model, "x!y"));
        // Auto, and a model that lists no languages, miss nothing.
        assertFalse(Languages.missing(model, ""));
        assertFalse(Languages.missing(model, "auto"));
        assertFalse(Languages.missing(model, "AUTO"));
        assertFalse(Languages.missing(Collections.emptyList(), "fr-FR"));
    }

    @Test
    public void namesFromLocale() {
        assertEquals("German", Languages.name("de", Locale.ENGLISH));
        assertEquals("German (Germany)", Languages.name("de-DE", Locale.ENGLISH));
        assertEquals("English (United States)", Languages.name("en_US", Locale.ENGLISH));
        assertEquals("German", Languages.languageName("de-DE", Locale.ENGLISH));
        // A code without a name shows as it is.
        assertEquals("x!y", Languages.name("x!y", Locale.ENGLISH));
        assertEquals("x!y", Languages.languageName("x!y", Locale.ENGLISH));
    }

    @Test
    public void sortedByNameWithoutRepeats() {
        // English, French, German.
        assertEquals(list("en", "fr", "de"),
                Languages.sorted(list("fr", "de", " en ", "DE", "", "en"), Locale.ENGLISH));
        assertEquals(list("en-US", "pt-BR"),
                Languages.sorted(list("pt-BR", "en-US", "en_us", "pt_BR"), Locale.ENGLISH));
        // Deutsch, Englisch, Franzoesisch: sorted in the display language.
        assertEquals(list("de", "en", "fr"),
                Languages.sorted(list("fr", "en", "de"), Locale.GERMAN));
        assertEquals(list(), Languages.sorted(list(), Locale.ENGLISH));
    }

    @Test
    public void pickListStartsWithTheEmptyChoice() {
        assertEquals(list("", "en", "de"), Languages.choices(list("de", "en", "de"), Locale.ENGLISH));
        assertEquals(list(""), Languages.choices(list(), Locale.ENGLISH));
    }

    @Test
    public void targetsAreEnglishWhenNoneListed() {
        assertEquals(list("en"), Languages.targets(list()));
        assertEquals(list("de", "fr"), Languages.targets(list("de", "fr")));
        assertEquals(list("", "en"),
                Languages.choices(Languages.targets(list()), Locale.ENGLISH));
    }

    @Test
    public void typedLanguageValues() {
        assertEquals("", Languages.typedTarget(""));
        assertEquals("", Languages.typedTarget(null));
        assertEquals("", Languages.typedTarget(" \n"));
        // The former Translate to English switch wrote "1".
        assertEquals("en", Languages.typedTarget("1"));
        assertEquals("en", Languages.typedTarget("1\n"));
        assertEquals("de", Languages.typedTarget(" de \n"));
        assertEquals("pt-BR", Languages.typedTarget("pt-BR"));
    }

    @Test
    public void statusCode() {
        assertEquals("DE", Languages.statusCode("de-DE"));
        assertEquals("EN", Languages.statusCode(" en_GB\n"));
        assertEquals("PT", Languages.statusCode("pt-BR"));
        assertEquals("FR", Languages.statusCode("fr"));
        assertEquals("YUE", Languages.statusCode("yue"));
        // Auto has no code.
        assertEquals("", Languages.statusCode(""));
        assertEquals("", Languages.statusCode(null));
        assertEquals("", Languages.statusCode("auto"));
        assertEquals("", Languages.statusCode("AUTO"));
        // Malformed values have none.
        assertEquals("", Languages.statusCode("-DE"));
        assertEquals("", Languages.statusCode("d"));
        assertEquals("", Languages.statusCode("deutsch"));
        assertEquals("", Languages.statusCode("12-DE"));
        assertEquals("", Languages.statusCode("de DE"));
        assertEquals("", Languages.statusCode("x!y"));
        assertEquals("", Languages.statusCode("\u00e4\u00e4"));
    }

    @Test
    public void deviceDefaultIsTheListCodeOfTheDeviceLanguage() {
        List<String> tags = list("", "en-US", "en-GB", "de-DE", "pt-PT", "pt-BR");
        assertEquals("en-GB", Languages.deviceDefault(tags, "en-GB"));
        assertEquals("en-US", Languages.deviceDefault(tags, "en-AU"));
        assertEquals("de-DE", Languages.deviceDefault(tags, "de-AT"));
        assertEquals("de-DE", Languages.deviceDefault(tags, "de"));
        assertEquals("pt-BR", Languages.deviceDefault(tags, "pt-BR"));
        // Not in the list, or no language: Auto.
        assertEquals("", Languages.deviceDefault(tags, "fr-FR"));
        assertEquals("", Languages.deviceDefault(tags, "und"));
        assertEquals("", Languages.deviceDefault(tags, ""));
    }
}
