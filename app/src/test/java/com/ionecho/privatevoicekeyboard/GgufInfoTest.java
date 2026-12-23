package com.ionecho.privatevoicekeyboard;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

import org.junit.Test;

public class GgufInfoTest {

    private static final long MAGIC = 0x46554747L;

    /** Writes GGUF fields, little-endian. */
    private static final class Gguf {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Gguf bytes(int n) {
            for (int i = 0; i < n; i++) out.write(0);
            return this;
        }

        Gguf u32(long v) {
            for (int i = 0; i < 4; i++) out.write((int) (v >>> (8 * i)));
            return this;
        }

        Gguf u64(long v) {
            for (int i = 0; i < 8; i++) out.write((int) (v >>> (8 * i)));
            return this;
        }

        Gguf str(String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            u64(b.length);
            out.write(b, 0, b.length);
            return this;
        }

        Gguf kv(String key, int type) {
            return str(key).u32(type);
        }

        Gguf tensor(String name, int type, long... dims) {
            str(name).u32(dims.length);
            for (long d : dims) u64(d);
            return u32(type).u64(0);
        }

        byte[] get() {
            return out.toByteArray();
        }
    }

    private static Gguf header(long version, long tensors, long pairs) {
        return new Gguf().u32(MAGIC).u32(version).u64(tensors).u64(pairs);
    }

    /** A header with every value type, a vocabulary and four tensors. */
    private static byte[] model(int version) {
        return header(version, 4, 17)
                .kv("general.architecture", 8).str("nemotron")
                .kv("a.u8", 0).bytes(1)
                .kv("a.i8", 1).bytes(1)
                .kv("a.u16", 2).bytes(2)
                .kv("a.i16", 3).bytes(2)
                .kv("a.u32", 4).bytes(4)
                .kv("a.i32", 5).bytes(4)
                .kv("a.f32", 6).bytes(4)
                .kv("a.bool", 7).bytes(1)
                .kv("a.u64", 10).bytes(8)
                .kv("a.i64", 11).bytes(8)
                .kv("a.f64", 12).bytes(8)
                .kv("tokenizer.ggml.tokens", 9).u32(8).u64(3).str("a").str("bb").str("")
                .kv("tokenizer.ggml.scores", 9).u32(6).u64(3).bytes(12)
                .kv("general.description", 8).str(new String(new char[5000]).replace('\0', 'x'))
                .kv("tokenizer.ggml.a.key.longer.than.thirty.two.bytes", 4).bytes(4)
                .kv("general.name", 8).str("Nemotron Test")
                .tensor("enc.0.weight", 12, 1024, 1024)
                .tensor("enc.1.weight", 12, 512, 1024)
                .tensor("out.weight", 0, 256, 64)
                .tensor("norm.weight", 0, 1024)
                .get();
    }

    private static GgufInfo read(byte[] b) {
        return GgufInfo.read(new ByteArrayInputStream(b));
    }

    @Test
    public void readsHeader() {
        GgufInfo info = read(model(3));
        assertNotNull(info);
        assertEquals("Nemotron Test", info.name);
        assertEquals("nemotron", info.architecture);
        assertEquals(1024L * 1024 + 512 * 1024 + 256 * 64 + 1024, info.parameters);
        assertEquals(12, info.tensorType); // two of the three 2-D tensors
        assertEquals("Q4_K", info.quantization("model.gguf"));
    }

    @Test
    public void acceptsVersions2And3Only() {
        assertNotNull(read(model(2)));
        byte[] v1 = model(3);
        v1[4] = 1;
        assertNull(read(v1));
        byte[] v4 = model(3);
        v4[4] = 4;
        assertNull(read(v4));
    }

    @Test
    public void variantAndMinSize() {
        // stt.variant names the variant; the data starts at the next multiple of 32.
        byte[] b = header(3, 1, 1).kv("stt.variant", 8).str("gigaam-v4-e2e-rnnt").tensor("w", 0, 4).get();
        GgufInfo info = read(b);
        assertEquals("gigaam-v4-e2e-rnnt", info.variant);
        assertEquals("", info.architecture);
        assertEquals((b.length + 31) / 32 * 32 + 1, info.minSize);
        // general.alignment moves the data start; the last tensor offset adds to it.
        b = header(3, 2, 1).kv("general.alignment", 4).u32(64)
                .tensor("a", 0, 4).str("b").u32(1).u64(4).u32(0).u64(16).get();
        info = read(b);
        assertEquals("", info.variant);
        assertEquals((b.length + 63) / 64 * 64 + 16 + 1, info.minSize);
        // An alignment that is not a power of 2 is not a model.
        assertNull(read(header(3, 1, 1).kv("general.alignment", 4).u32(48).tensor("w", 0, 4).get()));
    }

    @Test
    public void missingKeysAreEmpty() {
        GgufInfo info = read(header(3, 1, 0).tensor("w", 1, 10, 20).get());
        assertNotNull(info);
        assertEquals("", info.name);
        assertEquals("", info.architecture);
        assertEquals(200, info.parameters);
        assertEquals("F16", info.quantization("model.gguf"));
        // A name of the wrong type is skipped.
        info = read(header(3, 1, 1).kv("general.name", 4).bytes(4).tensor("w", 0, 5).get());
        assertNotNull(info);
        assertEquals("", info.name);
        assertEquals(-1, info.tensorType);
        assertEquals("", info.quantization("model.gguf"));
    }

    @Test
    public void notAModel() {
        assertNull(read(new byte[0]));
        assertNull(read("GGUF".getBytes(StandardCharsets.US_ASCII)));
        assertNull(read("not a model file at all, just text".getBytes(StandardCharsets.UTF_8)));
        byte[] magic = model(3);
        magic[0] = 'g';
        assertNull(read(magic));
        assertNull(GgufInfo.read((InputStream) null));
        assertNull(GgufInfo.read((File) null));
        // No tensors.
        assertNull(read(header(3, 0, 0).get()));
    }

    @Test
    public void everyTruncationIsNotAModel() {
        byte[] full = model(3);
        assertNotNull(read(full));
        for (int n = 0; n < full.length; n++) {
            assertNull("length " + n, read(Arrays.copyOf(full, n)));
        }
    }

    @Test
    public void oversizedCountsAndLengths() {
        // Counts at or above 2^63, and huge counts with nothing behind them.
        assertNull(read(header(3, -1, 0).get()));
        assertNull(read(header(3, 1, -1).get()));
        assertNull(read(header(3, Long.MAX_VALUE, 0).get()));
        assertNull(read(header(3, 1, Long.MAX_VALUE).get()));
        // A key, a string value and a tensor name of 2^62 bytes.
        assertNull(read(header(3, 1, 1).u64(1L << 62).get()));
        assertNull(read(header(3, 1, 1).kv("k", 8).u64(1L << 62).get()));
        assertNull(read(header(3, 1, 0).u64(1L << 62).get()));
        // Arrays of 2^62 numbers and of 2^62 strings.
        assertNull(read(header(3, 1, 1).kv("k", 9).u32(4).u64(1L << 62).get()));
        assertNull(read(header(3, 1, 1).kv("k", 9).u32(10).u64(Long.MAX_VALUE).get()));
        assertNull(read(header(3, 1, 1).kv("k", 9).u32(8).u64(1L << 62).str("a").get()));
        assertNull(read(header(3, 1, 1).kv("k", 9).u32(8).u64(-1).get()));
        // Too many dimensions, and dimensions that overflow.
        assertNull(read(header(3, 1, 0).tensor("w", 0, 1, 2, 3, 4, 5).get()));
        assertNull(read(header(3, 1, 0).str("w").u32(-1).get()));
        assertNull(read(header(3, 1, 0).tensor("w", 0, 1L << 32, 1L << 32).get()));
        assertNull(read(header(3, 1, 0).tensor("w", 0, -1).get()));
        assertNull(read(header(3, 2, 0)
                .tensor("a", 0, 1L << 62).tensor("b", 0, 1L << 62).get()));
        // Unknown value types and nested arrays.
        assertNull(read(header(3, 1, 1).kv("k", 13).bytes(8).tensor("w", 0, 1).get()));
        assertNull(read(header(3, 1, 1).kv("k", -1).bytes(8).tensor("w", 0, 1).get()));
        assertNull(read(header(3, 1, 1).kv("k", 9).u32(9).u64(1).u32(4).u64(1).bytes(4)
                .tensor("w", 0, 1).get()));
    }

    @Test
    public void endlessStreamStopsAtTheHeaderLimit() {
        // An array of 2^62 empty strings followed by zeros forever.
        byte[] start = header(3, 1, 1).kv("k", 9).u32(8).u64(1L << 62).get();
        InputStream endless = new InputStream() {
            int pos;

            @Override
            public int read() {
                return pos < start.length ? start[pos++] & 0xff : 0;
            }

            @Override
            public int read(byte[] b, int off, int len) {
                for (int i = 0; i < len; i++) b[off + i] = (byte) read();
                return len;
            }
        };
        assertNull(GgufInfo.read(endless));
    }

    @Test
    public void garbageIsNotAModel() {
        Random random = new Random(1);
        for (int i = 0; i < 2000; i++) {
            byte[] b = new byte[random.nextInt(200)];
            random.nextBytes(b);
            // Also with a valid start, so the parser gets past the magic.
            byte[] withMagic = header(3, 1, 1).get();
            byte[] both = Arrays.copyOf(withMagic, withMagic.length + b.length);
            System.arraycopy(b, 0, both, withMagic.length, b.length);
            assertNull(read(b));
            assertNull(read(both));
        }
    }

    @Test
    public void readsFile() throws Exception {
        File dir = Files.createTempDirectory("gguf").toFile();
        File file = new File(dir, "m.gguf");
        Files.write(file.toPath(), model(3));
        GgufInfo info = GgufInfo.read(file);
        assertNotNull(info);
        assertEquals("Nemotron Test", info.name);
        assertNull(GgufInfo.read(new File(dir, "missing.gguf")));
        assertNull(GgufInfo.read(dir));
    }

    @Test
    public void quantizationFromFileName() {
        GgufInfo info = read(model(3));
        assertEquals("Q4_K_M", info.quantization("nemotron-3.5-asr-streaming-0.6b-Q4_K_M.gguf"));
        assertEquals("Q8_0", info.quantization("parakeet-tdt-0.6b-v3-q8_0.gguf"));
        assertEquals("F16", info.quantization("whisper-small-f16.gguf"));
        assertEquals("BF16", info.quantization("model_bf16.gguf"));
        assertEquals("IQ2_XXS", info.quantization("model.IQ2_XXS.gguf"));
        assertEquals("Q4_0_4_4", info.quantization("model-Q4_0_4_4.gguf"));
        // The last label wins; words that only start like one do not count.
        assertEquals("Q5_K_S", info.quantization("model-q8_0-Q5_K_S.gguf"));
        assertEquals("Q4_K", info.quantization("Qwen3-ASR-0.6B.gguf"));
        assertEquals("Q4_K", info.quantization("my-f16model.gguf"));
        assertEquals("Q4_K", info.quantization(null));
    }

    @Test
    public void typeText() {
        GgufInfo info = read(model(3));
        assertEquals("nemotron, Q4_K_M",
                info.typeText("nemotron-3.5-asr-streaming-0.6b-Q4_K_M.gguf"));
        assertEquals("nemotron, Q4_K", info.typeText("model.gguf"));
        // Without 2-D tensors there is no quantization, except in the file name.
        info = read(header(3, 1, 1).kv("general.architecture", 8).str("nemotron")
                .tensor("w", 0, 5).get());
        assertEquals("nemotron", info.typeText("model.gguf"));
        assertEquals("nemotron, Q8_0", info.typeText("model-q8_0.gguf"));
        info = read(header(3, 1, 0).tensor("w", 1, 10, 20).get());
        assertEquals("F16", info.typeText("model.gguf"));
        info = read(header(3, 1, 0).tensor("w", 0, 5).get());
        assertEquals("", info.typeText("model.gguf"));
        assertEquals("", info.typeText(null));
    }

    @Test
    public void typeNames() {
        assertEquals("F32", GgufInfo.typeName(0));
        assertEquals("Q8_0", GgufInfo.typeName(8));
        assertEquals("Q6_K", GgufInfo.typeName(14));
        assertEquals("BF16", GgufInfo.typeName(30));
        assertEquals("", GgufInfo.typeName(4));
        assertEquals("", GgufInfo.typeName(31));
        assertEquals("", GgufInfo.typeName(-1));
    }

    @Test
    public void parametersText() {
        assertEquals("0.6B", GgufInfo.parametersText(600_000_000L));
        assertEquals("0.6B", GgufInfo.parametersText(604_999_999L));
        assertEquals("0.61B", GgufInfo.parametersText(605_000_000L));
        assertEquals("0.24B", GgufInfo.parametersText(240_000_000L));
        assertEquals("0.05B", GgufInfo.parametersText(48_000_000L));
        assertEquals("1.5B", GgufInfo.parametersText(1_500_000_000L));
        assertEquals("2B", GgufInfo.parametersText(1_999_000_000L));
        assertEquals("20B", GgufInfo.parametersText(20_000_000_000L));
        assertEquals("", GgufInfo.parametersText(0));
    }
}
