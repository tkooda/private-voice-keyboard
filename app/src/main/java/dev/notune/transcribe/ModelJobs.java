package dev.notune.transcribe;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * The model tests, process-wide, so they survive a restart of MainActivity.
 * One test at a time. The state lives on the main thread: the native test
 * reports to the MainActivity that started it, which may be gone by then,
 * and that activity hands the reports over to here. The screen attaches in
 * onStart and detaches in onStop.
 */
final class ModelJobs {
    private static final String TAG = "ModelJobs";
    /** How often a running test is checked: countdown, stop decision, watchdog. */
    private static final long TICK_MS = 500;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = ModelJobs::tick;

    /** The attached screen, or null. */
    private static MainActivity screen;
    /** The running test, or null. */
    private static ModelTest.Run test;
    /** The activity the running test reports to; it can also stop the test. */
    private static MainActivity tester;
    /** The red note of a model row by model file name: a test that could not run or failed. */
    private static final Map<String, Integer> notes = new HashMap<>();

    private ModelJobs() {}

    static void attach(MainActivity activity) {
        screen = activity;
    }

    static void detach(MainActivity activity) {
        if (screen == activity) screen = null;
    }

    /** Whether a test can start: none runs. */
    static boolean canTest() {
        return test == null;
    }

    /** The running test of the model file at {@code path}, or null. */
    static ModelTest.Run run(String path) {
        return test != null && test.path.equals(path) ? test : null;
    }

    /** The string of the red note of a model row, or 0. */
    static int note(String fileName) {
        Integer note = notes.get(fileName);
        return note != null ? note : 0;
    }

    /** A deleted model loses its note. */
    static void modelDeleted(String fileName) {
        notes.remove(fileName);
    }

    /**
     * Re-test of an imported model: runs when no test runs and there is the
     * memory for it, else the row notes "Not enough memory to test".
     */
    static void retest(MainActivity activity, File model) {
        if (test != null) return;
        notes.remove(model.getName());
        if (enoughMemory(activity, model)) {
            startTest(activity, model);
        } else {
            notes.put(model.getName(), R.string.model_test_no_memory);
        }
        changed();
    }

    /** The memory of the device, or null when it can't be read. */
    static ActivityManager.MemoryInfo memoryInfo(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return null;
            ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(info);
            return info;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the device memory", e);
            return null;
        }
    }

    private static boolean enoughMemory(Context ctx, File model) {
        ActivityManager.MemoryInfo info = memoryInfo(ctx);
        return info == null || ModelTest.enoughMemory(info.availMem, model.length());
    }

    private static void startTest(MainActivity activity, File model) {
        test = new ModelTest.Run(model.getPath(), SystemClock.elapsedRealtime());
        tester = activity;
        MAIN.postDelayed(TICK, TICK_MS);
        activity.startModelTest(model.getPath());
    }

    /** onModelTestProgress of the native test, on its thread. */
    static void onTestProgress(String path, int percent) {
        long now = SystemClock.elapsedRealtime();
        MAIN.post(() -> {
            // A test given up, or none.
            if (run(path) == null) return;
            if (test.progress(percent, now)) stop();
            progress();
        });
    }

    /**
     * onModelTestResult of the native test, on its thread or at once on the
     * thread that started it.
     */
    static void onTestResult(String path, String info, String error) {
        MAIN.post(() -> testDone(path, info, error));
    }

    /**
     * Ends the running test of {@code path}: keeps a result, notes a failure
     * in the row. A busy error, or no result at all, leaves no trace.
     */
    private static void testDone(String path, String info, String error) {
        if (run(path) == null) return;
        endTest();
        boolean noError = error == null || error.isEmpty();
        File model = new File(path);
        // A model deleted during its test gets no side files.
        if (model.exists()) {
            if (!noError && !ModelTest.isBusy(error)) {
                notes.put(model.getName(), R.string.model_cant_load);
            } else {
                ModelInfo result = noError ? ModelInfo.parse(info) : null;
                if (result != null) {
                    File file = ModelInfo.file(model);
                    ModelInfo.merge(ModelInfo.read(file), result).write(file);
                }
            }
        }
        changed();
    }

    private static void endTest() {
        test = null;
        tester = null;
        MAIN.removeCallbacks(TICK);
    }

    /** Asks the running test to stop; it then reports what it measured. */
    private static void stop() {
        if (tester != null) tester.cancelModelTestNative();
    }

    /** The countdown, the stop decision without progress, and the watchdog. */
    private static void tick() {
        if (test == null) return;
        long now = SystemClock.elapsedRealtime();
        if (test.timedOut(now)) {
            Log.w(TAG, "No model test result in time: " + test.path);
            stop();
            testDone(test.path, "", "");
            return;
        }
        if (test.stopNow(now)) stop();
        progress();
        MAIN.postDelayed(TICK, TICK_MS);
    }

    private static void changed() {
        if (screen != null) screen.onModelJobsChanged();
    }

    private static void progress() {
        if (screen != null) screen.onModelJobProgress();
    }
}
