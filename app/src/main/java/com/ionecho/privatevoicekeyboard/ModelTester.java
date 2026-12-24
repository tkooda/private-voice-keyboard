package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * The native model test of the app process, for ModelJobs: it needs no
 * screen. The native test (src/model_test.rs) reports to it on its thread.
 */
final class ModelTester {
    private static final String TAG = "ModelTester";
    private static final String TEST_CLIP = "bench_clip.wav";

    static {
        try {
            System.loadLibrary("c++_shared");
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "Failed to load c++_shared", e);
        }
        System.loadLibrary("private_voice_keyboard");
    }

    /**
     * Tests a model file with the clips of the test clip, or with the WAV files
     * {@code clips} when not null. The audio is read on its own thread.
     * {@code id} names the test for {@link #cancelModelTestNative}; each
     * test has a higher one.
     */
    void start(Context app, long id, String path, List<File> clips) {
        new Thread(() -> {
            List<float[]> parts = new ArrayList<>();
            try {
                if (clips == null) {
                    try (InputStream in = app.getAssets().open(TEST_CLIP)) {
                        parts.addAll(Recording.clipSamples(Recording.readAll(in)));
                    }
                } else {
                    for (File clip : clips) parts.add(Recording.read(clip));
                }
            } catch (IOException | RuntimeException | Recording.BadFile e) {
                Log.e(TAG, "Failed to read the test audio", e);
                ModelJobs.onTestResult(path, "", ModelTest.NO_AUDIO);
                return;
            }
            int[] lengths = new int[parts.size()];
            int total = 0;
            for (int i = 0; i < lengths.length; i++) {
                lengths[i] = parts.get(i).length;
                total += lengths[i];
            }
            float[] samples = new float[total];
            int at = 0;
            for (float[] part : parts) {
                System.arraycopy(part, 0, samples, at, part.length);
                at += part.length;
            }
            testModelNative(id, path, samples, lengths);
        }, "model-test-start").start();
    }

    // Called from Rust while a model test runs: the percent of the clip done,
    // -1 when not known (batch model). The first call marks the start of the
    // timed run.
    public void onModelTestProgress(String modelPath, int percent) {
        Log.d(TAG, "model test " + modelPath + ": " + percent + "%");
        ModelJobs.onTestProgress(modelPath, percent);
    }

    // Called from Rust once per testModelNative call: the info lines that
    // ModelInfo.parse reads, or a non-empty error.
    public void onModelTestResult(String modelPath, String info, String error) {
        Log.i(TAG, "model test " + modelPath + ": "
                + (error != null && !error.isEmpty() ? error : info));
        ModelJobs.onTestResult(modelPath, info, error);
    }

    private native void testModelNative(long id, String modelPath, float[] samples,
            int[] clipLengths);

    /** Stops test {@code id}, also one whose native test has not started yet. */
    native void cancelModelTestNative(long id);

    /**
     * Loads the active model again, unless it is loaded, on its own thread;
     * the engine reads the files of {@code app} and reports to it (App.onStatusUpdate).
     */
    native void loadActiveModelNative(Context app);

    /** Whether the engine of this process has a model loaded. */
    static native boolean activeModelLoadedNative();
}
