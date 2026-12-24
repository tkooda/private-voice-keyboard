package com.ionecho.privatevoicekeyboard;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The name of a model as users see it, kept in {@code models/<model file>.name}:
 * the general.name of its GGUF header, else its file name without ".gguf", on
 * the first line; its quantization ("Q4_K_M") on the second.
 */
final class ModelName {

    /** The name file of model "x.gguf" is "x.gguf.name". */
    static final String SUFFIX = ".name";
    /** Larger files are not ours; a name file holds two short lines. */
    private static final long MAX_FILE = 4096;
    /** A trailing duplicate-download suffix, " (2)"; compiled once, as each card reads its name. */
    private static final Pattern COPY = Pattern.compile("\\s*\\(\\d+\\)$");

    /** The name to show. */
    final String name;
    /** The quantization, or "" when not known. */
    final String quantization;

    ModelName(String name, String quantization) {
        this.name = name;
        this.quantization = quantization;
    }

    /** A file name without its ".gguf" extension. */
    static String base(String fileName) {
        if (fileName == null) return "";
        return ModelStore.isGguf(fileName) && fileName.length() > ".gguf".length()
                ? fileName.substring(0, fileName.length() - ".gguf".length()) : fileName;
    }

    /** A file name base without a trailing duplicate-download suffix: "x (2)" is "x". */
    private static String withoutCopy(String base) {
        String s = COPY.matcher(base).replaceAll("");
        return s.isEmpty() ? base : s;
    }

    /**
     * The general.name of a header, on one line, or the file name without
     * ".gguf" and without a duplicate-download suffix ("(2)").
     */
    static String of(String ggufName, String fileName) {
        String name = ggufName == null ? "" : ggufName.replaceAll("\\s+", " ").trim();
        return name.isEmpty() ? withoutCopy(base(fileName)) : name;
    }

    /** The name of a model from its header; null header = the file name alone. */
    static ModelName of(GgufInfo header, String fileName) {
        return header == null ? new ModelName(withoutCopy(base(fileName)), "")
                : new ModelName(of(header.name, fileName), header.quantization(fileName));
    }

    /**
     * The row names of models: their names, with the quantization added to
     * a name more than one has ("Parakeet TDT 0.6B v3 (Q4_K_M)"); a name
     * still shared after that is the file name without ".gguf".
     */
    static List<String> rowNames(List<String> fileNames, List<ModelName> names) {
        int n = fileNames.size();
        List<String> plain = new ArrayList<>(n);
        for (ModelName m : names) plain.add(m.name);
        List<String> out = new ArrayList<>(n);
        for (ModelName m : names) {
            out.add(Collections.frequency(plain, m.name) > 1 && !m.quantization.isEmpty()
                    ? m.name + " (" + m.quantization + ")" : m.name);
        }
        List<String> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(Collections.frequency(out, out.get(i)) > 1
                    ? base(fileNames.get(i)) : out.get(i));
        }
        return rows;
    }

    /** The text that {@link #parse} reads back. */
    String format() {
        return name + "\n" + quantization + "\n";
    }

    /** The name in {@code s}, or null when there is none. */
    static ModelName parse(String s) {
        if (s == null) return null;
        String[] lines = s.split("\n", -1);
        String name = lines[0].trim();
        if (name.isEmpty()) return null;
        return new ModelName(name, lines.length > 1 ? lines[1].trim() : "");
    }

    /** The name file of a model file. */
    static File file(File model) {
        return new File(model.getParentFile(), model.getName() + SUFFIX);
    }

    /** The kept name of a model file, or null when it has none yet. */
    static ModelName read(File model) {
        File f = file(model);
        if (f.length() > MAX_FILE) return null;
        ModelName kept = parse(TextRules.readFile(f));
        return kept != null && kept.name.equals(base(model.getName()))
                ? new ModelName(withoutCopy(kept.name), kept.quantization) : kept;
    }

    void write(File model) {
        TextRules.writeFile(file(model), format());
    }
}
