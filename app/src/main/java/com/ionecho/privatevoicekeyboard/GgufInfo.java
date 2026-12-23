package com.ionecho.privatevoicekeyboard;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The header of a GGUF model file: name, architecture, parameter count and
 * main tensor type. Every length and count is bounded, so a corrupt or hostile
 * file gives null ("not a model") quickly and without large buffers.
 */
final class GgufInfo {

    /** general.name, or "" when absent. */
    final String name;
    /** general.architecture, or "" when absent. */
    final String architecture;
    /** stt.variant, or "" when absent. */
    final String variant;
    /** The sum over all tensors of the product of their dimensions. */
    final long parameters;
    /** The ggml type id most common among the 2-D tensors (lowest id on a tie), or -1. */
    final int tensorType;
    /** The smallest file size that holds the start of every tensor; a shorter file is cut. */
    final long minSize;

    private static final int MAGIC = 0x46554747; // "GGUF", little-endian
    /** Header bytes read at most; real headers, vocabularies included, are a few MB. */
    private static final long MAX_HEADER = 64L << 20;
    /** GGML_MAX_DIMS. */
    private static final int MAX_DIMS = 4;
    /** The longest key kept for comparison; longer keys are skipped. */
    private static final int MAX_KEY = 32;
    /** The longest name or architecture value kept. */
    private static final int MAX_VALUE = 1024;
    private static final int TYPE_UINT32 = 4;
    private static final int TYPE_STRING = 8;
    private static final int TYPE_ARRAY = 9;

    /** ggml tensor type names by id; null = not named here. */
    private static final String[] TYPE_NAMES = new String[31];
    static {
        TYPE_NAMES[0] = "F32";
        TYPE_NAMES[1] = "F16";
        TYPE_NAMES[2] = "Q4_0";
        TYPE_NAMES[3] = "Q4_1";
        TYPE_NAMES[6] = "Q5_0";
        TYPE_NAMES[7] = "Q5_1";
        TYPE_NAMES[8] = "Q8_0";
        TYPE_NAMES[9] = "Q8_1";
        TYPE_NAMES[10] = "Q2_K";
        TYPE_NAMES[11] = "Q3_K";
        TYPE_NAMES[12] = "Q4_K";
        TYPE_NAMES[13] = "Q5_K";
        TYPE_NAMES[14] = "Q6_K";
        TYPE_NAMES[15] = "Q8_K";
        TYPE_NAMES[30] = "BF16";
    }

    /** A quantization label in a file name: "Q4_K_M", "q8_0", "IQ2_XXS", "F16" ... */
    private static final Pattern LABEL = Pattern.compile(
            "(?<![a-z0-9])(i?q[0-9]+(?:_[a-z0-9]{1,3})*|bf16|f16|f32)(?![a-z0-9])",
            Pattern.CASE_INSENSITIVE);

    private GgufInfo(String name, String architecture, String variant, long parameters,
            int tensorType, long minSize) {
        this.name = name;
        this.architecture = architecture;
        this.variant = variant;
        this.parameters = parameters;
        this.tensorType = tensorType;
        this.minSize = minSize;
    }

    /** The header of a file, or null when it is not a GGUF model or can't be read. */
    static GgufInfo read(File file) {
        if (file == null) return null;
        try (InputStream in = new FileInputStream(file)) {
            return read(in);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The header at the start of a stream, or null when it is not a GGUF model.
     * Reads ahead past the header; the caller closes the stream.
     */
    static GgufInfo read(InputStream in) {
        if (in == null) return null;
        try {
            return parse(new Reader(new BufferedInputStream(in, 1 << 16)));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * The quantization: the label in the file name when it has one, else the
     * name of the main tensor type; "" when neither is known.
     */
    String quantization(String fileName) {
        String label = null;
        if (fileName != null) {
            Matcher m = LABEL.matcher(fileName);
            while (m.find()) label = m.group(1);
        }
        return label != null ? label.toUpperCase(Locale.ROOT) : typeName(tensorType);
    }

    /**
     * The Type line of a model: architecture and quantization, "nemotron, Q4_K_M";
     * one of them alone when the other is not known; "" when neither is.
     */
    String typeText(String fileName) {
        String quantization = quantization(fileName);
        if (architecture.isEmpty()) return quantization;
        return quantization.isEmpty() ? architecture : architecture + ", " + quantization;
    }

    /** The name of a ggml tensor type ("Q4_K"), or "" when not known. */
    static String typeName(int type) {
        String s = type >= 0 && type < TYPE_NAMES.length ? TYPE_NAMES[type] : null;
        return s == null ? "" : s;
    }

    /** A parameter count in billions with at most 2 decimals: "0.6B", "0.24B"; "" for none. */
    static String parametersText(long parameters) {
        if (parameters <= 0) return "";
        long hundredths = parameters / 10_000_000 + (parameters % 10_000_000 >= 5_000_000 ? 1 : 0);
        String text = Long.toString(hundredths / 100);
        long frac = hundredths % 100;
        if (frac != 0) text += frac % 10 == 0 ? "." + frac / 10 : (frac < 10 ? ".0" : ".") + frac;
        return text + "B";
    }

    private static GgufInfo parse(Reader r) throws IOException {
        if (r.u32() != MAGIC) throw new IOException("not GGUF");
        int version = r.u32();
        if (version != 2 && version != 3) throw new IOException("version " + version);
        long tensors = r.u64();
        long pairs = r.u64();
        // Counts are unsigned; above 2^63 they read as negative.
        if (tensors <= 0 || pairs < 0) throw new IOException("count");

        String name = "";
        String architecture = "";
        String variant = "";
        long alignment = 32; // GGUF_DEFAULT_ALIGNMENT
        for (long i = 0; i < pairs; i++) {
            String key = r.string(MAX_KEY);
            int type = r.u32();
            boolean isName = "general.name".equals(key);
            boolean isVariant = "stt.variant".equals(key);
            if (type == TYPE_STRING && (isName || isVariant || "general.architecture".equals(key))) {
                String value = r.string(MAX_VALUE);
                if (value != null && isName) name = value;
                if (value != null && isVariant) variant = value;
                if (value != null && !isName && !isVariant) architecture = value;
            } else if (type == TYPE_UINT32 && "general.alignment".equals(key)) {
                alignment = r.u32() & 0xffffffffL;
                if (alignment == 0 || (alignment & (alignment - 1)) != 0) throw new IOException("alignment");
            } else {
                skipValue(r, type);
            }
        }

        long parameters = 0;
        long lastOffset = 0;
        int[] counts = new int[64];
        for (long i = 0; i < tensors; i++) {
            r.string(0);
            int dims = r.u32();
            if (dims < 0 || dims > MAX_DIMS) throw new IOException("dims " + dims);
            long elements = 1;
            for (int d = 0; d < dims; d++) {
                long n = r.u64();
                if (n < 0 || (n > 0 && elements > Long.MAX_VALUE / n)) throw new IOException("size");
                elements *= n;
            }
            int type = r.u32();
            long offset = r.u64(); // data offset; read, not skipped, so a cut file fails here
            if (offset < 0) throw new IOException("offset");
            lastOffset = Math.max(lastOffset, offset);
            if (elements > Long.MAX_VALUE - parameters) throw new IOException("size");
            parameters += elements;
            if (dims == 2 && type >= 0 && type < counts.length) counts[type]++;
        }

        int main = -1;
        for (int t = 0; t < counts.length; t++) {
            if (counts[t] > 0 && (main < 0 || counts[t] > counts[main])) main = t;
        }
        // The tensor data starts at the next multiple of the alignment.
        long dataStart = (r.pos + alignment - 1) / alignment * alignment;
        return new GgufInfo(name, architecture, variant, parameters, main, dataStart + lastOffset + 1);
    }

    /** Skips one value; arrays are skipped element by element only for strings. */
    private static void skipValue(Reader r, int type) throws IOException {
        if (type == TYPE_STRING) {
            r.string(0);
        } else if (type == TYPE_ARRAY) {
            int element = r.u32();
            long count = r.u64();
            if (count < 0) throw new IOException("count");
            if (element == TYPE_STRING) {
                // Each element reads its length, so MAX_HEADER bounds this loop.
                for (long i = 0; i < count; i++) r.string(0);
            } else {
                int size = size(element); // nested arrays are invalid, as in ggml
                if (count > MAX_HEADER / size) throw new IOException("count");
                r.skip(count * size);
            }
        } else {
            r.skip(size(type));
        }
    }

    /** The size of one value of a fixed-size GGUF type. */
    private static int size(int type) throws IOException {
        switch (type) {
            case 0: case 1: case 7: return 1;   // uint8, int8, bool
            case 2: case 3: return 2;           // uint16, int16
            case 4: case 5: case 6: return 4;   // uint32, int32, float32
            case 10: case 11: case 12: return 8; // uint64, int64, float64
            default: throw new IOException("type " + type);
        }
    }

    /** Little-endian reads that fail at the end of the stream or past MAX_HEADER bytes. */
    private static final class Reader {
        private final InputStream in;
        private final byte[] buf = new byte[8192];
        private long pos;

        Reader(InputStream in) {
            this.in = in;
        }

        int u32() throws IOException {
            fill(buf, 4);
            return (buf[0] & 0xff) | (buf[1] & 0xff) << 8 | (buf[2] & 0xff) << 16
                    | (buf[3] & 0xff) << 24;
        }

        long u64() throws IOException {
            fill(buf, 8);
            long v = 0;
            for (int i = 7; i >= 0; i--) v = v << 8 | (buf[i] & 0xff);
            return v;
        }

        /** A string of at most {@code keep} bytes; a longer one is skipped and gives null. */
        String string(int keep) throws IOException {
            long length = u64();
            if (length < 0 || length > keep) {
                skip(length);
                return null;
            }
            byte[] b = new byte[(int) length];
            fill(b, b.length);
            return new String(b, StandardCharsets.UTF_8);
        }

        /** Skips by reading, which finds the end of any stream, seekable or not. */
        void skip(long n) throws IOException {
            if (n < 0 || n > MAX_HEADER - pos) throw new IOException("header too large");
            while (n > 0) {
                int k = (int) Math.min(n, buf.length);
                fill(buf, k);
                n -= k;
            }
        }

        private void fill(byte[] b, int n) throws IOException {
            if (n > MAX_HEADER - pos) throw new IOException("header too large");
            pos += n;
            for (int off = 0; off < n; ) {
                int k = in.read(b, off, n - off);
                if (k < 0) throw new EOFException();
                off += k;
            }
        }
    }
}
