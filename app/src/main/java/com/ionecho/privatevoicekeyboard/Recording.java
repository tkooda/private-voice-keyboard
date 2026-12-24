package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The user's own recording of the test script (R.array.recording_script),
 * the "My recording" test audio: one 16 kHz mono 16-bit PCM WAV per sentence,
 * s1.wav to s9.wav in filesDir/recording (the English script) or
 * filesDir/recording-ID (the script ID, "de-1"). Each language of
 * {@link #LANGUAGES} has its own script and id (R.string.recording_script_id);
 * the script is of the Spoken language, else (Auto or a language without a
 * script) of the app language. Sentences are numbered from 0 in this class.
 */
final class Recording {

    /** The id of the English script, the one in {@link #DIR}. */
    static final String ENGLISH_SCRIPT = "en-1";
    /** The languages with a script (values-XX/recording_script.xml). */
    static final List<String> LANGUAGES = Arrays.asList("en", "de", "es", "fr", "it", "pt", "ru");
    /** The directory in filesDir. */
    static final String DIR = "recording";
    /** The setting file of the test audio; {@link #MINE} selects the recording. */
    static final String SOURCE_FILE = "test_audio";
    static final String MINE = "recording";
    /** The sample rate of the files. */
    static final int RATE = 16000;
    private static final int HEADER = 44;

    private Recording() {}

    /** The sentences of the script. */
    static String[] sentences(Context ctx) {
        return resources(ctx, scriptLanguage(ctx)).getStringArray(R.array.recording_script);
    }

    /**
     * The id of the script ("de-1"): the start of the {@link #fingerprint}
     * of a recording.
     */
    static String scriptId(Context ctx) {
        return resources(ctx, scriptLanguage(ctx)).getString(R.string.recording_script_id);
    }

    /** The sentences of the script of {@code id}, a script id or a fingerprint. */
    static String[] sentences(Context ctx, String id) {
        return resources(ctx, language(id)).getStringArray(R.array.recording_script);
    }

    /**
     * The language of a script id or a fingerprint: "de" for "de-1/9f0c...";
     * English for none ("", the test clip).
     */
    static String language(String id) {
        int dash = id.indexOf('-');
        return dash > 0 ? id.substring(0, dash) : Languages.ENGLISH;
    }

    /**
     * The language of the script: the Spoken language when it has one, else
     * "" for the app language.
     */
    private static String scriptLanguage(Context ctx) {
        String spoken = Languages.primary(
                ModelStore.readConfig(ctx, SettingsActivity.LANGUAGE_FILE));
        return LANGUAGES.contains(spoken) ? spoken : "";
    }

    /** The resources with the script of {@code language}; "" for the app language. */
    private static Resources resources(Context ctx, String language) {
        Resources res = ctx.getResources();
        if (language.isEmpty()
                || language.equals(language(res.getString(R.string.recording_script_id)))) {
            return res;
        }
        Configuration config = new Configuration(res.getConfiguration());
        config.setLocale(Locale.forLanguageTag(language));
        return ctx.createConfigurationContext(config).getResources();
    }

    /** Whether "My recording" is the test audio. */
    static boolean selected(Context ctx) {
        return MINE.equals(ModelStore.readConfig(ctx, SOURCE_FILE));
    }

    /** The directory of the recording of the script. */
    static File dir(Context ctx) {
        String id = scriptId(ctx);
        return new File(ctx.getFilesDir(), ENGLISH_SCRIPT.equals(id) ? DIR : DIR + "-" + id);
    }

    /** The file of sentence {@code i}. */
    static File file(Context ctx, int i) {
        return new File(dir(ctx), fileName(i));
    }

    /** "s1.wav" for sentence 0. */
    static String fileName(int i) {
        return "s" + (i + 1) + ".wav";
    }

    /** Whether sentence {@code i} has audio. */
    static boolean has(Context ctx, int i) {
        return file(ctx, i).length() > HEADER;
    }

    /** The number of recorded sentences. */
    static int recordedCount(Context ctx) {
        return clips(ctx).size();
    }

    /** Deletes the audio of sentence {@code i}. */
    static void delete(Context ctx, int i) {
        file(ctx, i).delete();
    }

    /** Deletes the audio of all sentences. */
    static void deleteAll(Context ctx) {
        int n = sentences(ctx).length;
        for (int i = 0; i < n; i++) delete(ctx, i);
    }

    /** Which sentences have audio. */
    static boolean[] recorded(Context ctx) {
        boolean[] has = new boolean[sentences(ctx).length];
        for (int i = 0; i < has.length; i++) has[i] = has(ctx, i);
        return has;
    }

    /** The first sentence without audio, or -1 when all have audio. */
    static int firstMissing(boolean[] has) {
        return nextMissing(has, -1);
    }

    /**
     * The sentence the recorder goes to after sentence {@code i}: the next
     * one without audio, from the start again after the last; -1 when all
     * have audio (the review).
     */
    static int nextMissing(boolean[] has, int i) {
        for (int k = 1; k <= has.length; k++) {
            int j = (i + k + has.length) % has.length;
            if (!has[j]) return j;
        }
        return -1;
    }

    /**
     * The level of {@code len} bytes of 16-bit little-endian PCM on the scale
     * of the engine level (rms * 6, at most 1), for {@link MicLevelView}.
     */
    static float level(byte[] pcm, int len) {
        int n = len / 2;
        if (n == 0) return 0f;
        double sum = 0;
        for (int i = 0; i < n; i++) {
            float s = (short) ((pcm[2 * i] & 0xff) | (pcm[2 * i + 1] << 8)) / 32768f;
            sum += s * s;
        }
        return (float) Math.min(1.0, Math.sqrt(sum / n) * 6);
    }

    /** The recorded sentences in order, each a {reference text, file}. */
    static List<Clip> clips(Context ctx) {
        String[] script = sentences(ctx);
        List<Clip> clips = new ArrayList<>();
        for (int i = 0; i < script.length; i++) {
            if (has(ctx, i)) clips.add(new Clip(script[i], file(ctx, i)));
        }
        return clips;
    }

    /** The length in ms of the audio of {@code clips}, from the file sizes. */
    static long audioMs(List<Clip> clips) {
        long bytes = 0;
        for (Clip c : clips) bytes += Math.max(0, c.file.length() - HEADER);
        return bytes * 1000 / (2 * RATE);
    }

    /** A recorded sentence: its script text and its audio file. */
    static final class Clip {
        final String reference;
        final File file;

        Clip(String reference, File file) {
            this.reference = reference;
            this.file = file;
        }
    }

    /**
     * The test audio a test uses now, as a test result keeps it: "" for the
     * test clip, else the {@link #fingerprint} of the recorded sentences.
     */
    static String testAudio(Context ctx) {
        return fingerprint(scriptId(ctx), selected(ctx) ? clips(ctx) : new ArrayList<>());
    }

    /**
     * The fingerprint of the recorded sentences {@code clips} of the script
     * {@code script}: their file names, sizes and times
     * ({@link #fingerprint(String, String)}); "" for none.
     */
    static String fingerprint(String script, List<Clip> clips) {
        if (clips.isEmpty()) return "";
        StringBuilder parts = new StringBuilder();
        for (Clip c : clips) {
            parts.append(c.file.getName()).append(':').append(c.file.length()).append(':')
                    .append(c.file.lastModified()).append(';');
        }
        return fingerprint(script, parts.toString());
    }

    /** The script id {@code script}, "/" and the 64-bit FNV-1a hash of {@code parts} in hex: "en-1/9f0c...". */
    static String fingerprint(String script, String parts) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : parts.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xff;
            hash *= 0x100000001b3L;
        }
        return script + "/" + Long.toHexString(hash);
    }

    /** Writes 16 kHz mono 16-bit {@code pcm} (little-endian) as a WAV file. */
    static void write(File file, byte[] pcm) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(header(pcm.length));
            out.write(pcm);
            out.getFD().sync();
        }
    }

    /** The 44-byte header of a WAV file with {@code dataBytes} of 16 kHz mono 16-bit PCM. */
    static byte[] header(int dataBytes) {
        byte[] h = new byte[HEADER];
        ascii(h, 0, "RIFF");
        int32(h, 4, 36 + dataBytes);
        ascii(h, 8, "WAVE");
        ascii(h, 12, "fmt ");
        int32(h, 16, 16);
        int16(h, 20, 1); // PCM
        int16(h, 22, 1); // mono
        int32(h, 24, RATE);
        int32(h, 28, RATE * 2);
        int16(h, 32, 2);
        int16(h, 34, 16);
        ascii(h, 36, "data");
        int32(h, 40, dataBytes);
        return h;
    }

    /** The samples of a WAV file (16 kHz mono 16-bit PCM). */
    static float[] read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return samples(readAll(in), file.getName());
        }
    }

    /** The PCM bytes of the "data" chunk of a WAV file. */
    static byte[] pcm(File file) throws IOException {
        byte[] bytes;
        try (InputStream in = new FileInputStream(file)) {
            bytes = readAll(in);
        }
        int[] data = chunk(bytes, "data");
        if (data == null) throw new IOException("no data chunk in " + file.getName());
        return Arrays.copyOfRange(bytes, data[0], data[0] + data[1]);
    }

    /** All bytes of a stream. */
    static byte[] readAll(InputStream in) throws IOException {
        return readAll(in, Integer.MAX_VALUE);
    }

    /** All bytes of a stream, an IOException past {@code max} bytes. */
    static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int read;
        while ((read = in.read(buf)) != -1) {
            if (out.size() + read > max) throw new IOException("over " + max + " bytes");
            out.write(buf, 0, read);
        }
        return out.toByteArray();
    }

    /**
     * The float samples of the "data" chunk of a 16-bit PCM WAV; the chunk is
     * found, not assumed after a 44-byte header. Only handles the format of
     * the test audio; no general WAV support.
     */
    static float[] samples(byte[] bytes, String name) throws IOException {
        int[] data = chunk(bytes, "data");
        if (data == null) throw new IOException("no data chunk in " + name);
        return samples(bytes, data[0], data[1] / 2);
    }

    /** The float samples of {@code count} 16-bit PCM samples from {@code start}. */
    static float[] samples(byte[] bytes, int start, int count) {
        float[] samples = new float[count];
        for (int i = 0; i < count; i++) {
            int lo = bytes[start + 2 * i] & 0xff;
            int hi = bytes[start + 2 * i + 1];
            samples[i] = ((hi << 8) | lo) / 32768.0f;
        }
        return samples;
    }

    // --- Export and import --------------------------------------------------

    /** The silence between the sentences of an export, in samples (0.5 s). */
    static final int GAP = RATE / 2;
    /** The largest file Import reads. */
    static final int MAX_IMPORT = 64 << 20;
    /** The id of the chunk with the script id and the sentence offsets. */
    private static final String INFO_CHUNK = "pvkr";

    /** "my-recording-en-1.wav" for the script "en-1". */
    static String exportName(String script) {
        return "my-recording-" + script + ".wav";
    }

    /** The PCM bytes of all sentences, in order. */
    static List<byte[]> pcmAll(Context ctx) throws IOException {
        List<byte[]> pcm = new ArrayList<>();
        int n = sentences(ctx).length;
        for (int i = 0; i < n; i++) pcm.add(pcm(file(ctx, i)));
        return pcm;
    }

    /** Replaces the audio of the sentences with {@code pcm}. */
    static void writeAll(Context ctx, List<byte[]> pcm) throws IOException {
        for (int i = 0; i < pcm.size(); i++) write(file(ctx, i), pcm.get(i));
    }

    /**
     * One WAV file of the sentences {@code pcm} (16 kHz mono 16-bit), in
     * order with {@link #GAP} of silence between: a "cue " chunk with a cue
     * point at the start of each sentence, a "LIST" "adtl" chunk with a
     * "labl" of the sentence number for each cue, and a "pvkr" chunk of
     * ASCII key=value lines: script (the id {@code script}), lang, count,
     * and sN.start and sN.length of each sentence in samples.
     */
    static byte[] exportWav(String script, List<byte[]> pcm) {
        int n = pcm.size();
        int[] start = new int[n];
        int[] length = new int[n];
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        for (int i = 0; i < n; i++) {
            if (i > 0) data.write(new byte[GAP * 2], 0, GAP * 2);
            start[i] = data.size() / 2;
            length[i] = pcm.get(i).length / 2;
            data.write(pcm.get(i), 0, length[i] * 2);
        }

        byte[] fmt = new byte[16];
        System.arraycopy(header(0), 20, fmt, 0, 16);

        byte[] cue = new byte[4 + 24 * n];
        int32(cue, 0, n);
        ByteArrayOutputStream adtl = new ByteArrayOutputStream();
        adtl.write('a');
        adtl.write('d');
        adtl.write('t');
        adtl.write('l');
        StringBuilder info = new StringBuilder();
        info.append("script=").append(script).append('\n')
                .append("lang=").append(language(script)).append('\n')
                .append("count=").append(n).append('\n');
        for (int i = 0; i < n; i++) {
            int at = 4 + 24 * i;
            int32(cue, at, i + 1); // id
            int32(cue, at + 4, start[i]); // position
            ascii(cue, at + 8, "data");
            int32(cue, at + 20, start[i]); // sample offset
            String number = String.valueOf(i + 1);
            byte[] labl = new byte[4 + number.length() + 1];
            int32(labl, 0, i + 1);
            ascii(labl, 4, number);
            writeChunk(adtl, "labl", labl);
            info.append('s').append(i + 1).append(".start=").append(start[i]).append('\n')
                    .append('s').append(i + 1).append(".length=").append(length[i]).append('\n');
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeChunk(out, "fmt ", fmt);
        writeChunk(out, "data", data.toByteArray());
        writeChunk(out, "cue ", cue);
        writeChunk(out, "LIST", adtl.toByteArray());
        writeChunk(out, INFO_CHUNK, info.toString().getBytes(StandardCharsets.US_ASCII));
        byte[] body = out.toByteArray();
        byte[] wav = new byte[12 + body.length];
        ascii(wav, 0, "RIFF");
        int32(wav, 4, 4 + body.length);
        ascii(wav, 8, "WAVE");
        System.arraycopy(body, 0, wav, 12, body.length);
        return wav;
    }

    /** Why a file cannot be imported: {@link #message} is the toast. */
    static final class BadFile extends Exception {
        final int message;

        BadFile(int message) {
            super("bad file");
            this.message = message;
        }
    }

    /**
     * The sentences of a file of {@link #exportWav}, checked to be of the
     * script {@code script} with {@code count} sentences, 16 kHz mono 16-bit;
     * a file of another script is refused. The offsets
     * come from the "pvkr" chunk, else from the cue points (each sentence
     * then ends {@link #GAP} before the next cue, the last at the end).
     */
    static List<byte[]> importWav(byte[] bytes, String script, int count) throws BadFile {
        if (bytes.length < 12 || !isAscii(bytes, 0, "RIFF") || !isAscii(bytes, 8, "WAVE")) {
            throw new BadFile(R.string.recording_import_not_mine);
        }
        int[] fmt = chunk(bytes, "fmt ");
        int[] data = chunk(bytes, "data");
        if (fmt == null || fmt[1] < 16 || data == null) {
            throw new BadFile(R.string.recording_import_not_mine);
        }
        int f = fmt[0];
        if (int16(bytes, f) != 1 || int16(bytes, f + 2) != 1 || int32(bytes, f + 4) != RATE
                || int16(bytes, f + 14) != 16) {
            throw new BadFile(R.string.recording_import_format);
        }
        int samples = data[1] / 2;
        int[] start = new int[count];
        int[] length = new int[count];
        int[] info = chunk(bytes, INFO_CHUNK);
        int[] cue = chunk(bytes, "cue ");
        if (info != null) {
            Map<String, String> map = new HashMap<>();
            String text = new String(bytes, info[0], info[1], StandardCharsets.US_ASCII);
            for (String line : text.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
            if (!map.containsKey("script")) throw new BadFile(R.string.recording_import_not_mine);
            if (!script.equals(map.get("script"))
                    || !String.valueOf(count).equals(map.get("count"))) {
                throw new BadFile(R.string.recording_import_other_script);
            }
            try {
                for (int i = 0; i < count; i++) {
                    start[i] = Integer.parseInt(map.get("s" + (i + 1) + ".start"));
                    length[i] = Integer.parseInt(map.get("s" + (i + 1) + ".length"));
                }
            } catch (NumberFormatException e) {
                throw new BadFile(R.string.recording_import_not_mine);
            }
        } else if (cue != null && cue[1] >= 4 && int32(bytes, cue[0]) == count
                && cue[1] >= 4 + 24 * count) {
            for (int i = 0; i < count; i++) start[i] = int32(bytes, cue[0] + 4 + 24 * i + 20);
            Arrays.sort(start);
            for (int i = 0; i < count; i++) {
                int end = i + 1 < count ? start[i + 1] : samples;
                if (i + 1 < count && end - start[i] > GAP) end -= GAP;
                length[i] = end - start[i];
            }
        } else {
            throw new BadFile(R.string.recording_import_not_mine);
        }
        List<byte[]> pcm = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (start[i] < 0 || length[i] <= 0 || length[i] > samples - start[i]) {
                throw new BadFile(R.string.recording_import_not_mine);
            }
            int from = data[0] + start[i] * 2;
            pcm.add(Arrays.copyOfRange(bytes, from, from + length[i] * 2));
        }
        return pcm;
    }

    /**
     * The clips of the test clip file {@code wav}: one WAV with a cue point
     * at the start of each clip and {@link #GAP} of silence between.
     */
    static List<float[]> clipSamples(byte[] wav) throws BadFile {
        List<float[]> clips = new ArrayList<>();
        for (byte[] pcm : importWav(wav, ENGLISH_SCRIPT, cueCount(wav))) {
            clips.add(samples(pcm, 0, pcm.length / 2));
        }
        return clips;
    }

    /** The number of cue points of a WAV file; 0 without a "cue " chunk. */
    static int cueCount(byte[] bytes) {
        int[] cue = chunk(bytes, "cue ");
        return cue != null && cue[1] >= 4 ? int32(bytes, cue[0]) : 0;
    }

    /**
     * The {start, size} of the first chunk {@code id} of a RIFF file, the
     * size cut at the end of the bytes; null when there is none.
     */
    static int[] chunk(byte[] bytes, String id) {
        int offset = 12;
        while (offset >= 12 && offset + 8 <= bytes.length) {
            int chunkSize = int32(bytes, offset + 4);
            if (isAscii(bytes, offset, id)) {
                int start = offset + 8;
                return new int[] {start, (int) Math.min(chunkSize & 0xffffffffL,
                        bytes.length - start)};
            }
            offset += 8 + chunkSize + (chunkSize & 1);
        }
        return null;
    }

    private static void writeChunk(ByteArrayOutputStream out, String id, byte[] body) {
        byte[] h = new byte[8];
        ascii(h, 0, id);
        int32(h, 4, body.length);
        out.write(h, 0, 8);
        out.write(body, 0, body.length);
        if ((body.length & 1) != 0) out.write(0);
    }

    private static boolean isAscii(byte[] b, int at, String s) {
        if (at + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) {
            if (b[at + i] != (byte) s.charAt(i)) return false;
        }
        return true;
    }

    private static int int16(byte[] b, int at) {
        return (b[at] & 0xff) | ((b[at + 1] & 0xff) << 8);
    }

    private static int int32(byte[] b, int at) {
        return int16(b, at) | (int16(b, at + 2) << 16);
    }

    private static void ascii(byte[] b, int at, String s) {
        for (int i = 0; i < s.length(); i++) b[at + i] = (byte) s.charAt(i);
    }

    private static void int16(byte[] b, int at, int v) {
        b[at] = (byte) v;
        b[at + 1] = (byte) (v >> 8);
    }

    private static void int32(byte[] b, int at, int v) {
        int16(b, at, v);
        int16(b, at + 2, v >> 16);
    }
}
