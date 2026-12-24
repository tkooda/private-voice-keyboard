package com.ionecho.privatevoicekeyboard;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The model import and the model tests, process-wide, so they survive a
 * restart of MainActivity. One import at a time: the checks and the copy to
 * models/<name>.part, then the test of the copy, which then becomes the
 * model; the other picked files wait in order. One test at a time:
 * Re-tests and import tests wait in one queue, which Stop tests clears. The
 * state lives on the main thread: the copy runs on its own thread, and the
 * native test (ModelTester) of the app process reports here. A test starts
 * whatever screen shows, or none; the screen attaches in onStart and
 * detaches in onStop, the Settings screen too, to follow the changes.
 */
final class ModelJobs {
    private static final String TAG = "ModelJobs";
    /** How often a running test is checked: countdown, stop decision, watchdog. */
    private static final long TICK_MS = 500;

    /** Phases of the import. */
    static final int NONE = 0;
    static final int COPYING = 1;
    /** Copied; the test waits for the running test to end. */
    static final int COPIED = 2;
    static final int TESTING = 3;
    /** The row shows the error until it is dismissed. */
    static final int FAILED = 4;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Runnable TICK = ModelJobs::tick;

    /** The application context, set by App. */
    private static Context app;
    /** The attached screen, or null. */
    private static MainActivity screen;
    /** The attached Settings screen, or null. */
    private static SettingsActivity settings;
    /** The tests that wait and the one that runs. */
    private static final TestQueue queue = new TestQueue();
    /** The running test, or null. */
    private static ModelTest.Run test;
    /** The native test, made at the first test. */
    private static ModelTester tester;
    /** The reference texts of the clips of the running test; null: the test clip. */
    private static List<String> references;
    /** The red note of a model row by model file name: a test that could not run or failed. */
    private static final Map<String, Integer> notes = new HashMap<>();
    /** The reason under the note "Can't load this model" by model file name. */
    private static final Map<String, String> reasons = new HashMap<>();

    private static int phase = NONE;
    /** The name of the import row: the stored file name, or the picked name when it is not one. */
    private static String name = "";
    /** The copy, until it becomes the model; null when there is none. */
    private static File part;
    /** The GGUF header of the copy, read by its checks; null before them. */
    private static GgufInfo header;
    /** The file name of the model with the same bytes as the picked file, found by its checks. */
    private static String duplicate;
    /** Whether the import goes untested: it was picked before a Stop tests. */
    private static boolean untested;
    /** The picked files whose import waits, in order. */
    private static final List<Pick> picks = new ArrayList<>();
    /** The picked files skipped as imported already since the imports began, and the last one. */
    private static int skipped;
    private static String skippedModel;
    /** The percent of the copy; -1 when the size is not known. */
    private static int percent = -1;
    /** The error string of a failed import, and the size it names (0 = none). */
    private static int error;
    private static long errorBytes;
    /** The reason of a failed import test, or null; shown when {@code error} is model_cant_load. */
    private static String errorReason;
    /** The picked document of the import, and whether its provider can delete it. */
    private static Uri picked;
    private static boolean pickedDeletable;
    /**
     * The note under the row of the last imported model: its original may be
     * deleted. It goes when the original or the model is deleted; null: none.
     */
    private static Original original;

    private ModelJobs() {}

    /** App.onCreate: the context of the tests. */
    static void init(Context context) {
        app = context.getApplicationContext();
    }

    /** The screen shows: it follows the changes. */
    static void attach(MainActivity activity) {
        screen = activity;
        if (!importing()) deleteParts(activity);
        startNext();
    }

    static void detach(MainActivity activity) {
        if (screen == activity) screen = null;
    }

    /** The Settings screen shows: it follows the changes. */
    static void attachSettings(SettingsActivity activity) {
        settings = activity;
        startNext();
    }

    static void detachSettings(SettingsActivity activity) {
        if (settings == activity) settings = null;
    }

    /** Whether a test runs or waits: Stop tests shows meanwhile. */
    static boolean busy() {
        return queue.busy();
    }

    /** Whether a test runs, stopped or not: it may read the test audio. */
    static boolean testing() {
        return test != null;
    }

    /** Whether the test of the model file at {@code path} waits for its turn. */
    static boolean waits(String path) {
        return queue.waits(path);
    }

    /** The running test of the model file at {@code path}, or null; null once stopped. */
    static ModelTest.Run run(String path) {
        return path.equals(queue.running()) ? running(path) : null;
    }

    /** The running test of {@code path}, stopped or not, or null. */
    private static ModelTest.Run running(String path) {
        return test != null && test.path.equals(path) ? test : null;
    }

    /** The string of the red note of a model row, or 0. */
    static int note(String fileName) {
        Integer note = notes.get(fileName);
        return note != null ? note : 0;
    }

    /** The reason under the red note of a model row, or null. */
    static String reason(String fileName) {
        return reasons.get(fileName);
    }

    /** A deleted model loses its notes. */
    static void modelDeleted(String fileName) {
        notes.remove(fileName);
        reasons.remove(fileName);
        if (original(fileName) != null) original = null;
    }

    /** The note of the original document under the row of a model, or null. */
    static Original original(String fileName) {
        return original != null && original.model.equals(fileName) ? original : null;
    }

    /** The Dismiss of the note: the note goes and the original stays; it does not come back. */
    static void dismissOriginal(Original doc) {
        if (original != doc) return;
        original = null;
        changed();
    }

    /** The phase of the import; NONE when there is no import row. */
    static int phase() {
        return phase;
    }

    /** Whether an import runs; more picked files wait meanwhile. */
    static boolean importing() {
        return phase == COPYING || phase == COPIED || phase == TESTING;
    }

    static String importName() {
        return name;
    }

    /** The percent of the copy; -1 when the size is not known. */
    static int importPercent() {
        return percent;
    }

    /** The running test of the import, or null. */
    static ModelTest.Run importRun() {
        return phase == TESTING ? test : null;
    }

    /** The reason under the error of a failed import, or null. */
    static String importReason() {
        return phase == FAILED && error == R.string.model_cant_load ? errorReason : null;
    }

    /** The error text of a failed import. */
    static String importError(Context ctx) {
        return errorBytes > 0 ? ctx.getString(error, ModelImport.sizeText(errorBytes))
                : ctx.getString(error);
    }

    /**
     * Imports picked documents one after another, after the ones that
     * wait: the row of each shows at once, "Queued for import..." until its
     * import starts.
     */
    static void startImports(List<Pick> list) {
        picks.addAll(list);
        nextImport();
        if (!picks.isEmpty()) changed(); // their rows show at once
    }

    /** The picked files whose import waits, in order. */
    static List<Pick> waitingImports() {
        return new ArrayList<>(picks);
    }

    /**
     * Starts the import of the next picked file when none runs. When none
     * waits either, a toast tells the files skipped as imported already;
     * for one, the screen shows its model.
     */
    private static void nextImport() {
        if (importing()) return;
        if (!picks.isEmpty()) {
            Pick pick = picks.remove(0);
            untested = pick.untested;
            startImport(pick.uri, pick.displayName, pick.size);
            return;
        }
        if (skipped == 1) {
            Toast.makeText(app, R.string.models_import_duplicate, Toast.LENGTH_SHORT).show();
            if (screen != null) screen.showModel(skippedModel);
        } else if (skipped > 1) {
            Toast.makeText(app, app.getResources().getQuantityString(
                    R.plurals.models_import_skipped, skipped, skipped), Toast.LENGTH_SHORT).show();
        }
        skipped = 0;
    }

    /**
     * Imports a picked document: its row shows at once; the checks and the
     * copy run on their own thread.
     */
    private static void startImport(Uri uri, String displayName, long size) {
        String fileName = ModelImport.fileName(displayName);
        name = fileName != null ? fileName : displayName != null ? displayName : "";
        if (fileName == null) {
            fail(R.string.models_import_bad, 0);
            return;
        }
        File copy = new File(ModelStore.modelsDir(app), fileName + ModelImport.PART);
        part = copy;
        picked = uri;
        percent = size > 0 ? 0 : -1;
        phase = COPYING;
        changed();
        new Thread(() -> copy(app, uri, copy, size), "model-import").start();
    }

    /** The trash of a failed import: its row goes. */
    static void dismissImport() {
        if (phase != FAILED) return;
        phase = NONE;
        changed();
    }

    /**
     * The Delete of the note: deletes its original document on its own
     * thread. Then the note goes, or the screen shows that it can't. Ignored
     * while a delete of the document runs or after one deleted it.
     */
    static void deleteOriginal(Context ctx, Original doc) {
        if (!doc.startDelete()) return;
        ContentResolver resolver = ctx.getApplicationContext().getContentResolver();
        new Thread(() -> {
            boolean deleted;
            try {
                deleted = DocumentsContract.deleteDocument(resolver, doc.uri);
            } catch (FileNotFoundException | RuntimeException e) {
                // A revoked grant, a document that is gone, a failing provider.
                Log.w(TAG, "Cannot delete the original of " + doc.model, e);
                deleted = false;
            }
            boolean ok = deleted;
            MAIN.post(() -> originalDeleted(doc, ok));
        }, "delete-original").start();
    }

    private static void originalDeleted(Original doc, boolean ok) {
        if (!ok) {
            doc.deleting = false;
            if (screen != null) screen.onOriginalNotDeleted();
            return;
        }
        if (original == doc) {
            original = null;
            changed();
        }
    }

    /** The checks and the copy, on the import thread; the outcome goes to the main thread. */
    private static void copy(Context app, Uri uri, File copy, long size) {
        int err;
        try {
            List<File> models = new ArrayList<>();
            for (String fileName : ModelStore.importedModels(app)) {
                models.add(new File(copy.getParentFile(), fileName));
            }
            err = checkAndCopy(app.getContentResolver(), uri, copy, size, models);
        } catch (IOException | RuntimeException e) {
            // A revoked grant or a failing provider throws, a full storage too.
            Log.e(TAG, "Model import failed", e);
            err = size > 0 && noSpace(e) ? R.string.models_import_no_space
                    : R.string.models_import_failed;
        }
        if (err != 0) copy.delete();
        int result = err;
        boolean deletable = err == 0 && canDelete(app.getContentResolver(), uri);
        MAIN.post(() -> copied(copy, result, size, deletable));
    }

    /** Whether the provider of a document says it can delete it; false when it can't tell. */
    private static boolean canDelete(ContentResolver resolver, Uri uri) {
        String flags = DocumentsContract.Document.COLUMN_FLAGS;
        try (Cursor c = resolver.query(uri, new String[] {flags}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(flags);
                return idx >= 0
                        && (c.getInt(idx) & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the flags of the picked file", e);
        }
        return false;
    }

    /**
     * Checks that the document is a GGUF model that fits and is none of
     * {@code models}, then copies it to {@code copy}: 0 when all of it is
     * there, else the error string; models_import_duplicate, with
     * {@code duplicate} set, when it is one of them.
     */
    private static int checkAndCopy(ContentResolver resolver, Uri uri, File copy, long size,
            List<File> models) throws IOException {
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) return R.string.models_import_failed;
            header = GgufInfo.read(in);
            if (header == null) return R.string.models_import_bad;
        }
        File same = ModelImport.sameModel(models, size, () -> resolver.openInputStream(uri));
        if (same != null) {
            duplicate = same.getName();
            return R.string.models_import_duplicate;
        }
        if (size > 0 && copy.getParentFile().getUsableSpace() < ModelImport.spaceNeeded(size)) {
            return R.string.models_import_no_space;
        }
        long copied = 0;
        try (InputStream in = resolver.openInputStream(uri);
             FileOutputStream out = new FileOutputStream(copy)) {
            if (in == null) return R.string.models_import_failed;
            byte[] buf = new byte[1024 * 1024];
            int shown = ModelImport.copyPercent(0, size);
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
                copied += read;
                int p = ModelImport.copyPercent(copied, size);
                if (p != shown) {
                    shown = p;
                    MAIN.post(() -> copyProgress(copy, p));
                }
            }
            out.getFD().sync();
        }
        return ModelImport.copyComplete(copied, size) ? 0 : R.string.models_import_failed;
    }

    /** Whether an exception comes from a full storage. */
    private static boolean noSpace(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ErrnoException && ((ErrnoException) t).errno == OsConstants.ENOSPC) {
                return true;
            }
        }
        return false;
    }

    private static void copyProgress(File copy, int p) {
        if (phase != COPYING || copy != part) return;
        percent = p;
        progress();
    }

    /**
     * The end of the copy: a failure shows in the row, a copy goes to its
     * test. A model imported already is not copied: the row goes and the
     * next import starts.
     */
    private static void copied(File copy, int err, long size, boolean deletable) {
        if (phase != COPYING || copy != part) return;
        if (err == R.string.models_import_duplicate) {
            part = null;
            phase = NONE;
            skipped++;
            skippedModel = duplicate;
            changed();
            nextImport();
            return;
        }
        if (err != 0) {
            part = null;
            fail(err, err == R.string.models_import_no_space ? ModelImport.spaceNeeded(size) : 0);
            return;
        }
        pickedDeletable = deletable;
        phase = COPIED;
        // Not queued after a Stop tests: startNext keeps it untested.
        if (!untested) queue.add(part.getPath());
        startNext();
    }

    /**
     * Starts the next test of the queue when none runs. Without the memory for
     * its test a copy becomes the model untested, and a model gets the note
     * "Not enough memory to test". A copy whose test Stop tests dropped
     * becomes the model untested.
     */
    private static void startNext() {
        if (test == null && phase == COPIED && !queue.waits(part.getPath())) keepImport(null, 0);
        String path;
        while ((path = queue.start()) != null) {
            File model = new File(path);
            boolean copy = phase == COPIED && model.equals(part);
            if (!copy && !model.exists()) {
                // Deleted while its test waited.
                queue.end();
            } else if (!enoughMemory(app, model)) {
                queue.end();
                if (copy) {
                    keepImport(null, R.string.model_test_no_memory);
                } else {
                    notes.put(model.getName(), R.string.model_test_no_memory);
                }
            } else {
                if (copy) phase = TESTING;
                startTest(model);
            }
        }
        changed();
    }

    /**
     * Ends the import keeping the copy: it becomes the model, with the result
     * of its test when there is one, and with the red {@code note} (0: none).
     */
    private static void keepImport(ModelInfo result, int note) {
        File copy = part;
        File model = new File(copy.getParentFile(), name);
        part = null;
        if (!copy.renameTo(model)) {
            copy.delete();
            fail(R.string.models_import_failed, 0);
            return;
        }
        // A model imported under the name of an older one gets its own name and result.
        ModelName.of(header, name).write(model);
        File info = ModelInfo.file(model);
        if (result != null) {
            result.write(info);
        } else {
            info.delete();
        }
        if (note != 0) {
            notes.put(name, note);
        } else {
            notes.remove(name);
        }
        reasons.remove(name);
        // The copy is whole: the original may go now.
        original = new Original(name, picked, model.length(), pickedDeletable);
        phase = NONE;
        if (screen != null) screen.onModelImported(name);
        nextImport();
    }

    /**
     * A failed import: its row shows the error until it is dismissed; when
     * more picked files wait, a toast shows it and the next import starts.
     */
    private static void fail(int err, long bytes) {
        phase = FAILED;
        error = err;
        errorBytes = bytes;
        if (!picks.isEmpty()) {
            Toast.makeText(app, name + ": " + importError(app), Toast.LENGTH_LONG).show();
            phase = NONE;
        }
        changed();
        nextImport();
    }

    /** Deletes the copies no import writes, left by an app that was killed. */
    private static void deleteParts(Context ctx) {
        File[] parts = ModelStore.modelsDir(ctx).listFiles(
                (dir, fileName) -> fileName.endsWith(ModelImport.PART));
        if (parts == null) return;
        for (File f : parts) {
            if (!f.delete()) Log.w(TAG, "Cannot delete " + f.getName());
        }
    }

    /** Re-test of an imported model: its test waits for its turn, unless it waits or runs. */
    static void retest(File model) {
        if (!queue.add(model.getPath())) return;
        notes.remove(model.getName());
        reasons.remove(model.getName());
        startNext();
    }

    /** Re-test all models: the test of each imported model waits for its turn. */
    static void retestAll(Context ctx) {
        for (String fileName : ModelStore.importedModels(ctx)) {
            if (!queue.add(new File(ModelStore.modelsDir(ctx), fileName).getPath())) continue;
            notes.remove(fileName);
            reasons.remove(fileName);
        }
        startNext();
    }

    /**
     * Stop tests: the running test stops at its next safe point and its
     * result goes; no test waits any more. A copied import stays, untested;
     * the one that copies and the picked files that wait import untested.
     */
    static void stopTests() {
        if (phase == COPYING) untested = true;
        for (Pick pick : picks) pick.untested = true;
        queue.stop();
        if (test != null) stop();
        startNext();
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

    /**
     * Starts the test of a model with the test audio: the recorded sentences
     * when "My recording" is selected and has any, else the test clip.
     */
    private static void startTest(File model) {
        List<Recording.Clip> clips = Recording.selected(app)
                ? Recording.clips(app) : new ArrayList<>();
        List<File> files = null;
        long stopMs = ModelTest.stopMs(ModelTest.TEST_CLIP_MS);
        references = null;
        if (!clips.isEmpty()) {
            files = new ArrayList<>();
            references = new ArrayList<>();
            for (Recording.Clip clip : clips) {
                files.add(clip.file);
                references.add(clip.reference);
            }
            stopMs = ModelTest.stopMs(Recording.audioMs(clips));
        }
        test = new ModelTest.Run(model.getPath(), SystemClock.elapsedRealtime(), stopMs);
        if (tester == null) tester = new ModelTester();
        MAIN.postDelayed(TICK, TICK_MS);
        tester.start(app, model.getPath(), files);
    }

    /** onModelTestProgress of the native test, on its thread. */
    static void onTestProgress(String path, int percent) {
        long now = SystemClock.elapsedRealtime();
        MAIN.post(() -> {
            // A test given up, or none.
            if (running(path) == null) return;
            // A Stop tests before the native test began was reset by its start.
            if (test.progress(percent, now) || run(path) == null) stop();
            progress();
        });
    }

    /**
     * onModelTestResult of the native test, on its thread or at once on the
     * thread that started it.
     */
    static void onTestResult(String path, String info, String error) {
        // The header of a model that failed gives the reason; read here, off the main thread.
        File model = new File(path);
        boolean failed = error != null && !error.isEmpty() && !ModelTest.isBusy(error);
        GgufInfo header = failed ? GgufInfo.read(model) : null;
        int reason = failed ? ModelTest.loadReason(error, header, model.length()) : 0;
        String type = header != null ? ModelTest.modelType(header) : "";
        MAIN.post(() -> testDone(path, info, error, reason, type));
    }

    /**
     * Ends the running test of {@code path}. The test of an import keeps the
     * copy as the model, or deletes it when the test failed. A Re-test keeps
     * its result, or notes a failure in the row. A busy error, or no result
     * at all, measures nothing and keeps the model, so does a test that Stop
     * tests stopped. A failure shows {@code reason} (a string with the model
     * type {@code type}; 0: none). Then the next test starts.
     */
    private static void testDone(String path, String info, String error, int reason, String type) {
        if (running(path) == null) return;
        String why = reason != 0 ? app.getString(reason, type) : null;
        List<String> refs = references;
        if (endTest()) {
            if (phase == TESTING && new File(path).equals(part)) keepImport(null, 0);
            startNext();
            return;
        }
        boolean noError = error == null || error.isEmpty();
        boolean failed = !noError && !ModelTest.isBusy(error);
        ModelInfo result = noError ? ModelInfo.parse(info) : null;
        if (result != null && refs != null) {
            result = result.scored(Recording.SCRIPT_ID, ModelTest.clipsPercent(refs, result.text));
        }
        File model = new File(path);
        if (phase == TESTING && model.equals(part)) {
            if (failed) {
                part.delete();
                part = null;
                errorReason = why;
                fail(R.string.model_cant_load, 0);
            } else {
                keepImport(result, 0);
            }
            startNext();
            return;
        }
        // A model deleted during its test gets no side files.
        if (model.exists()) {
            if (failed) {
                notes.put(model.getName(), R.string.model_cant_load);
                if (why != null) {
                    reasons.put(model.getName(), why);
                } else {
                    reasons.remove(model.getName());
                }
            } else if (result != null) {
                File file = ModelInfo.file(model);
                ModelInfo.merge(ModelInfo.read(file), result).write(file);
            }
        }
        startNext();
    }

    /** Ends the running test: true when Stop tests stopped it. */
    private static boolean endTest() {
        test = null;
        references = null;
        MAIN.removeCallbacks(TICK);
        return queue.end();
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
            testDone(test.path, "", "", 0, "");
            return;
        }
        if (test.stopNow(now)) stop();
        progress();
        MAIN.postDelayed(TICK, TICK_MS);
    }

    private static void changed() {
        if (screen != null) screen.onModelJobsChanged();
        if (settings != null) settings.onModelJobsChanged();
    }

    private static void progress() {
        if (screen != null) screen.onModelJobProgress();
    }

    /** A picked document to import. */
    static final class Pick {
        final Uri uri;
        final String displayName;
        /** Its size in bytes; -1 when not known. */
        final long size;
        /** Picked before a Stop tests: it imports untested. */
        boolean untested;

        Pick(Uri uri, String displayName, long size) {
            this.uri = uri;
            this.displayName = displayName;
            this.size = size;
        }
    }

    /** The picked document of an import that became a model. */
    static final class Original {
        /** The file name of the model. */
        final String model;
        final Uri uri;
        /** Its size in bytes: the size of the whole copy. */
        final long size;
        /** Whether its provider can delete it. */
        final boolean deletable;
        /** Whether a delete of it runs or deleted it. Main thread only. */
        boolean deleting;

        Original(String model, Uri uri, long size, boolean deletable) {
            this.model = model;
            this.uri = uri;
            this.size = size;
            this.deletable = deletable;
        }

        /** Starts a delete of it: false, with nothing changed, while {@link #deleting}. */
        boolean startDelete() {
            if (deleting) return false;
            deleting = true;
            return true;
        }
    }
}
