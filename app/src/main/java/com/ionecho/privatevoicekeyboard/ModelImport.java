package com.ionecho.privatevoicekeyboard;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;

/**
 * Importing a model file, and the text of every size the app shows.
 */
final class ModelImport {

    /** 1 MB in the sizes the app shows. */
    static final long MB = 1 << 20;
    private static final long GB = 1 << 30;
    /** Free space an import keeps beyond the model file itself. */
    static final long FREE_SPACE_MARGIN = 64 * MB;
    /** The suffix of a model file while it is copied and tested. */
    static final String PART = ".part";

    private ModelImport() {}

    /**
     * The file name to store a picked document under: the last path segment
     * of its display name. Null ("not a model file") when that is not a
     * .gguf name, has an empty stem, or holds a backslash, ".." or a control
     * character.
     */
    static String fileName(String displayName) {
        if (displayName == null) return null;
        String name = displayName.substring(displayName.lastIndexOf('/') + 1);
        if (!ModelStore.isGguf(name) || name.length() == ".gguf".length()
                || name.indexOf('\\') >= 0 || name.contains("..")) {
            return null;
        }
        for (int i = 0; i < name.length(); i++) {
            if (Character.isISOControl(name.charAt(i))) return null;
        }
        return name;
    }

    /** Opens a picked document; null when its provider gives no stream. */
    interface Source {
        InputStream open() throws IOException;
    }

    /**
     * The model of {@code models} with the same bytes as a picked document
     * of {@code size} bytes, or null: only a model of that size is hashed
     * (SHA-256, kept in its {@link #hashFile}), and the document only when
     * one has it. Null when the size is not known.
     */
    static File sameModel(List<File> models, long size, Source picked) throws IOException {
        if (size <= 0) return null;
        String hash = null;
        for (File model : models) {
            if (model.length() != size) continue;
            if (hash == null) {
                try (InputStream in = picked.open()) {
                    if (in == null) return null;
                    hash = hex(sha256(in));
                }
            }
            if (hash.equals(modelHash(model))) return model;
        }
        return null;
    }

    /** The hash file of model "x.gguf" is "x.gguf.sha256": its SHA-256 in hex. */
    static File hashFile(File model) {
        return new File(model.getParentFile(), model.getName() + ".sha256");
    }

    /**
     * The SHA-256 of a model in hex: the one of its hash file, else hashed
     * now and kept there while the model exists, unless a new import of its
     * name wrote its own meanwhile.
     */
    static String modelHash(File model) throws IOException {
        File file = hashFile(model);
        String kept = TextRules.readFile(file);
        if (kept != null && kept.matches("[0-9a-f]{64}")) return kept;
        String hash;
        try (InputStream in = new FileInputStream(model)) {
            hash = hex(sha256(in));
        }
        if (model.exists() && Objects.equals(TextRules.readFile(file), kept)) {
            TextRules.writeFile(file, hash);
        }
        return hash;
    }

    /** A new SHA-256 digest. */
    static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** The SHA-256 of a stream, read to its end. */
    static byte[] sha256(InputStream in) throws IOException {
        MessageDigest digest = sha256();
        byte[] buf = new byte[1024 * 1024];
        int read;
        while ((read = in.read(buf)) != -1) digest.update(buf, 0, read);
        return digest.digest();
    }

    /** Bytes in lower-case hex. */
    static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(Character.forDigit((b >> 4) & 0xf, 16))
                .append(Character.forDigit(b & 0xf, 16));
        return s.toString();
    }

    /** The free space needed to import a file of {@code size} bytes. */
    static long spaceNeeded(long size) {
        return size + FREE_SPACE_MARGIN;
    }

    /** The percent of a copy, at most 100; -1 when the size is not known. */
    static int copyPercent(long copied, long size) {
        return size > 0 ? (int) Math.min(100, copied * 100 / size) : -1;
    }

    /**
     * Whether a copy that reached the end of its stream is whole: not empty,
     * and not shorter than the size the provider reported.
     */
    static boolean copyComplete(long copied, long size) {
        return copied > 0 && copied >= size;
    }

    /**
     * The text of a size in bytes, in binary units: whole MB below 1 GB
     * ("473 MB"), else GB with one decimal unless whole ("1.2 GB", "2 GB").
     * The row sizes, the delete dialog, the import errors and the Memory line
     * of a model test all use it.
     */
    static String sizeText(long bytes) {
        long mb = Math.round((double) bytes / MB);
        if (mb < 1024) return String.format("%d MB", mb);
        long tenths = Math.round(bytes * 10.0 / GB);
        return (tenths % 10 == 0 ? String.format("%d", tenths / 10)
                : String.format("%.1f", tenths / 10.0)) + " GB";
    }
}
