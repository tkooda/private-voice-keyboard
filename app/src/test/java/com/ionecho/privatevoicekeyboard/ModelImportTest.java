package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Locale;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ModelImportTest {

    private static final long MB = 1048576;
    private static final long GB = 1073741824;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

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
    public void fileNameKeepsAGgufName() {
        assertEquals("model.gguf", ModelImport.fileName("model.gguf"));
        assertEquals("Model-Q4_K_M.GGUF", ModelImport.fileName("Model-Q4_K_M.GGUF"));
        assertEquals("my model (1).gguf", ModelImport.fileName("my model (1).gguf"));
        assertEquals(".hidden.gguf", ModelImport.fileName(".hidden.gguf"));
    }

    @Test
    public void fileNameKeepsTheLastPathSegment() {
        assertEquals("x.gguf", ModelImport.fileName("../x.gguf"));
        assertEquals("x.gguf", ModelImport.fileName("../../files/x.gguf"));
        assertEquals("b.gguf", ModelImport.fileName("/sdcard/Download/b.gguf"));
    }

    @Test
    public void fileNameRejectsWhatIsNotASafeGgufName() {
        assertNull(ModelImport.fileName(null));
        assertNull(ModelImport.fileName(""));
        assertNull(ModelImport.fileName("notes.txt"));
        assertNull(ModelImport.fileName("model.gguf.part"));
        assertNull(ModelImport.fileName("dir/"));
        // Empty stem.
        assertNull(ModelImport.fileName(".gguf"));
        assertNull(ModelImport.fileName("dir/.GGUF"));
        // Backslash, "..", control characters.
        assertNull(ModelImport.fileName("..\\x.gguf"));
        assertNull(ModelImport.fileName("a\\b.gguf"));
        assertNull(ModelImport.fileName("x..gguf"));
        assertNull(ModelImport.fileName("a..b.gguf"));
        assertNull(ModelImport.fileName("a\nb.gguf"));
        assertNull(ModelImport.fileName("a\u0000b.gguf"));
        assertNull(ModelImport.fileName("a\u007fb.gguf"));
        assertNull(ModelImport.fileName("a\u0085b.gguf"));
    }

    @Test
    public void spaceNeededKeepsAMargin() {
        assertEquals(495831520L + 64 * MB, ModelImport.spaceNeeded(495831520L));
    }

    @Test
    public void copyPercent() {
        assertEquals(0, ModelImport.copyPercent(0, 200));
        assertEquals(49, ModelImport.copyPercent(99, 200));
        assertEquals(100, ModelImport.copyPercent(200, 200));
        // A provider that reported too small a size.
        assertEquals(100, ModelImport.copyPercent(300, 200));
        // Size not known.
        assertEquals(-1, ModelImport.copyPercent(100, -1));
        assertEquals(-1, ModelImport.copyPercent(100, 0));
        assertEquals(50, ModelImport.copyPercent(1L << 40, 1L << 41));
    }

    @Test
    public void copyCompleteNeedsTheWholeFile() {
        assertTrue(ModelImport.copyComplete(200, 200));
        assertTrue(ModelImport.copyComplete(300, 200));
        assertFalse(ModelImport.copyComplete(199, 200));
        // An empty stream is no model, whatever the size.
        assertFalse(ModelImport.copyComplete(0, 0));
        assertFalse(ModelImport.copyComplete(0, -1));
        // Size not known: any bytes.
        assertTrue(ModelImport.copyComplete(1, -1));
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

    private File model(String name, byte[] bytes) throws IOException {
        File f = tmp.newFile(name);
        Files.write(f.toPath(), bytes);
        return f;
    }

    @Test
    public void sameModelFindsTheModelWithTheSameBytes() throws IOException {
        byte[] picked = {1, 2, 3, 4};
        File other = model("a.gguf", new byte[] {1, 2, 3, 5});
        File same = model("b.gguf", picked.clone());
        assertEquals(same, ModelImport.sameModel(Arrays.asList(other, same), picked.length,
                () -> new ByteArrayInputStream(picked)));
    }

    @Test
    public void sameModelHashesOnlyModelsOfTheSameSize() throws IOException {
        File shorter = model("a.gguf", new byte[] {1, 2, 3});
        int[] opened = {0};
        assertNull(ModelImport.sameModel(Arrays.asList(shorter), 4, () -> {
            opened[0]++;
            return new ByteArrayInputStream(new byte[] {1, 2, 3, 4});
        }));
        // No model has the size: the picked document is not read.
        assertEquals(0, opened[0]);
    }

    @Test
    public void sameModelSkipsAnUnknownSize() throws IOException {
        File same = model("a.gguf", new byte[] {1, 2});
        assertNull(ModelImport.sameModel(Arrays.asList(same), -1,
                () -> new ByteArrayInputStream(new byte[] {1, 2})));
    }

    @Test
    public void sha256OfAStream() throws IOException {
        byte[] hash = ModelImport.sha256(new ByteArrayInputStream("abc".getBytes("US-ASCII")));
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) hex.append(String.format("%02x", b));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                hex.toString());
    }

    @Test
    public void hexIsLowerCase() {
        assertEquals("00ff7f80", ModelImport.hex(new byte[] {0, -1, 127, -128}));
    }

    @Test
    public void modelHashIsKeptInItsHashFile() throws IOException {
        File m = model("a.gguf", "abc".getBytes("US-ASCII"));
        String abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertEquals(abc, ModelImport.modelHash(m));
        assertEquals(new File(m.getParentFile(), "a.gguf.sha256"), ModelImport.hashFile(m));
        assertEquals(abc, new String(Files.readAllBytes(ModelImport.hashFile(m).toPath()), "US-ASCII"));
        // A kept hash is not computed again; a bad one is.
        String other = abc.replace('b', 'c');
        Files.write(ModelImport.hashFile(m).toPath(), other.getBytes("US-ASCII"));
        assertEquals(other, ModelImport.modelHash(m));
        Files.write(ModelImport.hashFile(m).toPath(), "bad".getBytes("US-ASCII"));
        assertEquals(abc, ModelImport.modelHash(m));
    }

    @Test
    public void sameModelUsesTheKeptHash() throws IOException {
        byte[] picked = {1, 2, 3, 4};
        File m = model("a.gguf", new byte[] {9, 9, 9, 9});
        Files.write(ModelImport.hashFile(m).toPath(),
                ModelImport.hex(ModelImport.sha256(new ByteArrayInputStream(picked)))
                        .getBytes("US-ASCII"));
        assertEquals(m, ModelImport.sameModel(Arrays.asList(m), picked.length,
                () -> new ByteArrayInputStream(picked)));
    }
}
