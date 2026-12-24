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
 * part               the result of one recorded sentence ({@link Part}); one line each
 * </pre>
 * The test clip writes neither audio nor accuracy; its accuracy is scored
 * from the text when shown. The native test also reports threads, the
 * number of its threads, and clip_ms, the run time in ms of each clip,
 * comma-separated, which the file does not keep. The result of My
 * recording is the sum of its parts ({@link #combine}).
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
    /** The run time in ms of each clip, as the native test reports it; empty when not known. */
    final List<Long> clipMs;
    /** The kept results of the recorded sentences. */
    final List<Part> parts;

    private ModelInfo(Map<String, String> m, List<Part> parts) {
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
        List<Long> ms = new ArrayList<>();
        for (String part : list(m.get("clip_ms"))) ms.add(number(part));
        clipMs = Collections.unmodifiableList(ms);
        this.parts = Collections.unmodifiableList(parts);
    }

    /** The model details of {@code model}, the run of {@code run} and the rest as given. */
    private ModelInfo(ModelInfo model, ModelInfo run, long memKb, String audio,
            double accuracy, boolean disturbed, long tested, List<Part> parts) {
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
        clipMs = run.clipMs;
        this.parts = Collections.unmodifiableList(parts);
    }

    /** The model details of {@code model} and the sum of {@code parts} on {@code audio}. */
    private ModelInfo(ModelInfo model, String audio, List<Part> parts) {
        arch = model.arch;
        variant = model.variant;
        streaming = model.streaming;
        langDetect = model.langDetect;
        translate = model.translate;
        languages = model.languages;
        translateTargets = model.translateTargets;
        long audioMs = 0;
        long runMs = 0;
        long memKb = 0;
        boolean disturbed = false;
        long tested = 0;
        List<String> texts = new ArrayList<>();
        for (Part p : parts) {
            audioMs += p.audioMs;
            runMs += p.runMs;
            memKb = Math.max(memKb, p.memKb);
            disturbed |= p.disturbed;
            tested = Math.max(tested, p.tested);
            texts.add(p.text);
        }
        this.audioMs = audioMs;
        doneMs = audioMs;
        this.runMs = runMs;
        this.memKb = memKb;
        stopped = false;
        text = String.join("\t", texts);
        this.audio = audio;
        accuracy = -1;
        this.disturbed = disturbed;
        threads = model.threads;
        this.tested = tested;
        clipMs = Collections.emptyList();
        this.parts = Collections.unmodifiableList(parts);
    }

    /** This info measured on test audio {@code audio} with {@code accuracy}. */
    ModelInfo scored(String audio, double accuracy) {
        return new ModelInfo(this, this, memKb, audio, accuracy, disturbed, tested, parts);
    }

    /** This info of a run that something slowed. */
    ModelInfo disturbed() {
        return new ModelInfo(this, this, memKb, audio, accuracy, true, tested, parts);
    }

    /** This info of a test that ran at {@code ms}, in epoch ms. */
    ModelInfo testedAt(long ms) {
        return new ModelInfo(this, this, memKb, audio, accuracy, disturbed, ms, parts);
    }

    /**
     * This run of the recorded sentences of fingerprints {@code audios}
     * (Recording.fingerprint of each alone) and lengths {@code audioMs}, with a
     * part for each: its transcript and run time, and the RAM, disturbed and
     * test time of this run. A stopped run, or one without a run time per
     * clip, gets no parts.
     */
    ModelInfo split(List<String> audios, List<Long> audioMs) {
        List<Part> out = new ArrayList<>();
        if (!stopped && clipMs.size() == audios.size()) {
            String[] texts = text.split("\t", -1);
            for (int i = 0; i < audios.size(); i++) {
                out.add(new Part(audios.get(i), audioMs.get(i), clipMs.get(i), memKb, disturbed,
                        tested, i < texts.length ? texts[i] : ""));
            }
        }
        return new ModelInfo(this, this, memKb, audio, accuracy, disturbed, tested, out);
    }

    /**
     * The indices of the sentences of fingerprints {@code audios} without a
     * clean part in {@code info}: none, or one that something slowed.
     */
    static List<Integer> pending(ModelInfo info, List<String> audios) {
        Map<String, Part> have = new HashMap<>();
        if (info != null) {
            for (Part p : info.parts) have.put(p.audio, p);
        }
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < audios.size(); i++) {
            Part p = have.get(audios.get(i));
            if (p == null || p.disturbed) out.add(i);
        }
        return out;
    }

    /**
     * The info to keep after a test of recorded sentences: the parts of
     * {@code old} and of the run {@code latest} (null: none) of the
     * sentences of fingerprints {@code audios}, in that order; a part of a
     * sentence in both is the better run ({@link Part#beats}) with the
     * higher RAM. With a part for each sentence: the sum of the parts on the
     * recording {@code audio} (model details of latest, else of old). Else
     * latest on {@code ranAudio}, the audio of its run, or null without
     * latest. Parts of other sentences go.
     */
    static ModelInfo combine(ModelInfo old, ModelInfo latest, List<String> audios, String audio,
            String ranAudio) {
        Map<String, Part> have = new HashMap<>();
        if (old != null) {
            for (Part p : old.parts) have.put(p.audio, p);
        }
        if (latest != null) {
            for (Part p : latest.parts) {
                Part q = have.get(p.audio);
                have.put(p.audio, q == null ? p : (p.beats(q) ? p : q).withMemKb(
                        Math.max(p.memKb, q.memKb)));
            }
        }
        List<Part> parts = new ArrayList<>();
        boolean complete = true;
        for (String a : audios) {
            Part p = have.get(a);
            if (p != null) {
                parts.add(p);
            } else {
                complete = false;
            }
        }
        ModelInfo model = latest != null ? latest : old;
        if (model == null) return null;
        if (complete && !parts.isEmpty()) return new ModelInfo(model, audio, parts);
        if (latest == null) return null;
        return new ModelInfo(latest, latest, latest.memKb, ranAudio, latest.accuracy,
                latest.disturbed, latest.tested, parts);
    }

    /** The info in {@code s}, or null when there is none. */
    static ModelInfo parse(String s) {
        if (s == null) return null;
        Map<String, String> m = new HashMap<>();
        List<Part> parts = new ArrayList<>();
        for (String line : s.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1);
            if (key.equals("part")) {
                Part p = Part.parse(value);
                if (p != null) parts.add(p);
                continue;
            }
            // The tabs between the transcripts of several clips stay, also at the ends.
            m.put(key, key.equals("text") ? END_SPACES.matcher(value).replaceAll("") : value.trim());
        }
        ModelInfo info = new ModelInfo(m, parts);
        return info.audioMs > 0 && info.runMs > 0 ? info : null;
    }

    /** The text that {@link #parse} reads back. */
    String format() {
        StringBuilder lines = new StringBuilder();
        for (Part p : parts) lines.append("part=").append(p.format()).append('\n');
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
                + "\n" + lines;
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
     * whole. The parts of latest stay, else those of old.
     */
    static ModelInfo merge(ModelInfo old, ModelInfo latest) {
        if (old == null) return latest;
        if (latest == null) return old;
        List<Part> parts = latest.parts.isEmpty() && !old.parts.isEmpty()
                ? old.parts : latest.parts;
        if (!old.audio.equals(latest.audio) || old.audioMs != latest.audioMs) {
            return parts == latest.parts ? latest : new ModelInfo(latest, latest, latest.memKb,
                    latest.audio, latest.accuracy, latest.disturbed, latest.tested, parts);
        }
        ModelInfo run = old.fasterThan(latest) ? old : latest;
        return new ModelInfo(latest, run, Math.max(old.memKb, latest.memKb), run.audio,
                run.accuracy, run.disturbed, latest.tested, parts);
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

    /**
     * The result of one recorded sentence, as a "part" line holds it:
     * fingerprint (Recording.fingerprint of the sentence alone), audio_ms,
     * run_ms, mem_kb (the peak of its run), disturbed (1 or 0), tested and
     * the transcript, separated by tabs.
     */
    static final class Part {
        final String audio;
        final long audioMs;
        final long runMs;
        final long memKb;
        final boolean disturbed;
        final long tested;
        final String text;

        Part(String audio, long audioMs, long runMs, long memKb, boolean disturbed, long tested,
                String text) {
            this.audio = audio;
            this.audioMs = audioMs;
            this.runMs = runMs;
            this.memKb = memKb;
            this.disturbed = disturbed;
            this.tested = tested;
            this.text = text;
        }

        Part withMemKb(long kb) {
            return new Part(audio, audioMs, runMs, kb, disturbed, tested, text);
        }

        /** Whether this run beats {@code other}: one that nothing slowed, then the faster. */
        boolean beats(Part other) {
            if (disturbed != other.disturbed) return other.disturbed;
            return runMs < other.runMs;
        }

        String format() {
            return audio + "\t" + audioMs + "\t" + runMs + "\t" + memKb + "\t" + flag(disturbed)
                    + "\t" + tested + "\t" + text;
        }

        /** The part of a line, or null when it is no part. */
        static Part parse(String s) {
            String[] f = s.split("\t", 7);
            if (f.length < 6 || f[0].trim().isEmpty()) return null;
            Part p = new Part(f[0].trim(), number(f[1].trim()), number(f[2].trim()),
                    number(f[3].trim()), "1".equals(f[4].trim()), number(f[5].trim()),
                    f.length > 6 ? END_SPACES.matcher(f[6]).replaceAll("") : "");
            return p.audioMs > 0 && p.runMs > 0 ? p : null;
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
