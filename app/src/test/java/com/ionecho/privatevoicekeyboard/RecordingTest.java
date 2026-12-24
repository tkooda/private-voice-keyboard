package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class RecordingTest {

    /** The items of R.array.recording_script, read from the resource file. */
    private static List<String> script() throws Exception {
        return script("values");
    }

    /** The resource file of the script in the resource directory {@code values}. */
    private static String xml(String values) throws Exception {
        return new String(Files.readAllBytes(
                new File("src/main/res/" + values + "/recording_script.xml").toPath()),
                StandardCharsets.UTF_8);
    }

    /** The items of R.array.recording_script in {@code values}, unescaped. */
    static List<String> script(String values) throws Exception {
        List<String> items = new ArrayList<>();
        Matcher m = Pattern.compile("<item>(.*?)</item>").matcher(xml(values));
        while (m.find()) {
            Matcher u = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(m.group(1));
            StringBuffer item = new StringBuffer();
            while (u.find()) {
                u.appendReplacement(item, String.valueOf((char) Integer.parseInt(u.group(1), 16)));
            }
            u.appendTail(item);
            items.add(item.toString().replace("\\'", "'"));
        }
        return items;
    }

    /** R.string.recording_script_id in {@code values}. */
    private static String scriptId(String values) throws Exception {
        Matcher m = Pattern.compile("<string name=\"recording_script_id\">(.*?)</string>")
                .matcher(xml(values));
        assertTrue(values, m.find());
        return m.group(1);
    }

    @Test
    public void scriptHasNineSentences() throws Exception {
        List<String> items = script();
        assertEquals(9, items.size());
        for (String s : items) {
            assertTrue(s, s.matches("[A-Z].*[.?!]"));
        }
        assertEquals("Hi Siobhan, it's Mike.", items.get(0));
        assertEquals("Let's plan a half-hour follow-up there.", items.get(8));
    }

    @Test
    public void eachLanguageHasAScriptOfNineSentences() throws Exception {
        assertEquals(Recording.ENGLISH_SCRIPT, scriptId("values"));
        assertEquals("en", Recording.LANGUAGES.get(0));
        for (String lang : Recording.LANGUAGES.subList(1, Recording.LANGUAGES.size())) {
            String values = "values-" + lang;
            assertEquals(lang + "-1", scriptId(values));
            assertEquals(lang, Recording.language(scriptId(values)));
            List<String> items = script(values);
            assertEquals(lang, 9, items.size());
            for (String s : items) {
                // Spanish questions and exclamations start with an inverted mark.
                assertTrue(s, s.matches("[\\p{Lu}\u00bf\u00a1].*[.?!]"));
                assertFalse(s, s.contains("\\"));
            }
            assertTrue(lang, items.get(7).contains("555-0148"));
            assertTrue(lang, items.get(7).contains("example.com/rsvp"));
            assertTrue(lang, items.get(7).contains("mike.chen@example.com"));
        }
    }

    @Test
    public void languageOfAScriptIdOrFingerprint() {
        assertEquals("de", Recording.language("de-1"));
        assertEquals("pt", Recording.language("pt-1/9f0c"));
        assertEquals("en", Recording.language(""));
    }

    @Test
    public void fileNamesFromOne() {
        assertEquals("s1.wav", Recording.fileName(0));
        assertEquals("s9.wav", Recording.fileName(8));
    }

    @Test
    public void wavRoundTrip() throws Exception {
        File f = File.createTempFile("rec", ".wav");
        try {
            byte[] pcm = {0, 0, (byte) 0xff, 0x7f, 0, (byte) 0x80, 0, 0x40};
            Recording.write(f, pcm);
            assertEquals(44 + pcm.length, f.length());
            assertArrayEquals(new float[] {0f, 32767 / 32768f, -1f, 0.5f},
                    Recording.read(f), 0f);
            List<Recording.Clip> clips = Arrays.asList(new Recording.Clip("a", f));
            // 8 bytes = 4 samples = 0.25 ms at 16 kHz: rounds down.
            assertEquals(0, Recording.audioMs(clips));
        } finally {
            f.delete();
        }
    }

    @Test
    public void audioMsFromFileSize() throws Exception {
        File f = File.createTempFile("rec", ".wav");
        try {
            Recording.write(f, new byte[32000]);
            assertEquals(1000, Recording.audioMs(Arrays.asList(
                    new Recording.Clip("a", f), new Recording.Clip("b", new File(f + ".none")))));
        } finally {
            f.delete();
        }
    }

    @Test
    public void nextMissingWrapsAndEndsAtReview() {
        boolean[] none = new boolean[9];
        assertEquals(0, Recording.firstMissing(none));
        assertEquals(1, Recording.nextMissing(none, 0));
        boolean[] some = {true, true, true, false, true, false, true, true, true};
        assertEquals(3, Recording.firstMissing(some));
        // Re-recorded sentence 2: on to the next missing one.
        assertEquals(3, Recording.nextMissing(some, 1));
        assertEquals(5, Recording.nextMissing(some, 3));
        // After the last sentence: from the start again.
        assertEquals(3, Recording.nextMissing(some, 8));
        boolean[] all = new boolean[9];
        Arrays.fill(all, true);
        assertEquals(-1, Recording.firstMissing(all));
        assertEquals(-1, Recording.nextMissing(all, 4));
    }

    @Test
    public void levelOfPcm() {
        assertEquals(0f, Recording.level(new byte[0], 0), 0f);
        assertEquals(0f, Recording.level(new byte[100], 100), 0f);
        // Full scale clamps to 1; 1/12 of full scale (rms 1/12) gives 0.5.
        byte[] loud = {0, (byte) 0x80, (byte) 0xff, 0x7f};
        assertEquals(1f, Recording.level(loud, 4), 0f);
        short q = (short) Math.round(32768 / 12.0);
        byte[] half = {(byte) q, (byte) (q >> 8), (byte) -q, (byte) (-q >> 8)};
        assertEquals(0.5f, Recording.level(half, 4), 0.001f);
        // Only len bytes count.
        assertEquals(0f, Recording.level(loud, 1), 0f);
    }

    /** Three sentences of 3, 1 and 2 samples. */
    private static List<byte[]> three() {
        return Arrays.asList(new byte[] {1, 0, 2, 0, 3, 0}, new byte[] {4, 0},
                new byte[] {5, 0, 6, (byte) 0x80});
    }

    private static int int32(byte[] b, int at) {
        return (b[at] & 0xff) | ((b[at + 1] & 0xff) << 8) | ((b[at + 2] & 0xff) << 16)
                | ((b[at + 3] & 0xff) << 24);
    }

    @Test
    public void exportName() {
        assertEquals("my-recording-en-1.wav", Recording.exportName("en-1"));
    }

    @Test
    public void exportLayout() throws Exception {
        byte[] wav = Recording.exportWav("en-1", three());
        assertEquals("RIFF", new String(wav, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(wav.length - 8, int32(wav, 4));
        // The samples with 0.5 s of silence between.
        float[] samples = Recording.samples(wav, "x");
        int g = Recording.GAP;
        assertEquals(3 + g + 1 + g + 2, samples.length);
        assertEquals(1 / 32768f, samples[0], 0f);
        assertEquals(0f, samples[3], 0f);
        assertEquals(4 / 32768f, samples[3 + g], 0f);
        assertEquals(5 / 32768f, samples[4 + 2 * g], 0f);
        // fmt: PCM, mono, 16 kHz, 16-bit.
        int[] fmt = Recording.chunk(wav, "fmt ");
        assertEquals(16, fmt[1]);
        assertEquals(1, wav[fmt[0]]);
        assertEquals(1, wav[fmt[0] + 2]);
        assertEquals(16000, int32(wav, fmt[0] + 4));
        assertEquals(16, wav[fmt[0] + 14]);
        // One cue point per sentence start.
        int[] cue = Recording.chunk(wav, "cue ");
        assertEquals(4 + 24 * 3, cue[1]);
        assertEquals(3, int32(wav, cue[0]));
        int[] starts = {0, 3 + g, 4 + 2 * g};
        for (int i = 0; i < 3; i++) {
            int at = cue[0] + 4 + 24 * i;
            assertEquals(i + 1, int32(wav, at));
            assertEquals(starts[i], int32(wav, at + 4));
            assertEquals("data", new String(wav, at + 8, 4, StandardCharsets.US_ASCII));
            assertEquals(starts[i], int32(wav, at + 20));
        }
        // A labl with the sentence number per cue.
        int[] list = Recording.chunk(wav, "LIST");
        String adtl = new String(wav, list[0], list[1], StandardCharsets.US_ASCII);
        assertTrue(adtl, adtl.startsWith("adtl"));
        assertEquals(3, adtl.split("labl", -1).length - 1);
        assertTrue(adtl.contains("\u0003\u0000\u0000\u00003\u0000"));
        // The info chunk.
        int[] info = Recording.chunk(wav, "pvkr");
        String text = new String(wav, info[0], info[1], StandardCharsets.US_ASCII);
        assertTrue(text, text.startsWith("script=en-1\nlang=en\ncount=3\n"));
        assertTrue(text, text.contains("s2.start=" + (3 + g) + "\ns2.length=1\n"));
    }

    @Test
    public void importRoundTrip() throws Exception {
        List<byte[]> in = three();
        List<byte[]> out = Recording.importWav(Recording.exportWav("en-1", in), "en-1", 3);
        assertEquals(3, out.size());
        for (int i = 0; i < 3; i++) assertArrayEquals(in.get(i), out.get(i));
    }

    @Test
    public void importOfAnotherScriptIsRefused() throws Exception {
        byte[] wav = Recording.exportWav("de-1", three());
        int[] info = Recording.chunk(wav, "pvkr");
        String text = new String(wav, info[0], info[1], StandardCharsets.US_ASCII);
        assertTrue(text, text.startsWith("script=de-1\nlang=de\ncount=3\n"));
        assertEquals(3, Recording.importWav(wav, "de-1", 3).size());
        assertBad(wav, 3, R.string.recording_import_other_script);
    }

    @Test
    public void importFromCuesWithoutInfo() throws Exception {
        byte[] wav = Recording.exportWav("en-1", three());
        // Rename the info chunk: the cue points give the offsets.
        int[] info = Recording.chunk(wav, "pvkr");
        wav[info[0] - 8] = 'x';
        List<byte[]> out = Recording.importWav(wav, "en-1", 3);
        for (int i = 0; i < 3; i++) assertArrayEquals(three().get(i), out.get(i));
        // Without cue points too: not a recording.
        int[] cue = Recording.chunk(wav, "cue ");
        wav[cue[0] - 8] = 'x';
        assertBad(wav, 3, R.string.recording_import_not_mine);
    }

    private static void assertBad(byte[] wav, int count, int message) {
        try {
            Recording.importWav(wav, "en-1", count);
            fail("imported");
        } catch (Recording.BadFile e) {
            assertEquals(message, e.message);
        }
    }

    private static byte[] withInfo(String text) {
        byte[] wav = Recording.exportWav("en-1", three());
        int[] info = Recording.chunk(wav, "pvkr");
        byte[] head = Arrays.copyOf(wav, info[0] - 8);
        byte[] body = text.getBytes(StandardCharsets.US_ASCII);
        byte[] out = Arrays.copyOf(head, head.length + 8 + body.length);
        out[head.length] = 'p';
        out[head.length + 1] = 'v';
        out[head.length + 2] = 'k';
        out[head.length + 3] = 'r';
        out[head.length + 4] = (byte) body.length;
        System.arraycopy(body, 0, out, head.length + 8, body.length);
        return out;
    }

    @Test
    public void importChecks() {
        byte[] wav = Recording.exportWav("en-1", three());
        // Another sentence count.
        assertBad(wav, 9, R.string.recording_import_other_script);
        // Another script.
        assertBad(withInfo("script=en-2\ncount=3\n"), 3, R.string.recording_import_other_script);
        // Bad offsets.
        assertBad(withInfo("script=en-1\ncount=3\ns1.start=0\n"), 3,
                R.string.recording_import_not_mine);
        assertBad(withInfo("script=en-1\ncount=3\ns1.start=0\ns1.length=99999\n"
                + "s2.start=0\ns2.length=1\ns3.start=0\ns3.length=1\n"), 3,
                R.string.recording_import_not_mine);
        // Not a WAV.
        assertBad(new byte[100], 3, R.string.recording_import_not_mine);
        // Not 16 kHz mono 16-bit.
        int[] fmt = Recording.chunk(wav, "fmt ");
        byte[] stereo = wav.clone();
        stereo[fmt[0] + 2] = 2;
        assertBad(stereo, 3, R.string.recording_import_format);
        byte[] rate = wav.clone();
        rate[fmt[0] + 5] = 0x56; // 22050
        rate[fmt[0] + 4] = 0x22;
        assertBad(rate, 3, R.string.recording_import_format);
        byte[] bits = wav.clone();
        bits[fmt[0] + 14] = 8;
        assertBad(bits, 3, R.string.recording_import_format);
    }

    @Test(expected = java.io.IOException.class)
    public void readAllStopsAtMax() throws Exception {
        Recording.readAll(new java.io.ByteArrayInputStream(new byte[11]), 10);
    }

    @Test
    public void fingerprintFollowsTheRecordedFiles() throws Exception {
        assertEquals("", Recording.fingerprint("en-1", new ArrayList<>()));
        File dir = Files.createTempDirectory("rec").toFile();
        File s1 = new File(dir, "s1.wav");
        Files.write(s1.toPath(), new byte[100]);
        assertTrue(s1.setLastModified(1_000_000_000_000L));
        List<Recording.Clip> clips = Arrays.asList(new Recording.Clip("a", s1));
        String before = Recording.fingerprint("en-1", clips);
        assertTrue(before.startsWith("en-1/"));
        assertEquals(before, Recording.fingerprint("en-1", clips));
        // A sentence recorded again: another size or time.
        Files.write(s1.toPath(), new byte[200]);
        assertTrue(s1.setLastModified(1_000_000_000_000L));
        assertFalse(before.equals(Recording.fingerprint("en-1", clips)));
        String size = Recording.fingerprint("en-1", clips);
        assertTrue(s1.setLastModified(1_000_000_001_000L));
        assertFalse(size.equals(Recording.fingerprint("en-1", clips)));
        assertFalse(Recording.fingerprint("en-1", "a").equals(Recording.fingerprint("en-1", "b")));
    }

    @Test(timeout = 2000)
    public void chunkOfADamagedSizeEnds() {
        // A chunk size of 0xFFFFFFF8 looped forever as the signed -8.
        byte[] wav = new byte[36];
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, wav, 0, 4);
        System.arraycopy("WAVE".getBytes(StandardCharsets.US_ASCII), 0, wav, 8, 4);
        System.arraycopy("JUNK".getBytes(StandardCharsets.US_ASCII), 0, wav, 12, 4);
        wav[16] = (byte) 0xF8;
        wav[17] = (byte) 0xFF;
        wav[18] = (byte) 0xFF;
        wav[19] = (byte) 0xFF;
        assertNull(Recording.chunk(wav, "data"));
    }
}
