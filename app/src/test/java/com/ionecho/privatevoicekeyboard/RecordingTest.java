package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
        String xml = new String(Files.readAllBytes(
                new File("src/main/res/values/recording_script.xml").toPath()),
                StandardCharsets.UTF_8);
        List<String> items = new ArrayList<>();
        Matcher m = Pattern.compile("<item>(.*?)</item>").matcher(xml);
        while (m.find()) items.add(m.group(1).replace("\\'", "'"));
        return items;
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
    public void scriptIsEnglishOnly() {
        for (String dir : new String[] {"de", "es", "fr", "it", "pt", "ru"}) {
            assertFalse(new File("src/main/res/values-" + dir + "/recording_script.xml").exists());
        }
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
}
