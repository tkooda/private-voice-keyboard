package com.ionecho.privatevoicekeyboard;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The user's own recording of the test script (R.array.recording_script),
 * the "My recording" test audio: one 16 kHz mono 16-bit PCM WAV per sentence,
 * s1.wav to s9.wav in filesDir/recording. Sentences are numbered from 0 in
 * this class.
 */
final class Recording {

    /** The id of the script, saved with a test result of the recording. */
    static final String SCRIPT_ID = "en-1";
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
        return ctx.getResources().getStringArray(R.array.recording_script);
    }

    /** Whether "My recording" is the test audio. */
    static boolean selected(Context ctx) {
        return MINE.equals(ModelStore.readConfig(ctx, SOURCE_FILE));
    }

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), DIR);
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

    /** All bytes of a stream. */
    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        int read;
        while ((read = in.read(buf)) != -1) {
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
        int offset = 12;
        while (offset + 8 <= bytes.length) {
            int chunkSize = (bytes[offset + 4] & 0xff) | ((bytes[offset + 5] & 0xff) << 8)
                    | ((bytes[offset + 6] & 0xff) << 16) | ((bytes[offset + 7] & 0xff) << 24);
            if (bytes[offset] == 'd' && bytes[offset + 1] == 'a'
                    && bytes[offset + 2] == 't' && bytes[offset + 3] == 'a') {
                int start = offset + 8;
                int count = Math.min(chunkSize, bytes.length - start) / 2;
                float[] samples = new float[count];
                for (int i = 0; i < count; i++) {
                    int lo = bytes[start + 2 * i] & 0xff;
                    int hi = bytes[start + 2 * i + 1];
                    samples[i] = ((hi << 8) | lo) / 32768.0f;
                }
                return samples;
            }
            offset += 8 + chunkSize + (chunkSize & 1);
        }
        throw new IOException("no data chunk in " + name);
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
