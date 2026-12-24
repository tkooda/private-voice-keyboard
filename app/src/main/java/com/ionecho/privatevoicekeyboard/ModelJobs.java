package com.ionecho.privatevoicekeyboard;

import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The model import and the model tests, process-wide, so they survive a
 * restart of MainActivity. One import at a time: the checks and the copy to
 * models/<name>.part, which then becomes the model; the other picked files
 * wait in order. No test starts while a copy runs or waits; once all are
 * done, the tests of the new models join the queue in the order of the
 * cards. One test at a time: Re-tests and import tests wait in one queue,
 * which Stop tests clears. The
 * state lives on the main thread: the copy runs on its own thread, and the
 * native test (ModelTester) of the app process reports here. A test starts
 * whatever screen shows, or none; the screen attaches in onStart and
 * detaches in onStop, the Settings screen too, to follow the changes.
 */
final class ModelJobs {
    private static final String TAG = "ModelJobs";
    /** How often a running test is checked: countdown and watchdog. */
    private static final long TICK_MS = 500;

    /** Phases of the import. */
    static final int NONE = 0;
    static final int COPYING = 1;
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
    /** Keeps the test results by model hash, in order, off the main thread. */
    private static final ExecutorService KEEPER = Executors.newSingleThreadExecutor();
    /** The id of the last test started, for ModelTester. */
    private static long testId;
    /** True from the start of a test until the active model is loaded again. */
    private static boolean unloaded;
    /** The running test, or null. */
    private static ModelTest.Run test;
    /** The native test, made at the first test. */
    private static ModelTester tester;
    /** The reference texts of the clips of the running test; null: the test clip; onTestResult reads them on its thread. */
    private static volatile List<String> references;
    /** The language of {@link #references}, set before them. */
    private static volatile String language = Languages.ENGLISH;
    /** The test audio of the running test ({@link Recording#fingerprint}); "" for the test clip. */
    private static volatile String audio = "";
    /** The fingerprints of the recorded sentences now, each alone; empty for the test clip. */
    private static volatile List<String> audios = new ArrayList<>();
    /** The fingerprints, lengths and reference texts of the sentences the running test runs. */
    private static volatile List<String> ranAudios = new ArrayList<>();
    private static volatile List<Long> ranAudioMs = new ArrayList<>();
    private static volatile List<String> ranReferences = new ArrayList<>();
    /** The fingerprint of the sentences the running test runs. */
    private static volatile String ranAudio = "";
    /** The model paths whose next test runs all sentences: Re-test and Re-test all. */
    private static final Set<String> fresh = new HashSet<>();
    /** Whether something slowed the run of the running test ({@link #slowedNow}). */
    private static volatile boolean disturbed;
    /** The process CPU time in ms at the first progress of the running test; -1 before it. */
    private static volatile long runCpuMs = -1;
    /** The red note of a model row by model file name: a test that could not run or failed. */
    private static final Map<String, Integer> notes = new HashMap<>();
    /** The reason under the note "Can't load this model" by model file name. */
    private static final Map<String, String> reasons = new HashMap<>();
    /** The file names of the models imported since the copies began whose tests join the queue after them. */
    private static final List<String> copiedImports = new ArrayList<>();

    private static int phase = NONE;
    /** The name of the import row: the stored file name, or the picked name when it is not one. */
    private static String name = "";
    /** The copy, until it becomes the model; null when there is none. */
    private static File part;
    /** The GGUF header of the copy, read by its checks; null before them. */
    private static GgufInfo header;
    /** The file name of the model with the same bytes as the picked file, found by its checks. */
    private static String duplicate;
    /** The SHA-256 (hex) of the copy, hashed while it is copied; null before. */
    private static String copiedHash;
    /** The kept result of a model with the bytes of the copy, read after it; null when none. */
    private static ModelInfo kept;
    /** Whether the import goes untested: it was picked before a Stop tests. */
    private static boolean untested;
    /** The picked files whose import waits, in order. */
    private static final List<Pick> picks = new ArrayList<>();
    /** The picked documents whose grants are taken now, before they wait as picks. */
    private static final List<Uri> reading = new ArrayList<>();
    /** The picked files skipped as imported already since the imports began, and the last one. */
    private static int skipped;
    private static String skippedModel;
    /** The percent of the copy; -1 when the size is not known. */
    private static int percent = -1;
    /** The error string of a failed import, and the size it names (0 = none). */
    private static int error;
    private static long errorBytes;
    /** The picked document of the import, and whether its provider can delete it. */
    private static Uri picked;
    private static boolean pickedDeletable;
    /**
     * The notes under the rows of imported models, by model file name: the
     * original may be deleted. A note goes when its original or its model is
     * deleted, or the original is gone; kept in {@link #ORIGINALS_FILE}.
     */
    private static final Map<String, Original> originals = new HashMap<>();
    private static final String ORIGINALS_FILE = "originals";

    private ModelJobs() {}

    /** App.onCreate: the context of the tests. */
    static void init(Context context) {
        app = context.getApplicationContext();
        for (String line : ModelStore.readConfig(app, ORIGINALS_FILE).split("\n")) {
            String[] f = Original.fields(line);
            if (f == null) continue;
            originals.put(f[0], new Original(f[0], Uri.parse(f[3]), Long.parseLong(f[1]),
                    f[2].equals("1")));
        }
    }

    /** Writes the notes of the originals and gives up the grants no note or import needs. */
    private static void saveOriginals() {
        StringBuilder sb = new StringBuilder();
        for (Original doc : originals.values()) sb.append(doc.line()).append('\n');
        ModelStore.writeConfig(app, ORIGINALS_FILE, sb.toString());
        releaseUnused();
    }

    /** Gives up the kept grants of documents that no note, waiting pick or import needs. */
    private static void releaseUnused() {
        ContentResolver resolver = app.getContentResolver();
        List<Uri> used = new ArrayList<>();
        for (Original doc : originals.values()) used.add(doc.uri);
        for (Pick pick : picks) used.add(pick.uri);
        used.addAll(reading);
        if (importing()) used.add(picked);
        for (UriPermission perm : resolver.getPersistedUriPermissions()) {
            if (used.contains(perm.getUri())) continue;
            try {
                resolver.releasePersistableUriPermission(perm.getUri(),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | (perm.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                                        : 0));
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot release the grant of " + perm.getUri(), e);
            }
        }
    }

    /**
     * Drops the notes whose original is gone or may no longer be read,
     * checked on its own thread.
     */
    private static void dropGoneOriginals() {
        List<Original> docs = new ArrayList<>(originals.values());
        if (docs.isEmpty()) {
            releaseUnused();
            return;
        }
        ContentResolver resolver = app.getContentResolver();
        new Thread(() -> {
            List<Original> gone = new ArrayList<>();
            for (Original doc : docs) {
                if (!exists(resolver, doc.uri)) gone.add(doc);
            }
            MAIN.post(() -> {
                for (Original doc : gone) {
                    if (originals.get(doc.model) == doc && !doc.deleting) originals.remove(doc.model);
                }
                saveOriginals();
                if (!gone.isEmpty()) changed();
            });
        }, "check-originals").start();
    }

    /** Whether the provider of a document still has it and lets this app read it. */
    private static boolean exists(ContentResolver resolver, Uri uri) {
        String id = DocumentsContract.Document.COLUMN_DOCUMENT_ID;
        try (Cursor c = resolver.query(uri, new String[] {id}, null, null, null)) {
            return c != null && c.moveToFirst();
        } catch (RuntimeException e) {
            // A revoked grant, a document that is gone, a failing provider.
            return false;
        }
    }

    /** The screen shows: it follows the changes. */
    static void attach(MainActivity activity) {
        screen = activity;
        if (!importing()) deleteParts(activity);
        dropGoneOriginals();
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

    /** A deleted model loses its notes, and its test stops or waits no more. */
    static void modelDeleted(String fileName) {
        skip(new File(ModelStore.modelsDir(app), fileName).getPath());
        notes.remove(fileName);
        reasons.remove(fileName);
        if (originals.remove(fileName) != null) saveOriginals();
    }

    /** The note of the original document under the row of a model, or null. */
    static Original original(String fileName) {
        return originals.get(fileName);
    }

    /** The Dismiss of the note: the note goes and the original stays; it does not come back. */
    static void dismissOriginal(Original doc) {
        if (originals.get(doc.model) != doc) return;
        originals.remove(doc.model);
        saveOriginals();
        changed();
    }

    /** The phase of the import; NONE when there is no import row. */
    static int phase() {
        return phase;
    }

    /** Whether an import runs; more picked files wait meanwhile. */
    static boolean importing() {
        return phase == COPYING;
    }

    static String importName() {
        return name;
    }

    /** The percent of the copy; -1 when the size is not known. */
    static int importPercent() {
        return percent;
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
        for (Pick pick : list) reading.remove(pick.uri);
        picks.addAll(list);
        nextImport();
        if (!picks.isEmpty()) changed(); // their rows show at once
    }

    /** Keeps the grants of picked documents taken off the main thread until startImports. */
    static void keepGrants(List<Uri> uris) {
        reading.addAll(uris);
    }

    /** The picked files whose import waits, in order. */
    static List<Pick> waitingImports() {
        return new ArrayList<>(picks);
    }

    /**
     * Starts the import of the next picked file when none runs. When none
     * waits either, the tests of the copied models join the queue in the
     * order of the cards, and a toast tells the files skipped as imported
     * already; for one, the screen shows its model.
     */
    private static void nextImport() {
        if (importing()) return;
        if (!picks.isEmpty()) {
            Pick pick = picks.remove(0);
            untested = pick.untested;
            startImport(pick.uri, pick.displayName, pick.size);
            return;
        }
        for (String fileName : TestQueue.inOrder(MainActivity.cardOrder(app), copiedImports)) {
            String path = new File(ModelStore.modelsDir(app), fileName).getPath();
            queue.add(path);
        }
        copiedImports.clear();
        startNext();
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
        if (originals.get(doc.model) == doc) {
            originals.remove(doc.model);
            saveOriginals();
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
        boolean deletable = (err == 0 || err == R.string.models_import_duplicate)
                && canDelete(app.getContentResolver(), uri);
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
        copiedHash = null;
        kept = null;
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
            MessageDigest digest = ModelImport.sha256();
            byte[] buf = new byte[1024 * 1024];
            int shown = ModelImport.copyPercent(0, size);
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
                digest.update(buf, 0, read);
                copied += read;
                int p = ModelImport.copyPercent(copied, size);
                if (p != shown) {
                    shown = p;
                    MAIN.post(() -> copyProgress(copy, p));
                }
            }
            out.getFD().sync();
            copiedHash = ModelImport.hex(digest.digest());
        }
        if (!ModelImport.copyComplete(copied, size)) return R.string.models_import_failed;
        kept = ModelInfo.read(ModelInfo.keptFile(app.getFilesDir(), copiedHash));
        return 0;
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
     * The end of the copy: a failure shows in the row, a copy becomes the
     * model and its test waits for the end of the copies. A model imported
     * already is not copied: the row goes and the next import starts.
     */
    private static void copied(File copy, int err, long size, boolean deletable) {
        if (phase != COPYING || copy != part) return;
        if (err == R.string.models_import_duplicate) {
            part = null;
            phase = NONE;
            skipped++;
            skippedModel = duplicate;
            // The original has the bytes of that model: it may go too.
            File model = new File(copy.getParentFile(), duplicate);
            originals.put(duplicate, new Original(duplicate, picked, model.length(), deletable));
            saveOriginals();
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
        // Not tested after a Stop tests, nor with a kept result of the test audio now.
        if (!untested && !ModelInfo.onAudio(kept, Recording.testAudio(app))) {
            copiedImports.add(name);
        }
        keepImport();
    }

    /**
     * Starts the next test of the queue when none runs and no copy runs or
     * waits. Without the memory for its test a model gets the note "Not
     * enough memory to test". When no test runs any more after one, the
     * active model loads again.
     */
    private static void startNext() {
        String path;
        while (!importing() && picks.isEmpty() && (path = queue.start()) != null) {
            File model = new File(path);
            if (!model.exists()) {
                // Deleted while its test waited.
                queue.end();
            } else if (!enoughMemory(app, model)) {
                queue.end();
                notes.put(model.getName(), R.string.model_test_no_memory);
            } else if (!startTest(model)) {
                queue.end();
            }
        }
        // After the last test only: the tests of a queue load their own models.
        if (test == null && unloaded) {
            unloaded = false;
            tester.loadActiveModelNative(app);
        }
        changed();
    }

    /** Ends the import keeping the copy: it becomes the model, untested. */
    private static void keepImport() {
        File copy = part;
        File model = new File(copy.getParentFile(), name);
        part = null;
        // A test of the older file of that name stops: its result is not this file's.
        if (queue.skip(model.getPath()) && test != null) stop();
        if (!copy.renameTo(model)) {
            copy.delete();
            fail(R.string.models_import_failed, 0);
            return;
        }
        // A model imported under the name of an older one gets its own name and result.
        ModelName.of(header, name).write(model);
        TextRules.writeFile(ModelImport.hashFile(model), copiedHash);
        // The kept result of the same file shows at once; else none.
        if (kept != null) {
            kept.write(ModelInfo.file(model));
        } else {
            ModelInfo.file(model).delete();
        }
        notes.remove(name);
        reasons.remove(name);
        // The copy is whole: the original may go now.
        originals.put(name, new Original(name, picked, model.length(), pickedDeletable));
        saveOriginals();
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
        fresh.add(model.getPath());
        if (!queue.add(model.getPath())) return;
        notes.remove(model.getName());
        reasons.remove(model.getName());
        startNext();
    }

    /**
     * Re-test all models: the test of each imported model waits for its
     * turn, in the order of the cards ({@link MainActivity#cardOrder}).
     */
    static void retestAll(Context ctx) {
        List<String> fileNames = MainActivity.cardOrder(ctx);
        for (String fileName : fileNames) {
            fresh.add(new File(ModelStore.modelsDir(ctx), fileName).getPath());
        }
        retest(ctx, fileNames);
    }

    /** Test missing: {@link #retestAll} of the models of {@link #missing} only. */
    static void testMissing(Context ctx) {
        retest(ctx, missing(ctx));
    }

    /**
     * The models without a clean result now ({@link ModelTest#missing}), in
     * the order of the cards.
     */
    static List<String> missing(Context ctx) {
        String audio = Recording.testAudio(ctx);
        List<String> out = new ArrayList<>();
        for (String fileName : MainActivity.cardOrder(ctx)) {
            ModelInfo info = ModelInfo.read(ModelInfo.file(
                    new File(ModelStore.modelsDir(ctx), fileName)));
            if (ModelTest.missing(info, note(fileName) != 0, audio)) out.add(fileName);
        }
        return out;
    }

    /** The tests of the models {@code fileNames} wait for their turn, in that order. */
    private static void retest(Context ctx, List<String> fileNames) {
        for (String fileName : fileNames) {
            if (!queue.add(new File(ModelStore.modelsDir(ctx), fileName).getPath())) continue;
            notes.remove(fileName);
            reasons.remove(fileName);
        }
        startNext();
    }

    /**
     * Stop tests: the running test stops at its next safe point and its
     * result goes; no test waits any more. The copied imports stay,
     * untested; the one that copies and the picked files that wait import
     * untested.
     */
    static void stopTests() {
        if (phase == COPYING) untested = true;
        for (Pick pick : picks) pick.untested = true;
        copiedImports.clear();
        fresh.clear();
        queue.stop();
        if (test != null) stop();
        startNext();
    }

    /**
     * Drops the test of the model file at {@code path}: it waits no more,
     * or it stops as by Stop tests and its result goes; the next test starts.
     */
    static void skip(String path) {
        copiedImports.remove(new File(path).getName());
        fresh.remove(path);
        if (queue.skip(path) && test != null) stop();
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

    /** The active model, still loaded, is unloaded for the test: its memory counts as free. */
    private static boolean enoughMemory(Context ctx, File model) {
        ActivityManager.MemoryInfo info = memoryInfo(ctx);
        if (info == null) return true;
        String active = ModelStore.activeModel(ctx);
        long freed = !active.isEmpty() && ModelTester.activeModelLoadedNative()
                ? new File(ModelStore.modelsDir(ctx), active).length() : 0;
        return ModelTest.enoughMemory(info.availMem + freed, model.length());
    }

    /**
     * Starts the test of a model with the test audio: the recorded sentences
     * when "My recording" is selected and has any, else the test clip. Of
     * the recorded sentences it runs those without a clean part
     * ({@link ModelInfo#pending}), all after a Re-test; with a clean part for
     * each it keeps their sum and runs none: false then.
     */
    private static boolean startTest(File model) {
        List<Recording.Clip> clips = Recording.selected(app)
                ? Recording.clips(app) : new ArrayList<>();
        String script = Recording.scriptId(app);
        List<File> files = null;
        long audioMs = ModelTest.TEST_CLIP_MS;
        boolean full = fresh.remove(model.getPath());
        ModelInfo info = ModelInfo.read(ModelInfo.file(model));
        String all = Recording.fingerprint(script, clips);
        language = Recording.language(script);
        references = null;
        List<String> each = new ArrayList<>();
        List<Recording.Clip> ran = new ArrayList<>();
        if (!clips.isEmpty()) {
            List<String> refs = new ArrayList<>();
            for (Recording.Clip clip : clips) {
                each.add(Recording.fingerprint(script, Collections.singletonList(clip)));
                refs.add(clip.reference);
            }
            List<Integer> pending = ModelInfo.pending(info, each);
            if (!full && pending.isEmpty() && !(info != null && info.audio.equals(all))) {
                // A clean part for each sentence: their sum is the result.
                ModelInfo sum = ModelInfo.combine(info, null, each, all, all);
                if (sum != null) {
                    sum = sum.scored(all, ModelTest.clipsPercent(language, refs, sum.text));
                    sum.write(ModelInfo.file(model));
                    keepResult(model, sum);
                    return false;
                }
            }
            if (full || pending.isEmpty()) {
                ran.addAll(clips);
            } else {
                for (int i : pending) ran.add(clips.get(i));
            }
            files = new ArrayList<>();
            List<String> runAudios = new ArrayList<>();
            List<Long> runMs = new ArrayList<>();
            List<String> runRefs = new ArrayList<>();
            for (Recording.Clip clip : ran) {
                files.add(clip.file);
                runAudios.add(each.get(clips.indexOf(clip)));
                runMs.add(Recording.audioMs(Collections.singletonList(clip)));
                runRefs.add(clip.reference);
            }
            references = refs;
            ranAudios = runAudios;
            ranAudioMs = runMs;
            ranReferences = runRefs;
            // The countdown and the watchdog count the audio that runs.
            audioMs = Recording.audioMs(ran);
        }
        audios = each;
        audio = all;
        ranAudio = Recording.fingerprint(script, ran);
        disturbed = false;
        runCpuMs = -1;
        // The countdown expects the measured speed, else the estimate of the card.
        double times = info != null ? info.times() : 0;
        if (!(times > 0) && screen != null) times = screen.speedEstimate(model);
        test = new ModelTest.Run(model.getPath(), SystemClock.elapsedRealtime(), audioMs, times);
        if (tester == null) tester = new ModelTester();
        unloaded = true;
        MAIN.postDelayed(TICK, TICK_MS);
        tester.start(app, ++testId, model.getPath(), files);
        return true;
    }

    /** onModelTestProgress of the native test, on its thread. */
    static void onTestProgress(String path, int percent) {
        long now = SystemClock.elapsedRealtime();
        // The run starts at its first progress, after the load of the model.
        if (runCpuMs < 0) runCpuMs = Process.getElapsedCpuTime();
        MAIN.post(() -> {
            // A test given up, or none.
            if (running(path) == null) return;
            test.progress(percent, now);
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
        boolean failed = error != null && !error.isEmpty() && ModelTest.failNote(error) == 0;
        GgufInfo header = failed ? GgufInfo.read(model) : null;
        int reason = failed ? ModelTest.loadReason(error, header, model.length()) : 0;
        String type = header != null ? ModelTest.modelType(header) : "";
        // The result of My recording, its parts and accuracy, here too: scoring is
        // slow. The state of the test was set before it started; a result of
        // another test is dropped by testDone.
        List<String> refs = references;
        String lang = language;
        ModelInfo parsed = refs != null && (error == null || error.isEmpty())
                ? ModelInfo.parse(info) : null;
        long cpuStart = runCpuMs;
        long cpuMs = cpuStart >= 0 ? Process.getElapsedCpuTime() - cpuStart : -1;
        ModelInfo combined = null;
        if (parsed != null) {
            // Each sentence of this run keeps the RAM and slowdown of this run.
            ModelInfo run = parsed.testedAt(System.currentTimeMillis());
            if (disturbed || ModelTest.cpuStarved(cpuMs, run.runMs, run.threads)) {
                run = run.disturbed();
            }
            String all = audio;
            combined = ModelInfo.combine(ModelInfo.read(ModelInfo.file(model)),
                    run.split(ranAudios, ranAudioMs), audios, all, ranAudio);
            List<String> scoredRefs = combined.audio.equals(all) ? refs : ranReferences;
            combined = combined.scored(combined.audio,
                    ModelTest.clipsPercent(lang, scoredRefs, combined.text));
        }
        ModelInfo result = combined;
        MAIN.post(() -> testDone(path, info, error, reason, type, result, cpuMs));
    }

    /**
     * Ends the running test of {@code path}. A test keeps
     * its result, or notes a failure in the row. A test that found the
     * test before still running waits first and runs again. A busy error,
     * the watchdog (noted in tick) or unreadable test audio measures nothing and keeps the model and its
     * result with the note "Test failed (...)"; a test that Stop tests
     * stopped, or no result at all, keeps them with no note. A failure shows
     * {@code reason} (a string with the model type {@code type}; 0: none).
     * {@code combined}: the result of My recording (onTestResult), else null.
     * Then the next test starts.
     */
    private static void testDone(String path, String info, String error, int reason, String type,
            ModelInfo combined, long cpuMs) {
        if (running(path) == null) return;
        if (ModelTest.TEST_RUNNING.equals(error)) {
            // The test before still ends natively: this one waits first and runs then.
            queue.retry();
            endTest();
            MAIN.postDelayed(ModelJobs::startNext, TICK_MS);
            return;
        }
        String why = reason != 0 ? app.getString(reason, type) : null;
        boolean slowed = disturbed;
        if (endTest()) {
            startNext();
            return;
        }
        boolean noError = error == null || error.isEmpty();
        int failNote = ModelTest.failNote(error);
        boolean failed = !noError && failNote == 0;
        ModelInfo result = noError ? ModelInfo.parse(info) : null;
        if (result != null) result = result.testedAt(System.currentTimeMillis());
        // Something slowed the run, or it got too little CPU: its speed shows with "~".
        if (result != null
                && (slowed || ModelTest.cpuStarved(cpuMs, result.runMs, result.threads))) {
            result = result.disturbed();
        }
        File model = new File(path);
        // A model deleted during its test gets no side files.
        if (model.exists()) {
            if (failed) {
                notes.put(model.getName(), R.string.model_cant_load);
                if (why != null) {
                    reasons.put(model.getName(), why);
                } else {
                    reasons.remove(model.getName());
                }
            } else if (failNote != 0) {
                notes.put(model.getName(), failNote);
                reasons.remove(model.getName());
            } else if (result != null) {
                File file = ModelInfo.file(model);
                ModelInfo merged = combined != null ? combined
                        : ModelInfo.merge(ModelInfo.read(file), result);
                merged.write(file);
                keepResult(model, merged);
            }
        }
        startNext();
    }

    /**
     * Keeps a test result by the SHA-256 of its model, in filesDir, for an
     * import of the same file after the model goes. A model imported before
     * the hashes is hashed now, once.
     */
    private static void keepResult(File model, ModelInfo info) {
        File filesDir = app.getFilesDir();
        KEEPER.execute(() -> {
            try {
                File file = ModelInfo.keptFile(filesDir, ModelImport.modelHash(model));
                file.getParentFile().mkdirs();
                info.write(file);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "Cannot keep the result of " + model.getName(), e);
            }
        });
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
        if (tester != null) tester.cancelModelTestNative(testId);
    }

    /** The countdown, the watchdog and the check for a slowed run. */
    private static void tick() {
        if (test == null) return;
        long now = SystemClock.elapsedRealtime();
        if (test.timedOut(now)) {
            Log.w(TAG, "No model test result in time: " + test.path);
            // The native test may still run: the next starts once it ends.
            File model = new File(test.path);
            if (queue.skip(test.path) && model.exists()) {
                notes.put(model.getName(), R.string.model_test_timeout);
                reasons.remove(model.getName());
            }
            stop();
            changed();
            return;
        }
        if (runCpuMs >= 0 && !disturbed && slowedNow()) disturbed = true;
        progress();
        MAIN.postDelayed(TICK, TICK_MS);
    }

    /**
     * Whether something slows a test now: the app is in the background, the
     * screen is off, the device is hot (moderate thermal status or above) or
     * the battery saver is on.
     */
    private static boolean slowedNow() {
        if (!App.inForeground()) return true;
        try {
            PowerManager power = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (power == null) return false;
            if (!power.isInteractive() || power.isPowerSaveMode()) return true;
            return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    && power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the power state", e);
            return false;
        }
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

    /** The picked document of an import that became a model, or that has the bytes of one. */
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

        /** Its line in {@link ModelJobs#ORIGINALS_FILE}: model, size, deletable, URI, tab-separated. */
        String line() {
            return line(model, size, deletable, uri.toString());
        }

        static String line(String model, long size, boolean deletable, String uri) {
            return model + "\t" + size + "\t" + (deletable ? "1" : "0") + "\t" + uri;
        }

        /** The model, size, deletable flag and URI of a {@link #line}, or null if it is not one. */
        static String[] fields(String line) {
            String[] f = line.split("\t", -1);
            if (f.length != 4 || f[0].isEmpty() || f[3].isEmpty()) return null;
            if (!f[2].equals("0") && !f[2].equals("1")) return null;
            try {
                Long.parseLong(f[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            return f;
        }

        /** Starts a delete of it: false, with nothing changed, while {@link #deleting}. */
        boolean startDelete() {
            if (deleting) return false;
            deleting = true;
            return true;
        }
    }
}
