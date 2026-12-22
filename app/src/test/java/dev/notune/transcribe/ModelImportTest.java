package dev.notune.transcribe;

import static org.junit.Assert.assertEquals;

import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class ModelImportTest {

    private static final long MB = 1048576;
    private static final long GB = 1073741824;

    private Locale locale;

    @Before
    public void setUp() {
        locale = Locale.getDefault();
        Locale.setDefault(Locale.US);
    }

    @After
    public void tearDown() {
        Locale.setDefault(locale);
    }

    @Test
    public void sizeTextUsesBinaryMegabytes() {
        // The recommended model: 472.86 MB, not the 496 MB of decimal units.
        assertEquals("473 MB", ModelImport.sizeText(495831520L));
        assertEquals("0 MB", ModelImport.sizeText(0));
        assertEquals("0 MB", ModelImport.sizeText(MB / 2 - 1));
        assertEquals("1 MB", ModelImport.sizeText(MB / 2));
        assertEquals("1 MB", ModelImport.sizeText(MB));
        assertEquals("610 MB", ModelImport.sizeText(624640L * 1024));
        assertEquals("1023 MB", ModelImport.sizeText(1023 * MB));
    }

    @Test
    public void sizeTextUsesGigabytesFrom1024Megabytes() {
        // 1023.5 MB rounds to 1024 MB: shown as 1 GB, never as "1024 MB".
        assertEquals("1 GB", ModelImport.sizeText(1023 * MB + MB / 2));
        assertEquals("1 GB", ModelImport.sizeText(GB));
        assertEquals("1.2 GB", ModelImport.sizeText(GB + GB / 5));
        assertEquals("1.5 GB", ModelImport.sizeText(GB + GB / 2));
        assertEquals("2 GB", ModelImport.sizeText(2 * GB - MB));
        assertEquals("15.2 GB", ModelImport.sizeText(15 * GB + GB / 5));
    }

    @Test
    public void sizeTextUsesTheDecimalSeparatorOfTheLocale() {
        Locale.setDefault(Locale.GERMANY);
        assertEquals("1,2 GB", ModelImport.sizeText(GB + GB / 5));
        assertEquals("473 MB", ModelImport.sizeText(495831520L));
    }
}
