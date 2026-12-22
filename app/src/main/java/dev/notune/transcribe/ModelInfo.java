package dev.notune.transcribe;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The result of a model test, kept in {@code models/<model file>.info}.
 *
 * <p>The native test reports it (the info of onModelTestResult) and the file
 * stores it in the same format: "key=value" lines separated by "\n", in any
 * order. A value runs to the end of its line; values are trimmed. Unknown keys
 * and lines without "=" are ignored.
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
 * text               the transcript, on one line
 * </pre>
 * Numbers are decimal integers; a missing or bad number is 0. Info without
 * audio_ms and run_ms above 0 is no info.
 */
final class ModelInfo {

    /** The info file of model "x.gguf" is "x.gguf.info". */
    static final String SUFFIX = ".info";
    /** Larger files are not ours; a test writes a few hundred bytes. */
    private static final long MAX_FILE = 1 << 20;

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
    }

    /** The model details of {@code model}, the run of {@code run} and {@code memKb}. */
    private ModelInfo(ModelInfo model, ModelInfo run, long memKb) {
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
    }

    /** The info in {@code s}, or null when there is none. */
    static ModelInfo parse(String s) {
        if (s == null) return null;
        Map<String, String> m = new HashMap<>();
        for (String line : s.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) m.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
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
     * The info to keep after a new test: the model details of {@code latest},
     * the faster of the two runs and the higher memory. A complete run beats a
     * stopped one, so a stopped test never replaces a complete result.
     */
    static ModelInfo merge(ModelInfo old, ModelInfo latest) {
        if (old == null) return latest;
        if (latest == null) return old;
        ModelInfo run = old.fasterThan(latest) ? old : latest;
        return new ModelInfo(latest, run, Math.max(old.memKb, latest.memKb));
    }

    private boolean fasterThan(ModelInfo other) {
        if (stopped != other.stopped) return other.stopped;
        return stopped ? speedSoFar() > other.speedSoFar() : runMs < other.runMs;
    }

    /** Audio processed per ms of run time in a stopped run; 0 when not measured (batch model). */
    private double speedSoFar() {
        return streaming ? (double) doneMs / runMs : 0;
    }

    /** Whether the model lists English among its languages, or lists none. */
    boolean hasEnglish() {
        if (languages.isEmpty()) return true;
        for (String code : languages) {
            String c = code.toLowerCase(Locale.ROOT);
            if (c.equals("en") || c.equals("eng") || c.startsWith("en-") || c.startsWith("en_")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Words per second of run time, rounded, for a clip of {@code words}
     * words. A stopped run counts the words of the audio it processed; -1 when
     * it measured no speed (batch model) or less than 0.5 words per second.
     */
    long wordsPerSecond(int words) {
        if (!stopped) return Math.round(words * 1000.0 / runMs);
        long n = Math.round(words * 1000.0 * speedSoFar() / audioMs);
        return n > 0 ? n : -1;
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
