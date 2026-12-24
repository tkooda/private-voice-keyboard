package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

public class ModelInfoTest {

    private static final String FULL = "arch=nemotron\n"
            + "variant=streaming\n"
            + "streaming=1\n"
            + "lang_detect=0\n"
            + "translate=1\n"
            + "languages=en,de\n"
            + "translate_targets=en\n"
            + "audio_ms=10850\n"
            + "done_ms=10850\n"
            + "run_ms=2800\n"
            + "mem_kb=624000\n"
            + "stopped=0\n"
            + "text=In 1913, when Anthony Patch was 25 = x\n";

    /** A test result; {@code done} = -1 means the whole clip. */
    private static ModelInfo run(boolean streaming, long runMs, long done, boolean stopped,
            long memKb, String text) {
        return ModelInfo.parse("streaming=" + (streaming ? 1 : 0) + "\naudio_ms=10850\ndone_ms="
                + (done < 0 ? 10850 : done) + "\nrun_ms=" + runMs + "\nmem_kb=" + memKb
                + "\nstopped=" + (stopped ? 1 : 0) + "\ntext=" + text);
    }

    @Test
    public void parsesEveryKey() {
        ModelInfo info = ModelInfo.parse(FULL);
        assertNotNull(info);
        assertEquals("nemotron", info.arch);
        assertEquals("streaming", info.variant);
        assertTrue(info.streaming);
        assertFalse(info.langDetect);
        assertTrue(info.translate);
        assertEquals(Arrays.asList("en", "de"), info.languages);
        assertEquals(Collections.singletonList("en"), info.translateTargets);
        assertEquals(10850, info.audioMs);
        assertEquals(10850, info.doneMs);
        assertEquals(2800, info.runMs);
        assertEquals(624000, info.memKb);
        assertFalse(info.stopped);
        assertEquals("In 1913, when Anthony Patch was 25 = x", info.text);
    }

    @Test
    public void formatReadsBack() {
        assertEquals(FULL, ModelInfo.parse(FULL).format());
        String minimal = ModelInfo.parse("run_ms=5\naudio_ms=7").format();
        assertEquals("arch=\nvariant=\nstreaming=0\nlang_detect=0\ntranslate=0\nlanguages=\n"
                + "translate_targets=\naudio_ms=7\ndone_ms=0\nrun_ms=5\nmem_kb=0\nstopped=0\ntext=\n",
                minimal);
        assertEquals(minimal, ModelInfo.parse(minimal).format());
    }

    @Test
    public void toleratesOddLines() {
        ModelInfo info = ModelInfo.parse("\r\n junk line \r\n=no key\r\nnew_key=1\r\n"
                + " run_ms = 2000 \r\naudio_ms=10850\r\nrun_ms=3000\r\n"
                + "languages= en,, de ,\r\nmem_kb=lots\r\ndone_ms=-4\r\nstreaming=yes");
        assertNotNull(info);
        assertEquals(3000, info.runMs); // the last one wins
        assertEquals(Arrays.asList("en", "de"), info.languages);
        assertEquals(0, info.memKb);
        assertEquals(0, info.doneMs);
        assertFalse(info.streaming);
        assertEquals("", info.text);
    }

    @Test
    public void noInfo() {
        for (String s : new String[] {null, "", "\n\n", "garbage", "\u0000\u00ff\ufffd",
                "audio_ms=10850", "run_ms=2800", "audio_ms=10850\nrun_ms=0",
                "audio_ms=10850\nrun_ms=-5", "audio_ms=10850\nrun_ms=abc",
                "audio_ms=10850\nrun_ms=99999999999999999999", "audio_ms=0\nrun_ms=2800"}) {
            assertNull(String.valueOf(s), ModelInfo.parse(s));
        }
    }

    @Test
    public void readsAndWritesTheFile() throws Exception {
        File dir = Files.createTempDirectory("info").toFile();
        File model = new File(dir, "m-Q4_K_M.gguf");
        File file = ModelInfo.file(model);
        assertEquals(new File(dir, "m-Q4_K_M.gguf.info"), file);
        assertNull(ModelInfo.read(file));

        ModelInfo.parse(FULL).write(file);
        assertEquals(FULL, ModelInfo.read(file).format());

        Files.write(file.toPath(), new byte[] {0, -1, 10, 61, 13, -128});
        assertNull(ModelInfo.read(file));

        // A file larger than any we write is not read.
        byte[] large = new byte[(1 << 20) + 1];
        Arrays.fill(large, (byte) ' ');
        byte[] start = FULL.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(start, 0, large, 0, start.length);
        Files.write(file.toPath(), large);
        assertNull(ModelInfo.read(file));

        assertNull(ModelInfo.read(dir));
        assertNull(ModelInfo.read(null));
    }

    @Test
    public void mergeTakesTheLatestRunAndItsMemory() {
        ModelInfo slow = run(true, 4000, -1, false, 700000, "slow");
        ModelInfo fast = run(true, 2000, -1, false, 600000, "fast");
        ModelInfo merged = ModelInfo.merge(slow, fast);
        assertEquals(2000, merged.runMs);
        assertEquals("fast", merged.text);
        assertEquals(600000, merged.memKb);
        // A slower clean run replaces a faster one.
        merged = ModelInfo.merge(fast, slow);
        assertEquals(4000, merged.runMs);
        assertEquals("slow", merged.text);
        assertEquals(700000, merged.memKb);
    }

    @Test
    public void mergeTakesTheModelDetailsOfTheLatestTest() {
        ModelInfo old = ModelInfo.parse("arch=old\nlanguages=de\naudio_ms=10850\nrun_ms=1000");
        ModelInfo latest = ModelInfo.parse("arch=new\nlanguages=en\naudio_ms=10850\nrun_ms=3000");
        ModelInfo merged = ModelInfo.merge(old, latest);
        assertEquals("new", merged.arch);
        assertEquals(Collections.singletonList("en"), merged.languages);
        assertEquals(3000, merged.runMs);
    }

    @Test
    public void stoppedTestNeverReplacesACompleteResult() {
        ModelInfo complete = run(true, 9000, -1, false, 500000, "done");
        ModelInfo stopped = run(true, 10000, 9000, true, 800000, "part");
        ModelInfo merged = ModelInfo.merge(complete, stopped);
        assertFalse(merged.stopped);
        assertEquals(9000, merged.runMs);
        assertEquals("done", merged.text);
        assertEquals(500000, merged.memKb);
        // A complete result replaces a stopped one.
        merged = ModelInfo.merge(stopped, complete);
        assertFalse(merged.stopped);
        assertEquals("done", merged.text);
    }

    @Test
    public void betweenStoppedTestsTheLatestStays() {
        ModelInfo better = run(true, 10000, 3000, true, 1, "a");
        ModelInfo worse = run(true, 10000, 2000, true, 1, "b");
        assertEquals("b", ModelInfo.merge(better, worse).text);
        assertEquals("a", ModelInfo.merge(worse, better).text);
        ModelInfo batch1 = run(false, 10000, 0, true, 1, "1");
        ModelInfo batch2 = run(false, 10500, 0, true, 1, "2");
        assertEquals("2", ModelInfo.merge(batch1, batch2).text);
    }

    @Test
    public void mergeTakesTheLatestTestOfAudioOfAnotherLength() {
        // A faster result of the earlier, shorter test clip.
        ModelInfo old = run(true, 400, -1, false, 1, "old clip");
        ModelInfo latest = ModelInfo.parse("audio_ms=51500\nrun_ms=1900\ntext=a\tb");
        assertSame(latest, ModelInfo.merge(old, latest));
    }

    @Test
    public void mergeWithoutOneSide() {
        ModelInfo info = ModelInfo.parse(FULL);
        assertSame(info, ModelInfo.merge(null, info));
        assertSame(info, ModelInfo.merge(info, null));
        assertNull(ModelInfo.merge(null, null));
    }

    @Test
    public void english() {
        assertTrue(ModelInfo.parse("audio_ms=1\nrun_ms=1").hasEnglish());
        assertTrue(ModelInfo.parse("languages=de,en\naudio_ms=1\nrun_ms=1").hasEnglish());
        assertTrue(ModelInfo.parse("languages=EN-us\naudio_ms=1\nrun_ms=1").hasEnglish());
        assertFalse(ModelInfo.parse("languages=de,ru\naudio_ms=1\nrun_ms=1").hasEnglish());
        assertFalse(ModelInfo.parse("languages=ena\naudio_ms=1\nrun_ms=1").hasEnglish());
        // As the "No English" warning: the primary subtag of "eng" is not "en".
        assertFalse(ModelInfo.parse("languages=eng\naudio_ms=1\nrun_ms=1").hasEnglish());
        assertTrue(ModelInfo.parse("languages=en_GB\naudio_ms=1\nrun_ms=1").hasEnglish());
    }

    @Test
    public void times() {
        // The 10.85 s clip in 2.17 s.
        assertEquals(5, run(true, 2170, -1, false, 1, "").times(), 1e-9);
        assertEquals(1, run(false, 10850, -1, false, 1, "").times(), 1e-9);
        // Stopped after 10 s with half the clip done.
        assertEquals(0.5425, run(true, 10000, 5425, true, 1, "").times(), 1e-9);
        // Stopped with nothing done, or as a batch run: no speed.
        assertEquals(0, run(true, 10000, 0, true, 1, "").times(), 1e-9);
        assertEquals(0, run(false, 10000, 10850, true, 1, "").times(), 1e-9);
    }

    @Test
    public void scoredAudioRoundTrips() {
        ModelInfo info = run(true, 2800, -1, false, 1, "\tb c\t").scored("en-1", 93.5);
        assertEquals("en-1", info.audio);
        assertEquals(93.5, info.accuracy, 1e-9);
        ModelInfo back = ModelInfo.parse(info.format());
        assertEquals("en-1", back.audio);
        assertEquals(93.5, back.accuracy, 1e-9);
        // The tabs of empty transcripts at the ends stay.
        assertEquals("\tb c\t", back.text);
        // The test clip writes neither key.
        assertFalse(ModelInfo.parse(FULL).format().contains("audio="));
        assertEquals("", ModelInfo.parse(FULL).audio);
        assertEquals(-1, ModelInfo.parse(FULL).accuracy, 1e-9);
    }

    @Test
    public void otherAudioReplacesWhole() {
        ModelInfo clip = run(true, 1000, -1, false, 900, "a");
        ModelInfo mine = run(true, 5000, -1, false, 100, "b").scored("en-1", 80);
        assertSame(mine, ModelInfo.merge(clip, mine));
        assertSame(clip, ModelInfo.merge(mine, clip));
        // The same audio merges, with the accuracy of the kept run.
        ModelInfo faster = run(true, 4000, -1, false, 50, "c").scored("en-1", 70);
        ModelInfo merged = ModelInfo.merge(mine, faster);
        assertEquals(70, merged.accuracy, 1e-9);
        assertEquals(50, merged.memKb);
    }

    @Test
    public void undisturbedRunReplacesADisturbedOne() {
        ModelInfo slowed = run(true, 2000, -1, false, 1, "slowed").disturbed();
        assertTrue(ModelInfo.parse(slowed.format()).disturbed);
        assertFalse(run(true, 2000, -1, false, 1, "x").disturbed);
        // A Re-test that nothing slowed clears it, even when it is slower.
        ModelInfo clean = run(true, 3000, -1, false, 1, "clean");
        assertFalse(ModelInfo.merge(slowed, clean).disturbed);
        assertEquals("clean", ModelInfo.merge(slowed, clean).text);
        // A disturbed Re-test keeps the clean result.
        assertEquals("clean", ModelInfo.merge(clean, slowed).text);
        assertFalse(ModelInfo.merge(clean, slowed).disturbed);
        // The thread count of the native test is read, not kept.
        assertEquals(4, ModelInfo.parse("audio_ms=1\nrun_ms=1\nthreads=4").threads);
    }

    @Test
    public void testedTimeRoundTrips() {
        ModelInfo old = run(true, 2000, -1, false, 1, "x");
        assertEquals(0, old.tested);
        assertFalse(old.format().contains("tested="));
        ModelInfo tested = old.testedAt(1766500000000L);
        assertTrue(tested.format().endsWith("\ntested=1766500000000\n"));
        assertEquals(1766500000000L, ModelInfo.parse(tested.format()).tested);
        assertEquals(1766500000000L, tested.scored("a", 90).disturbed().tested);
        assertEquals(0, ModelInfo.parse(FULL + "tested=bad\n").tested);
        // A Re-test takes its own time, also when it is slower.
        ModelInfo later = run(true, 3000, -1, false, 1, "y").testedAt(1766600000000L);
        assertEquals(1766600000000L, ModelInfo.merge(tested, later).tested);
    }

    @Test
    public void keptResultsByModelHashInFilesDir() {
        File filesDir = new File("files");
        assertEquals(new File(new File(filesDir, "results"), "ab12"),
                ModelInfo.keptFile(filesDir, "ab12"));
    }

    @Test
    public void aKeptResultOfTheTestAudioNowNeedsNoTest() {
        ModelInfo clip = ModelInfo.parse("audio_ms=51500\nrun_ms=1900");
        ModelInfo oldClip = ModelInfo.parse("audio_ms=10850\nrun_ms=1900");
        ModelInfo recording = ModelInfo.parse("audio_ms=9000\nrun_ms=900\naudio=en-1/aa\naccuracy=90");
        assertTrue(ModelInfo.onAudio(clip, ""));
        // A test clip of another length, another recording, or none kept: a test.
        assertFalse(ModelInfo.onAudio(oldClip, ""));
        assertFalse(ModelInfo.onAudio(clip, "en-1/aa"));
        assertTrue(ModelInfo.onAudio(recording, "en-1/aa"));
        assertFalse(ModelInfo.onAudio(recording, "en-1/bb"));
        assertFalse(ModelInfo.onAudio(recording, ""));
        assertFalse(ModelInfo.onAudio(null, ""));
        // A disturbed result is reused too.
        assertTrue(ModelInfo.onAudio(clip.disturbed(), ""));
    }

    /** A native run of the sentences {@code texts} with run times {@code clipMs} ("100,200"). */
    private static ModelInfo partsRun(String clipMs, long memKb, String... texts) {
        long runMs = 0;
        for (String ms : clipMs.split(",")) runMs += Long.parseLong(ms);
        return ModelInfo.parse("arch=a\naudio_ms=" + 1000 * texts.length + "\ndone_ms="
                + 1000 * texts.length + "\nrun_ms=" + runMs + "\nmem_kb=" + memKb
                + "\nstopped=0\ntext=" + String.join("\t", texts) + "\nclip_ms=" + clipMs);
    }

    private static java.util.List<Long> lengths(int n) {
        java.util.List<Long> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) out.add(1000L);
        return out;
    }

    @Test
    public void sumsTheSentencesAndRunsOnlyAChangedOne() {
        java.util.List<String> audios = Arrays.asList("en-1/a", "en-1/b", "en-1/c");
        ModelInfo first = ModelInfo.combine(null,
                partsRun("100,200,300", 500, "one", "two", "three").testedAt(10)
                        .split(audios, lengths(3)), audios, "en-1/abc", "en-1/abc");
        assertEquals("en-1/abc", first.audio);
        assertEquals(600, first.runMs);
        assertEquals(3000, first.audioMs);
        assertEquals("one\ttwo\tthree", first.text);
        // Kept in the file and read back.
        ModelInfo read = ModelInfo.parse(first.format());
        assertEquals(3, read.parts.size());
        assertEquals("two", read.parts.get(1).text);
        assertEquals(600, read.runMs);

        // Sentence b re-recorded: only it is pending.
        java.util.List<String> now = Arrays.asList("en-1/a", "en-1/b2", "en-1/c");
        assertEquals(Collections.singletonList(1), ModelInfo.pending(read, now));
        ModelInfo second = ModelInfo.combine(read,
                partsRun("50", 900, "TWO").testedAt(20).disturbed()
                        .split(Collections.singletonList("en-1/b2"), lengths(1)),
                now, "en-1/ab2c", "en-1/b2");
        assertEquals("en-1/ab2c", second.audio);
        assertEquals(450, second.runMs);
        assertEquals(900, second.memKb);
        assertTrue(second.disturbed);
        assertEquals(20, second.tested);
        assertEquals("one\tTWO\tthree", second.text);
        // The part of the old sentence b went.
        assertEquals(3, second.parts.size());
        // A disturbed part is pending again.
        assertEquals(Collections.singletonList(1), ModelInfo.pending(second, now));
        // Test missing: the sum of other sentences is not on the audio now.
        assertTrue(ModelTest.missing(read, false, "en-1/ab2c"));
        assertFalse(ModelTest.missing(first, false, "en-1/abc"));
    }

    @Test
    public void sumsKeptPartsWithoutARun() {
        java.util.List<String> audios = Arrays.asList("en-1/a", "en-1/b");
        ModelInfo old = ModelInfo.combine(null,
                partsRun("100,200", 500, "one", "two").split(audios, lengths(2)),
                audios, "en-1/ab", "en-1/ab");
        // Sentence b deleted: a still has its part.
        java.util.List<String> now = Collections.singletonList("en-1/a");
        assertTrue(ModelInfo.pending(old, now).isEmpty());
        ModelInfo sum = ModelInfo.combine(old, null, now, "en-1/a!", "en-1/a!");
        assertEquals(100, sum.runMs);
        assertEquals("one", sum.text);
        assertEquals("en-1/a!", sum.audio);
    }

    @Test
    public void aNewRunOfASentenceReplacesItsResult() {
        java.util.List<String> audios = Collections.singletonList("en-1/a");
        ModelInfo old = ModelInfo.combine(null,
                partsRun("100", 500, "one").testedAt(10).split(audios, lengths(1)),
                audios, "x", "x");
        // A slower clean run replaces a faster one.
        ModelInfo slower = ModelInfo.combine(old,
                partsRun("300", 400, "uno").testedAt(20).split(audios, lengths(1)),
                audios, "x", "x");
        assertEquals(300, slower.runMs);
        assertEquals("uno", slower.text);
        assertEquals(400, slower.memKb);
        assertEquals(20, slower.tested);
        // A disturbed run does not replace a clean one.
        ModelInfo slowed = ModelInfo.combine(slower,
                partsRun("50", 900, "eins").testedAt(30).disturbed().split(audios, lengths(1)),
                audios, "x", "x");
        assertEquals(300, slowed.runMs);
        assertEquals("uno", slowed.text);
        assertEquals(400, slowed.memKb);
        assertEquals(20, slowed.tested);
        assertFalse(slowed.disturbed);
        // A clean run replaces a disturbed one.
        ModelInfo disturbed = ModelInfo.combine(null,
                partsRun("50", 900, "eins").disturbed().split(audios, lengths(1)),
                audios, "x", "x");
        ModelInfo clean = ModelInfo.combine(disturbed,
                partsRun("300", 400, "uno").split(audios, lengths(1)), audios, "x", "x");
        assertEquals(300, clean.runMs);
        assertEquals("uno", clean.text);
        assertFalse(clean.disturbed);
    }

    @Test
    public void partsOfAnOldResultOrAStoppedRunAreNone() {
        java.util.List<String> audios = Arrays.asList("en-1/a", "en-1/b");
        // A result of one fingerprint over all sentences: each is pending.
        ModelInfo old = run(false, 2800, -1, false, 1, "one\ttwo").scored("en-1/ab", 90);
        assertEquals(Arrays.asList(0, 1), ModelInfo.pending(old, audios));
        assertTrue(ModelInfo.parse(old.format()).parts.isEmpty());
        // Without a run time per clip a run has no parts; it keeps the audio it ran.
        ModelInfo noParts = ModelInfo.combine(old,
                run(false, 2800, -1, false, 1, "one\ttwo").split(audios, lengths(2)),
                audios, "en-1/ab", "en-1/ab");
        assertTrue(noParts.parts.isEmpty());
        assertEquals("en-1/ab", noParts.audio);
        // The parts stay after a test of the test clip.
        ModelInfo withParts = ModelInfo.combine(null,
                partsRun("100,200", 500, "one", "two").split(audios, lengths(2)),
                audios, "en-1/ab", "en-1/ab");
        ModelInfo clip = run(false, 2800, -1, false, 1, "x");
        assertEquals(2, ModelInfo.merge(withParts, clip).parts.size());
    }
}
