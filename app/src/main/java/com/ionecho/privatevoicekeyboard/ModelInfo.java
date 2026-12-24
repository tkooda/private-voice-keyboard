package com.ionecho.privatevoicekeyboard;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.Map;

/**
 * The result of a model test, kept in {@code models/<model file>.info}.
 *
 * <p>The native test reports it (the info of onModelTestResult) and the file
 * stores it in the same format: "key=value" lines separated by "\n", in any
 * order. A value runs to the end of its line; values are trimmed (text of
 * spaces only). Unknown keys and lines without "=" are ignored.
 * <pre>
 * arch               model architecture, as the engine names it
 * variant            model variant, as the engine names it
 * streaming          1 when the model shows text while it listens, else 0
 * lang_detect        1 when it can detect the spoken language, else 0
 * translate          1 when it can translate, else 0
 * languages          spoken language codes, comma-separated ("en,de"); empty = not reported
 * translate_targets  translation target language codes, comma-separated
 * audio_ms           length of the test clip in ms
 * done_ms            audio processed in ms (0 when not known)
 * run_ms             time of the run in ms, without loading the model
 * mem_kb             peak VmRSS during the test minus VmRSS before the load, in kB
 * stopped            1 when the test was stopped early, else 0
 * text               the transcript, on one line; the transcripts of several
 *                    clips separated by tabs
 * audio              the test audio when not the test clip: Recording.fingerprint
 * accuracy           the accuracy in percent on that audio (-1: none)
 * disturbed          1 when something slowed the run (ModelJobs); left out else
 * tested             when the test ran, in epoch ms (ModelJobs); left out when not known
 * </pre>
 * The test clip writes neither audio nor accuracy; its accuracy is scored
 * from the text when shown. The native test also reports threads, the
 * number of its threads, which the file does not keep.
 * Numbers are decimal integers; a missing or bad number is 0. Info without
 * audio_ms and run_ms above 0 is no info.
 */
final class ModelInfo {

    /** The info file of model "x.gguf" is "x.gguf.info". */
    static final String SUFFIX = ".info";
    /** Larger files are not ours; a test writes a few hundred bytes. */
    private static final long MAX_FILE = 1 << 20;
    /** The spaces at the ends of the text; compiled once, as each card reads its info. */
    private static final Pattern END_SPACES = Pattern.compile("^ +| +$");

    final String arch;
    final String variant;
    final boolean streaming;
    final boolean langDetect;
    final boolean translate;
    final List<String> languages;
    final List<String> translateTargets;
    final long audioMs;
    final long doneMs;
    final long runMs;
    final long memKb;
    final boolean stopped;
    final String text;
    /** The test audio; empty for the test clip. */
    final String audio;
    /** The accuracy in percent on {@link #audio}; -1 when not stored. */
    final double accuracy;
    /** Whether something slowed the run: its speed is not the speed of the model. */
    final boolean disturbed;
    /** The number of threads of the run, as the native test reports it; 0 when not known. */
    final long threads;
    /** When the test ran, in epoch ms; 0 when not stored. */
    final long tested;

    private ModelInfo(Map<String, String> m) {
        arch = m.getOrDefault("arch", "");
        variant = m.getOrDefault("variant", "");
        streaming = "1".equals(m.get("streaming"));
        langDetect = "1".equals(m.get("lang_detect"));
        translate = "1".equals(m.get("translate"));
        languages = list(m.get("languages"));
        translateTargets = list(m.get("translate_targets"));
        audioMs = number(m.get("audio_ms"));
        doneMs = number(m.get("done_ms"));
        runMs = number(m.get("run_ms"));
        memKb = number(m.get("mem_kb"));
        stopped = "1".equals(m.get("stopped"));
        text = m.getOrDefault("text", "");
        audio = m.getOrDefault("audio", "");
        accuracy = decimal(m.get("accuracy"));
        disturbed = "1".equals(m.get("disturbed"));
        threads = number(m.get("threads"));
        tested = number(m.get("tested"));
    }

    /** The model details of {@code model}, the run of {@code run} and {@code memKb}. */
    private ModelInfo(ModelInfo model, ModelInfo run, long memKb) {
        this(model, run, memKb, run.audio, run.accuracy, run.disturbed, model.tested);
    }

    private ModelInfo(ModelInfo model, ModelInfo run, long memKb, String audio,
            double accuracy, boolean disturbed, long tested) {
        arch = model.arch;
        variant = model.variant;
        streaming = model.streaming;
        langDetect = model.langDetect;
        translate = model.translate;
        languages = model.languages;
        translateTargets = model.translateTargets;
        audioMs = run.audioMs;
        doneMs = run.doneMs;
        runMs = run.runMs;
        stopped = run.stopped;
        text = run.text;
        this.memKb = memKb;
        this.audio = audio;
        this.accuracy = accuracy;
        this.disturbed = disturbed;
        threads = run.threads;
        this.tested = tested;
    }

    /** This info measured on test audio {@code audio} with {@code accuracy}. */
    ModelInfo scored(String audio, double accuracy) {
        return new ModelInfo(this, this, memKb, audio, accuracy, disturbed, tested);
    }

    /** This info of a run that something slowed. */
    ModelInfo disturbed() {
        return new ModelInfo(this, this, memKb, audio, accuracy, true, tested);
    }

    /** This info of a test that ran at {@code ms}, in epoch ms. */
    ModelInfo testedAt(long ms) {
        return new ModelInfo(this, this, memKb, audio, accuracy, disturbed, ms);
    }

    /** The info in {@code s}, or null when there is none. */
    static ModelInfo parse(String s) {
        if (s == null) return null;
        Map<String, String> m = new HashMap<>();
        for (String line : s.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1);
            // The tabs between the transcripts of several clips stay, also at the ends.
            m.put(key, key.equals("text") ? END_SPACES.matcher(value).replaceAll("") : value.trim());
        }
        ModelInfo info = new ModelInfo(m);
        return info.audioMs > 0 && info.runMs > 0 ? info : null;
    }

    /** The text that {@link #parse} reads back. */
    String format() {
        return "arch=" + arch
                + "\nvariant=" + variant
                + "\nstreaming=" + flag(streaming)
                + "\nlang_detect=" + flag(langDetect)
                + "\ntranslate=" + flag(translate)
                + "\nlanguages=" + String.join(",", languages)
                + "\ntranslate_targets=" + String.join(",", translateTargets)
                + "\naudio_ms=" + audioMs
                + "\ndone_ms=" + doneMs
                + "\nrun_ms=" + runMs
                + "\nmem_kb=" + memKb
                + "\nstopped=" + flag(stopped)
                + "\ntext=" + text
                + (audio.isEmpty() ? "" : "\naudio=" + audio + "\naccuracy=" + accuracy)
                + (disturbed ? "\ndisturbed=1" : "")
                + (tested > 0 ? "\ntested=" + tested : "")
                + "\n";
    }

    /** The info file of a model file. */
    static File file(File model) {
        return new File(model.getParentFile(), model.getName() + SUFFIX);
    }

    /** The info in a file, or null when it is missing, too large or has none. */
    static ModelInfo read(File file) {
        if (file == null || file.length() > MAX_FILE) return null;
        return parse(TextRules.readFile(file));
    }

    void write(File file) {
        TextRules.writeFile(file, format());
    }

    /**
     * The kept result of the model file of SHA-256 {@code hash} (hex):
     * "results/<hash>" in {@code filesDir}, a copy of its info file. It stays
     * when the model goes, for an import of the same file later.
     */
    static File keptFile(File filesDir, String hash) {
        return new File(new File(filesDir, "results"), hash);
    }

    /**
     * Whether a kept result was measured on the test audio {@code audio} now
     * (Recording.testAudio), so an import of its model needs no test: the
     * same recording, or the test clip of the length now.
     */
    static boolean onAudio(ModelInfo kept, String audio) {
        return kept != null && kept.audio.equals(audio)
                && (!audio.isEmpty() || kept.audioMs == ModelTest.TEST_CLIP_MS);
    }

    /**
     * The info to keep after a new test: the model details and test time of {@code latest},
     * the faster of the two runs and the higher memory. A complete run beats a
     * stopped one, so a stopped test never replaces a complete result; then
     * a run that nothing slowed beats a disturbed one. A test
     * of other audio, or of audio of another length, replaces the old result
     * whole.
     */
    static ModelInfo merge(ModelInfo old, ModelInfo latest) {
        if (old == null) return latest;
        if (latest == null) return old;
        if (!old.audio.equals(latest.audio) || old.audioMs != latest.audioMs) return latest;
        ModelInfo run = old.fasterThan(latest) ? old : latest;
        return new ModelInfo(latest, run, Math.max(old.memKb, latest.memKb));
    }

    private boolean fasterThan(ModelInfo other) {
        if (stopped != other.stopped) return other.stopped;
        if (disturbed != other.disturbed) return other.disturbed;
        return stopped ? speedSoFar() > other.speedSoFar() : runMs < other.runMs;
    }

    /** Audio processed per ms of run time in a stopped run; 0 when not measured (batch model). */
    private double speedSoFar() {
        return streaming ? (double) doneMs / runMs : 0;
    }

    /**
     * Whether the model lists English among its languages, or lists none,
     * matched as for the "No English" warning of its Languages line.
     */
    boolean hasEnglish() {
        return !Languages.missing(languages, Languages.ENGLISH);
    }

    /**
     * Audio time per run time: 3.6 when the run took 1/3.6 of the clip
     * length. A stopped run counts the audio it processed; 0 when it
     * measured none (batch model).
     */
    double times() {
        return stopped ? speedSoFar() : (double) audioMs / runMs;
    }

    private static String flag(boolean b) {
        return b ? "1" : "0";
    }

    private static long number(String s) {
        try {
            return Math.max(0, Long.parseLong(s));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static double decimal(String s) {
        try {
            return s != null ? Double.parseDouble(s) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static List<String> list(String s) {
        List<String> out = new ArrayList<>();
        if (s != null) {
            for (String part : s.split(",")) {
                if (!part.trim().isEmpty()) out.add(part.trim());
            }
        }
        return Collections.unmodifiableList(out);
    }
}
