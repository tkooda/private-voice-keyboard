package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Which speech models the app can use: GGUF files imported into
 * {@code files/models/}. The selection is the {@code active_model} marker file
 * read by the Rust engine loader: the file name of an imported model,
 * absent/empty = none selected.
 */
public final class ModelStore {
    private static final String TAG = "ModelStore";
    private static final String ACTIVE_MODEL_FILE = "active_model";
    /** The typed language of the active model, which the engine reads. */
    private static final String TRANSLATE_FILE = "model_translate";
    /** The typed language of model "x.gguf" is in models/x.gguf.translate. */
    static final String TRANSLATE_SUFFIX = ".translate";

    /** Engine status when there is nothing to load (NO_MODEL_STATUS in src/engine.rs). */
    public static final String NO_MODEL_STATUS = "Error: no speech model installed";

    /** The recommended model, offered as the first download. */
    public static final String RECOMMENDED_URL =
            "https://huggingface.co/handy-computer/nemotron-3.5-asr-streaming-0.6b-gguf/resolve/main/nemotron-3.5-asr-streaming-0.6b-Q4_K_M.gguf";

    /** Page that lists downloadable speech models; opened in the browser. */
    public static final String BROWSE_URL = "https://privatevoicekeyboard.ionecho.com/models";
    /** Engine version sent to that page: transcribe-cpp in Cargo.toml, which must match. */
    public static final String ENGINE_VERSION = "0.4.0";

    private ModelStore() {}

    public static boolean hasAnyModel(Context ctx) {
        return !importedModels(ctx).isEmpty();
    }

    public static File modelsDir(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "models");
        dir.mkdirs();
        return dir;
    }

    /** File names of the imported models, sorted for display. */
    public static List<String> importedModels(Context ctx) {
        List<String> names = new ArrayList<>();
        File[] files = modelsDir(ctx).listFiles((dir, name) -> isGguf(name));
        if (files != null) {
            for (File f : files) names.add(f.getName());
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    static boolean isGguf(String name) {
        return name.toLowerCase(Locale.ROOT).endsWith(".gguf");
    }

    /** The selected imported model, or "" if none is selected. */
    public static String activeModel(Context ctx) {
        return readConfig(ctx, ACTIVE_MODEL_FILE);
    }

    /**
     * Selects an imported model; null or "" clears the selection. The typed
     * language of the model becomes the one of the engine. The model selected
     * before keeps the one of the engine when it has none of its own.
     */
    public static void setActiveModel(Context ctx, String fileName) {
        String outgoing = activeModel(ctx);
        String keep = translateToKeep(outgoing, fileName, readConfig(ctx, TRANSLATE_FILE),
                new File(ctx.getFilesDir(), translateFile(outgoing)).exists(),
                new File(modelsDir(ctx), outgoing).isFile());
        if (keep != null) writeConfig(ctx, translateFile(outgoing), keep);
        writeConfig(ctx, ACTIVE_MODEL_FILE, fileName);
        writeConfig(ctx, TRANSLATE_FILE, fileName == null || fileName.isEmpty() ? ""
                : readConfig(ctx, translateFile(fileName)));
    }

    /**
     * What the model {@code outgoing} keeps as its typed language when the
     * active model changes from it to {@code incoming}: the one of the engine
     * ({@code engine}, such as "1" of the former Translate to English switch,
     * kept as "en") when the model has none of its own; null = nothing to
     * keep, also for a model that is gone ({@code exists} false).
     */
    static String translateToKeep(String outgoing, String incoming, String engine,
            boolean hasOwn, boolean exists) {
        if (outgoing.isEmpty() || outgoing.equals(incoming) || engine.isEmpty()
                || hasOwn || !exists) {
            return null;
        }
        return Languages.typedTarget(engine);
    }

    /**
     * The typed language of a model: the code of the language to translate
     * to; "" = same as spoken. The active model without a value of its own
     * has the one of the engine, which the former Translate to English
     * switch may have set.
     */
    static String typedLanguage(Context ctx, String model) {
        String file = translateFile(model);
        if (!new File(ctx.getFilesDir(), file).exists() && model.equals(activeModel(ctx))) {
            file = TRANSLATE_FILE;
        }
        return Languages.typedTarget(readConfig(ctx, file));
    }

    /**
     * Sets the typed language of a model ("" = same as spoken); the one of
     * the active model also goes to the engine. True when it is the active
     * model.
     */
    static boolean setTypedLanguage(Context ctx, String model, String code) {
        writeConfig(ctx, translateFile(model), code);
        if (!model.equals(activeModel(ctx))) return false;
        writeConfig(ctx, TRANSLATE_FILE, code);
        return true;
    }

    /** The value file of the typed language of a model, in filesDir. */
    private static String translateFile(String model) {
        return "models/" + model + TRANSLATE_SUFFIX;
    }

    /** The trimmed content of the value file {@code name} in filesDir, or "" if there is none. */
    public static String readConfig(Context ctx, String name) {
        File f = new File(ctx.getFilesDir(), name);
        if (!f.exists()) return "";
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Writes the value file {@code name} in filesDir; null or "" deletes it. */
    public static void writeConfig(Context ctx, String name, String value) {
        File f = new File(ctx.getFilesDir(), name);
        if (value == null || value.isEmpty()) {
            f.delete();
            return;
        }
        try {
            Files.write(f.toPath(), value.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.e(TAG, "Failed to write " + name, e);
        }
    }

    /** Whether the marker file {@code name} exists in filesDir. */
    public static boolean hasMarker(Context ctx, String name) {
        return new File(ctx.getFilesDir(), name).exists();
    }

    /** Creates or deletes the marker file {@code name} in filesDir. */
    public static void setMarker(Context ctx, String name, boolean present) {
        File marker = new File(ctx.getFilesDir(), name);
        if (!present) {
            marker.delete();
            return;
        }
        try {
            marker.createNewFile();
        } catch (IOException e) {
            Log.e(TAG, "Failed to create " + name + " file", e);
        }
    }

    /**
     * Keeps the selection pointing at a model that exists: a deleted model
     * falls back to the first imported model, or to none. Returns the (possibly updated)
     * selection.
     */
    public static String ensureValidSelection(Context ctx) {
        String active = activeModel(ctx);
        List<String> names = importedModels(ctx);
        if (!active.isEmpty() && names.contains(active)) return active;

        String fallback = names.isEmpty() ? "" : names.get(0);
        if (!fallback.equals(active)) setActiveModel(ctx, fallback);
        return fallback;
    }

    /** An engine status for display, with the no-model error translated. */
    public static String displayStatus(Context ctx, String status) {
        return NO_MODEL_STATUS.equals(status) ? ctx.getString(R.string.no_model_short) : status;
    }
}
