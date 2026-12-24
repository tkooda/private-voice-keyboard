package com.ionecho.privatevoicekeyboard;

import android.animation.ObjectAnimator;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.LeadingMarginSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private static final int PERM_REQ_CODE = 101;
    // Android showed a mic rationale before the last request (see SetupState.micBlockedAfterDenial).
    private boolean micRationaleBefore;
    private static final int REQ_PICK_MODEL = 301;
    // Setup markers in filesDir.
    private static final String MIC_BLOCKED = "mic_blocked";
    // Saved state key: micRationaleBefore must survive a recreation while
    // the permission dialog shows.
    private static final String MIC_RATIONALE_BEFORE = "mic_rationale_before";
    private static final String VOICE_SKIPPED = "setup_voice_skipped";
    private static final String SETUP_HIDDEN = "setup_hidden";
    /** The default speech recognition service, a Settings.Secure key Android does not publish. */
    private static final String VOICE_RECOGNITION_SERVICE = "voice_recognition_service";
    /** The reference texts of the clips of the test clip of the model test, one per line (assets). */
    private static final String TEST_CLIP_TEXT = "bench_clip.txt";

    /** The line, the details and the title of each Setup step, in step order. */
    private static final int[] STEP_LINES = {R.id.step_model, R.id.step_import, R.id.step_mic,
            R.id.step_keyboard_on, R.id.step_voice};
    private static final int[] STEP_DETAILS = {R.id.step_model_details, R.id.step_import_details,
            R.id.step_mic_details, R.id.step_keyboard_on_details, R.id.step_voice_details};
    private static final int[] STEP_TITLES = {R.string.setup_model, R.string.setup_import,
            R.string.setup_mic, R.string.setup_keyboard_on, R.string.setup_voice};

    static {
        try {
            System.loadLibrary("c++_shared");
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "Failed to load c++_shared", e);
        }
        System.loadLibrary("private_voice_keyboard");
    }

    private SetupState setup;
    private LinearLayout modelList;
    private Button importButton;
    /** The file names of the models whose details are shown. */
    private final Set<String> expanded = new HashSet<>();
    /** Whether a thread reads the names of models imported before names were kept. */
    private boolean naming;
    /** The model file names in card order; null: sorted at the next list. */
    private List<String> order;
    /** The card order the list last showed, or null: Re-test all models follows it. */
    private static List<String> shownOrder;
    /** Whether the file picker of Import shows: its return keeps the card order. */
    private boolean picking;
    /** Whether Settings shows: its return sorts the cards even while tests run. */
    private boolean inSettings;
    /** The tag of the import row; a model row has its model file. */
    private static final Object IMPORT_ROW = new Object();
    /** The reference texts of the clips of the test clip, once read. */
    private static List<String> clipTexts;
    /** True while the speed score runs for "Download other models". */
    private boolean checkingSpeed;
    /** The scored test results of the models by model file path; main thread only. */
    private static final Map<String, Result> results = new HashMap<>();
    /** Whether a thread of this screen scores test results for {@link #results}. */
    private boolean scoring;
    /** The test audio now ({@link Recording#testAudio}), read at each list. */
    private String testAudio = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            micRationaleBefore = savedInstanceState.getBoolean(MIC_RATIONALE_BEFORE);
        }
        setContentView(R.layout.activity_main);

        modelList = findViewById(R.id.model_list);
        importButton = findViewById(R.id.btn_import);
        importButton.setOnClickListener(v -> pickModelFile());

        findViewById(R.id.btn_settings).setOnClickListener(v -> {
            try {
                startActivity(new Intent(this, SettingsActivity.class));
                inSettings = true;
            } catch (ActivityNotFoundException e) {
                Log.w(TAG, "Cannot open the settings", e);
            }
        });

        initSetupCard();

        // Initial check
        updateSetup();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // The cards are sorted when the screen opens, but not on the return
        // from the file picker or while imports or tests run: the cards must
        // not move meanwhile. The return from Settings sorts them while tests
        // run, but not while imports run.
        if (!picking && !ModelJobs.importing() && ModelJobs.waitingImports().isEmpty()
                && (inSettings || !ModelJobs.busy())) {
            order = null;
        }
        picking = false;
        inSettings = false;
        // The model tests outlive this activity: their changes come here while it shows.
        ModelJobs.attach(this);
    }

    @Override
    protected void onStop() {
        ModelJobs.detach(this);
        // The Try it box starts empty at each use: clear it when the screen leaves view.
        TextView tryIt = findViewById(android.R.id.content).findViewWithTag("try_it");
        // Also drop its focus, so the keyboard does not open (and record) on return.
        if (tryIt != null) {
            tryIt.setText("");
            tryIt.clearFocus();
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Re-check on return from settings or a test run.
        updateSetup();
        refreshList();
        // (Re)load the engine: on first start, and after models were added or
        // removed. Reports "Ready" right away if it is already loaded.
        initNative(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // A dialog over this screen gives the focus back on close
        // without onResume.
        if (hasFocus) updateSetup();
    }

    // --- Setup card ---------------------------------------------------------

    /** The numbers and titles of the steps, and the actions of their buttons. */
    private void initSetupCard() {
        for (int i = 0; i < SetupState.STEPS; i++) {
            View line = findViewById(STEP_LINES[i]);
            ((TextView) line.findViewById(R.id.step_number)).setText(String.valueOf(i + 1));
            ((TextView) line.findViewById(R.id.step_title)).setText(STEP_TITLES[i]);
        }
        findViewById(R.id.btn_setup_download).setOnClickListener(v ->
                openUrl(ModelStore.RECOMMENDED_URL));
        findViewById(R.id.btn_setup_other_models).setOnClickListener(v -> openOtherModels());
        findViewById(R.id.btn_setup_import).setOnClickListener(v -> pickModelFile());
        findViewById(R.id.btn_other_models).setOnClickListener(v -> openOtherModels());
        findViewById(R.id.btn_setup_mic).setOnClickListener(v -> {
            if (setup != null && setup.micBlocked) {
                openSettings(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null)));
            } else {
                checkAndRequestPermissions();
            }
        });
        findViewById(R.id.btn_setup_keyboard_on).setOnClickListener(v ->
                openSettings(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        findViewById(R.id.btn_setup_voice).setOnClickListener(v -> openVoiceInputSettings());
        findViewById(R.id.btn_test_voice).setOnClickListener(v -> VoiceInputHelp.launchTest(this));
        findViewById(R.id.btn_setup_skip).setOnClickListener(v ->
                setSetupMarker(VOICE_SKIPPED, true));
        View voiceLine = findViewById(R.id.step_voice);
        voiceLine.findViewById(R.id.step_skipped).setOnClickListener(v ->
                setSetupMarker(VOICE_SKIPPED, false));
        voiceLine.findViewById(R.id.step_try).setOnClickListener(v ->
                VoiceInputHelp.launchTest(this));
        voiceLine.findViewById(R.id.step_help).setOnClickListener(v ->
                VoiceInputHelp.showHelp(this));
        findViewById(R.id.btn_setup_hide).setOnClickListener(v ->
                setSetupMarker(SETUP_HIDDEN, true));
    }

    private void setSetupMarker(String marker, boolean present) {
        ModelStore.setMarker(this, marker, present);
        updateSetup();
    }

    /** Checks every step again and shows the result in the Setup card. */
    private void updateSetup() {
        boolean micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (micGranted && ModelStore.hasMarker(this, MIC_BLOCKED)) {
            ModelStore.setMarker(this, MIC_BLOCKED, false);
        }
        setup = new SetupState(ModelStore.hasAnyModel(this), micGranted,
                ModelStore.hasMarker(this, MIC_BLOCKED), isKeyboardEnabled(), isVoiceInputDefault(),
                ModelStore.hasMarker(this, VOICE_SKIPPED), ModelStore.hasMarker(this, SETUP_HIDDEN));

        findViewById(R.id.card_setup).setVisibility(
                setup.card == SetupState.CARD_HIDDEN ? View.GONE : View.VISIBLE);
        findViewById(R.id.setup_complete).setVisibility(
                setup.card == SetupState.CARD_COMPLETE ? View.VISIBLE : View.GONE);
        findViewById(R.id.setup_steps).setVisibility(
                setup.card == SetupState.CARD_STEPS ? View.VISIBLE : View.GONE);
        findViewById(R.id.card_try_it).setVisibility(setup.tryIt ? View.VISIBLE : View.GONE);
        int models = SetupState.showModels(ModelStore.hasAnyModel(this),
                ModelJobs.phase() != ModelJobs.NONE) ? View.VISIBLE : View.GONE;
        findViewById(R.id.card_models).setVisibility(models);
        importButton.setVisibility(models);
        for (int i = 0; i < SetupState.STEPS; i++) {
            showStep(i, setup.step(i));
        }

        findViewById(R.id.step_keyboard_on_note).setVisibility(
                setup.step(SetupState.KEYBOARD) == SetupState.DONE ? View.VISIBLE : View.GONE);
        View voiceLine = findViewById(R.id.step_voice);
        int voice = setup.step(SetupState.VOICE);
        findViewById(R.id.btn_other_models).setVisibility(
                setup.step(0) == SetupState.DONE ? View.VISIBLE : View.GONE);
        voiceLine.findViewById(R.id.step_help).setVisibility(
                voice == SetupState.CURRENT ? View.VISIBLE : View.GONE);
        voiceLine.findViewById(R.id.step_try).setVisibility(
                voice == SetupState.DONE ? View.VISIBLE : View.GONE);
        voiceLine.findViewById(R.id.step_skipped).setVisibility(
                voice == SetupState.SKIPPED ? View.VISIBLE : View.GONE);

        // Once blocked, only the app's Android permission page can allow the mic.
        TextView micText = findViewById(R.id.text_setup_mic);
        micText.setText(setup.micBlocked ? R.string.setup_mic_blocked : R.string.setup_mic_desc);
        micText.setTextColor(themeColor(setup.micBlocked
                ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        ((Button) findViewById(R.id.btn_setup_mic)).setText(
                setup.micBlocked ? R.string.setup_open_settings : R.string.setup_allow);
    }

    /**
     * A done step shows a check; the current one a blue number, a bold title
     * and its details; a later or skipped one a grey number.
     */
    private void showStep(int index, int state) {
        View line = findViewById(STEP_LINES[index]);
        TextView number = line.findViewById(R.id.step_number);
        TextView title = line.findViewById(R.id.step_title);
        boolean done = state == SetupState.DONE;
        boolean current = state == SetupState.CURRENT;
        number.setVisibility(done ? View.GONE : View.VISIBLE);
        line.findViewById(R.id.step_check).setVisibility(done ? View.VISIBLE : View.GONE);
        number.setBackgroundTintList(ColorStateList.valueOf(themeColor(current
                ? com.google.android.material.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorOutline)));
        number.setTextColor(themeColor(current
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorSurface));
        title.setTextColor(themeColor(current
                ? com.google.android.material.R.attr.colorOnSurface
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        title.setTypeface(null, current ? Typeface.BOLD : Typeface.NORMAL);
        findViewById(STEP_DETAILS[index]).setVisibility(current ? View.VISIBLE : View.GONE);
    }

    /** Step 4: this keyboard is in the list of enabled keyboards. */
    private boolean isKeyboardEnabled() {
        try {
            return RecognizeActivity.isKeyboard(this, getPackageName());
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the enabled keyboards", e);
            return false;
        }
    }

    /**
     * Step 5: mic buttons in other apps use this app. Apps either fire
     * RECOGNIZE_SPEECH, which RecognizeActivity handles, or call the default
     * recognition service, which "Set up" lets the user choose; either one
     * being ours counts.
     */
    private boolean isVoiceInputDefault() {
        return isOurAppDefaultRecognizer()
                || isOurComponent(secureSetting(VOICE_RECOGNITION_SERVICE));
    }

    /** True if our RecognizeActivity is what RECOGNIZE_SPEECH resolves to. */
    private boolean isOurAppDefaultRecognizer() {
        try {
            Intent recog = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            ResolveInfo resolved = getPackageManager()
                    .resolveActivity(recog, PackageManager.MATCH_DEFAULT_ONLY);
            return resolved != null && resolved.activityInfo != null
                    && getPackageName().equals(resolved.activityInfo.packageName);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot resolve RECOGNIZE_SPEECH", e);
            return false;
        }
    }

    /** A Settings.Secure value, or null if it can't be read. */
    private String secureSetting(String name) {
        try {
            return Settings.Secure.getString(getContentResolver(), name);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read " + name, e);
            return null;
        }
    }

    /** True if a flattened component name ("package/class") is in this app. */
    private boolean isOurComponent(String flattened) {
        ComponentName name = flattened == null ? null : ComponentName.unflattenFromString(flattened);
        return name != null && getPackageName().equals(name.getPackageName());
    }

    /**
     * Step 5 "Set up": the screen that holds the Voice input list, with a hint
     * that says where to tap, else the keyboard settings, else the help. On
     * Android 13+ the list is under Languages > Speech; VOICE_INPUT_SETTINGS
     * opens the assistant screen without it there.
     */
    private void openVoiceInputSettings() {
        boolean languages = Build.VERSION.SDK_INT >= 33;
        TextView hint = findViewById(R.id.text_setup_voice_hint);
        if (tryStart(new Intent(languages ? "android.settings.LANGUAGE_SETTINGS"
                : Settings.ACTION_VOICE_INPUT_SETTINGS))) {
            hint.setText(languages ? R.string.setup_voice_hint : R.string.setup_voice_hint_old);
            hint.setVisibility(View.VISIBLE);
        } else if (!tryStart(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))) {
            VoiceInputHelp.showHelp(this);
        }
    }

    private void openSettings(Intent intent) {
        if (!tryStart(intent)) snackbar(getString(R.string.setup_not_available));
    }

    private void openUrl(String url) {
        if (!tryStart(new Intent(Intent.ACTION_VIEW, Uri.parse(url)))) {
            snackbar(getString(R.string.models_no_browser));
        }
    }

    /**
     * "Download other models" (step 1, and below "Import"): measures the
     * speed score on a worker thread (about 1 s, the links show "Checking
     * speed..." meanwhile), then opens the model site with the RAM and the
     * score of this device.
     */
    private void openOtherModels() {
        if (checkingSpeed) return;
        checkingSpeed = true;
        showOtherModelsLinks(R.string.setup_checking_speed, false);
        Context app = getApplicationContext();
        // This activity may be gone by then: the worker does not keep it.
        WeakReference<MainActivity> ref = new WeakReference<>(this);
        new Thread(() -> {
            String url = siteLink(app);
            MainActivity activity = ref.get();
            if (activity != null) activity.runOnUiThread(() -> activity.openSite(url));
        }, "speed-score").start();
    }

    /** The model site link of this device; measures the speed score first and keeps the best. */
    private static String siteLink(Context ctx) {
        int score = 0;
        try {
            String fingerprint = Build.FINGERPRINT;
            score = SpeedScore.best(SpeedScore.round(speedScoreNative()),
                    ModelStore.readConfig(ctx, SpeedScore.FILE), fingerprint);
            ModelStore.writeConfig(ctx, SpeedScore.FILE, SpeedScore.value(score, fingerprint));
        } catch (RuntimeException | UnsatisfiedLinkError e) {
            Log.w(TAG, "Cannot measure the speed score", e);
        }
        ActivityManager.MemoryInfo memory = ModelJobs.memoryInfo(ctx);
        return SpeedScore.link(SpeedScore.ramGb(memory != null ? memory.totalMem : 0), score);
    }

    /** Shows the link again and opens the model site, unless this activity is gone. */
    private void openSite(String url) {
        if (isFinishing() || isDestroyed()) return;
        checkingSpeed = false;
        showOtherModelsLinks(R.string.setup_other_models, true);
        openUrl(url);
    }

    /** Both "Download other models" links: the one of step 1 and the one below "Import". */
    private void showOtherModelsLinks(int text, boolean enabled) {
        for (int id : new int[] {R.id.btn_setup_other_models, R.id.btn_other_models}) {
            Button link = findViewById(id);
            link.setText(text);
            link.setEnabled(enabled);
        }
    }

    /** Starts an activity; false if this device has none for the intent or refuses it. */
    private boolean tryStart(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot open " + intent, e);
            return false;
        }
    }

    private int themeColor(int attrRes) {
        TypedValue tv = new TypedValue();
        getTheme().resolveAttribute(attrRes, tv, true);
        return tv.resourceId != 0 ? ContextCompat.getColor(this, tv.resourceId) : tv.data;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_MODEL && resultCode == RESULT_OK && data != null) {
            onModelsPicked(data);
        }
        VoiceInputHelp.showTestResult(this, requestCode, resultCode, data);
        // onResume() also refreshes, but do it here too for an immediate update.
        updateSetup();
    }

    private void snackbar(String message) {
        Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(MIC_RATIONALE_BEFORE, micRationaleBefore);
    }

    private void checkAndRequestPermissions() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micRationaleBefore = shouldShowRequestPermissionRationale(
                    android.Manifest.permission.RECORD_AUDIO);
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, PERM_REQ_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == PERM_REQ_CODE) {
            // Denied and the rationale ended: Android will not ask again, so
            // the mic is blocked. An empty result is a cancelled request.
            if (grantResults != null && grantResults.length > 0
                    && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                ModelStore.setMarker(this, MIC_BLOCKED, SetupState.micBlockedAfterDenial(
                        micRationaleBefore, shouldShowRequestPermissionRationale(
                                android.Manifest.permission.RECORD_AUDIO)));
            }
            updateSetup();
        }
    }

    // --- Your models card ---------------------------------------------------

    /**
     * Lists the imported models, sorted when the screen opens; an added model
     * goes last, a deleted one just goes. Then the import; a deleted active
     * model falls back to another one.
     */
    private void refreshList() {
        String active = ModelStore.ensureValidSelection(this);
        List<String> imported = ModelStore.importedModels(this);
        // A new or changed test result, or one of other test audio, is scored
        // off the main thread first.
        testAudio = Recording.testAudio(this);
        if (score(imported)) return;
        if (order == null) {
            order = sorted(this, imported);
        } else if (!new HashSet<>(order).equals(new HashSet<>(imported))) {
            List<ModelTest.Rank> ranks = new ArrayList<>();
            for (String fileName : imported) {
                File file = new File(ModelStore.modelsDir(this), fileName);
                ranks.add(new ModelTest.Rank(fileName, Double.NaN, 0, 0, file.lastModified()));
            }
            order = ModelTest.keepOrder(order, ranks);
        }
        List<String> names = order;
        shownOrder = order;
        boolean importRow = ModelJobs.phase() != ModelJobs.NONE;
        findViewById(R.id.text_no_models).setVisibility(
                names.isEmpty() && !importRow ? View.VISIBLE : View.GONE);
        // The rows of kept models, the import and the waiting picks are
        // updated in place, so their height, the scroll and the focus stay;
        // only the others are removed.
        Map<String, View> rows = new HashMap<>();
        View importView = null;
        List<ModelJobs.Pick> waiting = ModelJobs.waitingImports();
        Map<ModelJobs.Pick, View> queued = new HashMap<>();
        for (int i = modelList.getChildCount() - 1; i >= 0; i--) {
            View row = modelList.getChildAt(i);
            Object tag = row.getTag();
            if (tag instanceof File && names.contains(((File) tag).getName())) {
                rows.put(((File) tag).getName(), row);
            } else if (tag == IMPORT_ROW && importRow) {
                importView = row;
            } else if (tag instanceof ModelJobs.Pick && waiting.contains(tag)) {
                queued.put((ModelJobs.Pick) tag, row);
            } else {
                modelList.removeViewAt(i);
            }
        }
        List<String> rowNames = rowNames(names);
        String spoken = ModelStore.readConfig(this, SettingsActivity.LANGUAGE_FILE);
        for (int i = 0; i < names.size(); i++) {
            addModelRow(i, rows.get(names.get(i)), names.get(i), rowNames.get(i),
                    names.get(i).equals(active), spoken);
        }
        int index = names.size();
        if (importRow) addImportRow(index++, importView);
        for (ModelJobs.Pick pick : waiting) addQueuedImportRow(index++, queued.get(pick), pick);
    }

    /** Puts {@code row} at {@code index} of the list, moving it when it shows elsewhere. */
    private void place(View row, int index) {
        if (modelList.getChildAt(index) == row) return;
        if (row.getParent() != null) modelList.removeView(row);
        modelList.addView(row, index);
    }

    /**
     * The imported models in the order of the cards: as the list last showed
     * them, then any others as the list sorts them ({@link #sorted}).
     */
    static List<String> cardOrder(Context ctx) {
        List<String> imported = ModelStore.importedModels(ctx);
        List<String> out = new ArrayList<>();
        if (shownOrder != null) {
            for (String name : shownOrder) {
                if (imported.contains(name)) out.add(name);
            }
        }
        if (out.size() < imported.size()) {
            for (String name : sorted(ctx, imported)) {
                if (!out.contains(name)) out.add(name);
            }
        }
        return out;
    }

    /** Model file names in card order ({@link ModelTest#CARD_ORDER}) by their test results. */
    private static List<String> sorted(Context ctx, List<String> fileNames) {
        List<ModelTest.Rank> ranks = new ArrayList<>();
        String audio = Recording.testAudio(ctx);
        for (String fileName : fileNames) {
            File file = new File(ModelStore.modelsDir(ctx), fileName);
            // Not scored yet (a model that the list does not show yet) ranks as untested.
            Result result = result(file, audio);
            ModelInfo info = result != null ? result.info : null;
            double percent = result != null ? result.percent : -1;
            if (percent >= 0 && !info.stopped && info.hasEnglish()) {
                ranks.add(new ModelTest.Rank(fileName, percent, info.runMs > 0
                        ? (double) info.audioMs / info.runMs : 0, info.memKb, file.lastModified()));
            } else {
                ranks.add(new ModelTest.Rank(fileName, Double.NaN, 0, 0, file.lastModified()));
            }
        }
        ranks.sort(ModelTest.CARD_ORDER);
        List<String> out = new ArrayList<>();
        for (ModelTest.Rank rank : ranks) out.add(rank.name);
        return out;
    }

    /**
     * The test result of a model as its info file held it, scored: its
     * accuracy in percent (-1: none), the word count of its test audio, and
     * whether that audio is not the test audio {@code audio} of the scoring.
     */
    /** An image centered on the text of its line, which it makes taller when needed. */
    private static final class CenteredImageSpan extends ImageSpan {
        CenteredImageSpan(Drawable drawable) {
            super(drawable);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end,
                Paint.FontMetricsInt fm) {
            Rect bounds = getDrawable().getBounds();
            if (fm != null) {
                Paint.FontMetricsInt font = paint.getFontMetricsInt();
                int center = (font.ascent + font.descent) / 2;
                fm.ascent = Math.min(font.ascent, center - bounds.height() / 2);
                fm.descent = Math.max(font.descent, center + bounds.height() / 2);
                fm.top = Math.min(font.top, fm.ascent);
                fm.bottom = Math.max(font.bottom, fm.descent);
            }
            return bounds.right;
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end, float x,
                int top, int y, int bottom, Paint paint) {
            Drawable drawable = getDrawable();
            Paint.FontMetricsInt font = paint.getFontMetricsInt();
            canvas.save();
            canvas.translate(x, y + (font.ascent + font.descent) / 2
                    - drawable.getBounds().height() / 2);
            drawable.draw(canvas);
            canvas.restore();
        }
    }

    private static final class Result {
        final long modified;
        final long length;
        final String audio;
        final ModelInfo info;
        final double percent;
        final int words;
        final boolean otherAudio;

        Result(long modified, long length, String audio, ModelInfo info, double percent,
                int words) {
            this.modified = modified;
            this.length = length;
            this.audio = audio;
            this.info = info;
            this.percent = percent;
            this.words = words;
            otherAudio = info != null && !info.audio.equals(audio);
        }
    }

    /**
     * The scored result of model {@code file} while its info file and the
     * test audio {@code audio} are the same, else null.
     */
    private static Result result(File file, String audio) {
        Result result = results.get(file.getPath());
        File infoFile = ModelInfo.file(file);
        return result != null && result.modified == infoFile.lastModified()
                && result.length == infoFile.length() && result.audio.equals(audio) ? result : null;
    }

    /**
     * Scores the test results of the models {@code fileNames} not in
     * {@link #results} for {@link #testAudio} on a worker thread, as scoring is slow; then the list
     * shows again. False when all are scored.
     */
    private boolean score(List<String> fileNames) {
        File dir = ModelStore.modelsDir(this);
        List<File> files = new ArrayList<>();
        for (String fileName : fileNames) {
            File file = new File(dir, fileName);
            if (result(file, testAudio) == null) files.add(file);
        }
        if (files.isEmpty()) return false;
        if (scoring) return true;
        scoring = true;
        Context app = getApplicationContext();
        String audio = testAudio;
        WeakReference<MainActivity> ref = new WeakReference<>(this);
        new Thread(() -> {
            List<String> clips = clipReferences(app);
            List<String> script = Arrays.asList(Recording.sentences(app));
            String scriptId = Recording.scriptId(app);
            Map<String, Result> scored = new HashMap<>();
            for (File file : files) {
                File infoFile = ModelInfo.file(file);
                // The stamp before the read: a change during the read scores again.
                long modified = infoFile.lastModified();
                long length = infoFile.length();
                ModelInfo info = ModelInfo.read(infoFile);
                // A recording of another script has the words of that script.
                List<String> own = info == null || info.audio.isEmpty()
                        || info.audio.startsWith(scriptId + "/") ? script
                        : Arrays.asList(Recording.sentences(app, info.audio));
                scored.put(file.getPath(), new Result(modified, length, audio, info,
                        info != null ? accuracyPercent(info, clips) : -1, info != null
                                ? ModelTest.words(Recording.language(info.audio),
                                        ModelTest.references(info, clips, own)) : 0));
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                results.putAll(scored);
                MainActivity activity = ref.get();
                if (activity == null) return;
                activity.scoring = false;
                if (!activity.isDestroyed()) activity.refreshList();
            });
        }, "model-scores").start();
        return true;
    }

    /**
     * The row names of models. A model imported before names were kept gets
     * its name from its header off the main thread, then the list shows it.
     */
    private List<String> rowNames(List<String> fileNames) {
        File dir = ModelStore.modelsDir(this);
        List<ModelName> names = new ArrayList<>();
        List<File> unnamed = new ArrayList<>();
        for (String fileName : fileNames) {
            File file = new File(dir, fileName);
            ModelName name = ModelName.read(file);
            if (name == null) {
                unnamed.add(file);
                name = new ModelName(ModelName.base(fileName), "");
            }
            names.add(name);
        }
        if (!unnamed.isEmpty() && !naming) {
            naming = true;
            new Thread(() -> {
                boolean named = false;
                for (File file : unnamed) {
                    if (!file.isFile()) continue; // deleted meanwhile
                    ModelName.of(GgufInfo.read(file), file.getName()).write(file);
                    named |= ModelName.read(file) != null;
                }
                // A failed write shows the file names, without a loop of retries.
                boolean refresh = named;
                runOnUiThread(() -> {
                    naming = false;
                    if (refresh && !isDestroyed()) refreshList();
                });
            }, "model-names").start();
        }
        return ModelName.rowNames(fileNames, names);
    }

    /**
     * Puts the row of the import at {@code index}: the kept {@code row}
     * updated, or a new one when null. Its name and its state; the trash
     * dismisses an error.
     */
    private void addImportRow(int index, View row) {
        if (row == null) {
            row = getLayoutInflater().inflate(R.layout.item_model, modelList, false);
            row.setTag(IMPORT_ROW);
            for (int id : new int[] {R.id.model_info, R.id.model_use_slot}) {
                row.findViewById(id).setVisibility(View.GONE);
            }
            View trash = row.findViewById(R.id.btn_model_import_dismiss);
            trash.setVisibility(View.VISIBLE);
            trash.setOnClickListener(v -> ModelJobs.dismissImport());
            row.findViewById(R.id.model_header).setClickable(false);
        }
        ((TextView) row.findViewById(R.id.txt_model_name)).setText(
                ModelName.base(ModelJobs.importName()));
        // The empty size keeps the trash at the end of its line.
        row.findViewById(R.id.model_actions).setVisibility(
                ModelJobs.phase() == ModelJobs.FAILED ? View.VISIBLE : View.GONE);
        showStatus(row);
        place(row, index);
    }

    /**
     * Puts the row of a picked file whose import waits at {@code index}: the
     * kept {@code row}, or a new one when null, with its name and its size
     * when known.
     */
    private void addQueuedImportRow(int index, View row, ModelJobs.Pick pick) {
        if (row != null) {
            place(row, index);
            return;
        }
        row = getLayoutInflater().inflate(R.layout.item_model, modelList, false);
        row.setTag(pick);
        String fileName = ModelImport.fileName(pick.displayName);
        ((TextView) row.findViewById(R.id.txt_model_name)).setText(ModelName.base(
                fileName != null ? fileName : pick.displayName != null ? pick.displayName : ""));
        for (int id : new int[] {R.id.model_info, R.id.model_use_slot}) {
            row.findViewById(id).setVisibility(View.GONE);
        }
        if (pick.size > 0) {
            row.findViewById(R.id.model_actions).setVisibility(View.VISIBLE);
            ((TextView) row.findViewById(R.id.txt_model_size)).setText(
                    ModelImport.sizeText(pick.size));
        }
        row.findViewById(R.id.model_header).setClickable(false);
        showStatus(row);
        place(row, index);
    }

    /**
     * Puts the row of an imported model at {@code index}: the kept
     * {@code row} updated, or a new one when null. A tap on it shows or hides
     * the details. A kept row whose model, test result, name, details and
     * Spoken language {@code spoken} are the same keeps its lines; only its
     * Test, status and note follow.
     */
    private void addModelRow(int index, View row, String fileName, String name,
            boolean active, String spoken) {
        if (row == null) {
            row = getLayoutInflater().inflate(R.layout.item_model, modelList, false);
            View header = row.findViewById(R.id.model_header);
            header.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) ->
                    centerTest(header));
        }
        place(row, index);
        File file = new File(ModelStore.modelsDir(this), fileName);
        row.setTag(file);
        // Test hides while a test of the model runs or waits.
        Button test = row.findViewById(R.id.btn_model_test);
        test.setVisibility(ModelJobs.run(file.getPath()) == null
                && !ModelJobs.waits(file.getPath()) ? View.VISIBLE : View.INVISIBLE);
        showStatus(row);
        showOriginal(row, ModelJobs.original(fileName));
        // What the test of the model reported; null before its first test.
        Result result = result(file, testAudio);
        ModelInfo info = result.info;
        String card = name + "\t" + active + "\t" + file.length() + "\t" + file.lastModified()
                + "\t" + result.modified + "\t" + result.length + "\t" + result.otherAudio
                + "\t" + expanded.contains(fileName) + "\t" + spoken;
        if (card.equals(row.getTag(R.id.model_card))) return;
        row.setTag(R.id.model_card, card);
        String size = ModelImport.sizeText(file.length());
        ((TextView) row.findViewById(R.id.txt_model_name)).setText(name);
        // Invisible, not gone: the slot keeps the width of the wider one.
        row.findViewById(R.id.txt_model_active).setVisibility(
                active ? View.VISIBLE : View.INVISIBLE);
        View use = row.findViewById(R.id.btn_model_use);
        use.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
        use.setOnClickListener(v -> selectModel(fileName));
        // Test, or Re-test with a result.
        test.setText(info == null ? R.string.model_test : R.string.model_retest);
        // A new text of a laid out button of fixed height only redraws it; the
        // column must measure it again to take the width of the new text.
        test.requestLayout();
        test.setOnClickListener(v -> ModelJobs.retest(file));
        row.findViewById(R.id.btn_model_delete).setOnClickListener(v ->
                confirmDelete(fileName, name, size));
        View shown = row;
        row.findViewById(R.id.txt_model_details).setOnClickListener(v -> {
            if (!expanded.remove(fileName)) expanded.add(fileName);
            showDetails(shown, file, info);
        });
        showDetails(row, file, info);
        showInfo(row, file, result);
    }

    /**
     * Moves Test in {@code header} to the vertical center of the shown
     * Accuracy, Speed and RAM lines; the next layout pass places it.
     */
    private static void centerTest(View header) {
        View top = null;
        View bottom = null;
        for (int id : new int[] {R.id.txt_model_accuracy, R.id.txt_model_speed,
                R.id.txt_model_ram}) {
            View line = header.findViewById(id);
            if (line.getVisibility() != View.VISIBLE) continue;
            if (top == null) top = line;
            bottom = line;
        }
        if (top == null) return;
        View test = header.findViewById(R.id.btn_model_test);
        int[] at = new int[2];
        top.getLocationInWindow(at);
        int center = at[1];
        bottom.getLocationInWindow(at);
        center = (center + at[1] + bottom.getHeight()) / 2;
        test.getLocationInWindow(at);
        int delta = center - (at[1] + test.getHeight() / 2);
        if (delta == 0) return;
        ViewGroup.MarginLayoutParams params =
                (ViewGroup.MarginLayoutParams) test.getLayoutParams();
        params.topMargin += delta;
        test.setLayoutParams(params);
    }

    /**
     * The note under the row of an imported model: its original may be
     * deleted, with a red Delete when the provider of the original can and
     * this app may still write it.
     */
    private void showOriginal(View row, ModelJobs.Original original) {
        View note = row.findViewById(R.id.model_original);
        note.setVisibility(original != null ? View.VISIBLE : View.GONE);
        if (original == null) return;
        String size = ModelImport.sizeText(original.size);
        ((TextView) row.findViewById(R.id.txt_model_original)).setText(
                getString(R.string.models_original, size, original.model));
        View delete = row.findViewById(R.id.btn_model_original_delete);
        delete.setVisibility(original.deletable && canWrite(original.uri)
                ? View.VISIBLE : View.GONE);
        delete.setOnClickListener(v -> confirmDeleteOriginal(original, size));
        row.findViewById(R.id.btn_model_original_dismiss).setOnClickListener(
                v -> ModelJobs.dismissOriginal(original));
    }

    /**
     * Whether this app may still write a picked document: the grant of the
     * file picker ends with the screen that picked it, unless it was kept.
     */
    private boolean canWrite(Uri uri) {
        try {
            return uri != null && checkCallingOrSelfUriPermission(uri,
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot check the grant of " + uri, e);
            return false;
        }
    }

    /**
     * Shows or hides the details of a row, read from the file the first time
     * they show: the header off the main thread, as its vocabulary can take
     * megabytes. {@code result} is the test result of the model, or null;
     * "Speed: (interrupted)" when something slowed its test.
     */
    private void showDetails(View row, File file, ModelInfo result) {
        boolean open = expanded.contains(file.getName());
        ((TextView) row.findViewById(R.id.txt_model_details))
                .setCompoundDrawablesRelativeWithIntrinsicBounds(
                        open ? R.drawable.ic_triangle_down : R.drawable.ic_triangle_right, 0, 0, 0);
        View details = row.findViewById(R.id.model_details);
        details.setVisibility(open ? View.VISIBLE : View.GONE);
        if (!open) return;
        // Before the first test, and after one that nothing slowed, none.
        setLine(row, R.id.line_model_interrupted, R.string.model_speed_label, result != null
                && result.disturbed ? getString(R.string.model_speed_interrupted) : "");
        // When the test ran; for a result stored before that, the time of its file.
        setLine(row, R.id.line_model_tested, R.string.model_tested, result == null ? ""
                : date(result.tested > 0 ? result.tested : ModelInfo.file(file).lastModified()));
        if (details.getTag() != null) {
            // Read before: only the parts of the test result can change.
            showLanguages(row, file.getName(), result);
            showTranslation(row, file.getName(), result);
            return;
        }
        details.setTag(file);

        long added = file.lastModified();
        setLine(row, R.id.line_model_file, R.string.model_file, file.getName());
        setLine(row, R.id.line_model_added, R.string.model_added, date(added));
        new Thread(() -> {
            GgufInfo info = GgufInfo.read(file);
            if (info == null) return;
            runOnUiThread(() -> {
                setLine(row, R.id.line_model_type, R.string.model_type,
                        info.typeText(file.getName()));
                setLine(row, R.id.line_model_params, R.string.model_parameters,
                        GgufInfo.parametersText(info.parameters));
            });
        }, "model-header").start();
        showLanguages(row, file.getName(), result);
        showTranslation(row, file.getName(), result);
    }

    /**
     * The Languages line, when the test reported the languages of the model:
     * their count and (?), which open their list, and red "No <language>"
     * when the Spoken language setting is not one of them.
     */
    private void showLanguages(View row, String model, ModelInfo info) {
        if (info == null || info.languages.isEmpty()) return;
        Locale display = Locale.getDefault();
        List<String> codes = Languages.sorted(info.languages, display);
        row.findViewById(R.id.line_model_languages).setVisibility(View.VISIBLE);
        ((TextView) row.findViewById(R.id.txt_model_languages)).setText(
                NumberFormat.getIntegerInstance().format(codes.size()));
        row.findViewById(R.id.btn_model_languages).setOnClickListener(v ->
                showLanguageList(model, codes, display));
        String spoken = ModelStore.readConfig(this, SettingsActivity.LANGUAGE_FILE);
        boolean missing = Languages.missing(info.languages, spoken);
        TextView no = row.findViewById(R.id.txt_model_no_language);
        no.setVisibility(missing ? View.VISIBLE : View.GONE);
        if (missing) {
            no.setText(getString(R.string.model_language_missing,
                    Languages.languageName(spoken, display)));
        }
    }

    /** The names of the languages of a model in a list titled "<name> - <count> languages". */
    private void showLanguageList(String model, List<String> codes, Locale display) {
        CharSequence[] names = new CharSequence[codes.size()];
        for (int i = 0; i < names.length; i++) names[i] = Languages.name(codes.get(i), display);
        new MaterialAlertDialogBuilder(this)
                .setTitle(getResources().getQuantityString(R.plurals.model_languages_title,
                        names.length, model, names.length))
                .setItems(names, null)
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    /**
     * Shows a line of the details as "Label: value", the label grey, or hides
     * it when there is no value.
     */
    /** The date of {@code ms}, in epoch ms, as "Dec 23, 2026"; empty when not known. */
    private String date(long ms) {
        return ms <= 0 ? "" : DateUtils.formatDateTime(this, ms, DateUtils.FORMAT_SHOW_DATE
                | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH);
    }

    private void setLine(View row, int lineId, int label, String value) {
        TextView line = row.findViewById(lineId);
        line.setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
        SpannableString name = new SpannableString(getString(label));
        name.setSpan(new ForegroundColorSpan(MaterialColors.getColor(line,
                com.google.android.material.R.attr.colorOnSurfaceVariant)),
                0, name.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        line.setText(hanging(line, name, value));
    }

    /**
     * The info lines of a row: Type (Streaming in green, Batch in blue), then
     * Speed, Accuracy and RAM of the test result {@code result} of model
     * {@code file} with their rating words. Before the first test, Type
     * comes from the file header, Speed and RAM show estimates ("~") and
     * Accuracy "Not tested yet". A result of other test audio than the one
     * now shows its Accuracy after "~"; a disturbed test its Speed. A line
     * without a value is hidden.
     */
    private void showInfo(View row, File file, Result result) {
        ModelInfo info = result.info;
        TextView kind = row.findViewById(R.id.txt_model_kind);
        TextView speed = row.findViewById(R.id.txt_model_speed);
        TextView accuracy = row.findViewById(R.id.txt_model_accuracy);
        TextView ram = row.findViewById(R.id.txt_model_ram);
        ActivityManager.MemoryInfo memory = ModelJobs.memoryInfo(this);
        long totalMem = memory != null ? memory.totalMem : 0;
        showErrorsIcon(row, null);
        if (info == null) {
            setInfo(kind, R.string.model_kind_label, null);
            setInfo(speed, R.string.model_speed_label, getString(R.string.model_not_tested));
            showSpeedEstimate(row, file);
            setInfo(accuracy, R.string.model_accuracy_label,
                    getString(R.string.model_accuracy_not_tested));
            showRamEstimate(ram, file, totalMem);
            return;
        }
        setKind(kind, info.streaming);

        double percent = result.percent;
        int[] levels = ModelTest.lineLevels(info, result.words, percent, totalMem);
        setInfo(speed, R.string.model_speed_label, levels[0] < 0 ? null
                : colored(ModelTest.speedText(info, rating(R.array.rating_speed, levels[0]),
                        getString(R.string.model_speed_live),
                        getString(R.string.model_speed_wait),
                        getString(R.string.model_too_slow),
                        getString(R.string.model_too_slow_speed)), levels[0]));
        String accuracyText = ModelTest.accuracyText(info, percent,
                rating(R.array.rating_accuracy, levels[1]),
                getString(R.string.model_accuracy), getString(R.string.model_accuracy_na),
                result.otherAudio);
        // No accuracy measured (an earlier test clip, or none stored) is not tested yet.
        setInfo(accuracy, R.string.model_accuracy_label, accuracyText == null && !info.stopped
                ? getString(R.string.model_accuracy_not_tested) : colored(accuracyText, levels[1]));
        if (levels[1] >= 0) {
            showErrorsIcon(row, info);
        }
        if (info.memKb <= 0) {
            showRamEstimate(ram, file, totalMem);
        } else {
            setInfo(ram, R.string.model_memory_label, colored(ModelTest.ramText(info.memKb,
                    rating(R.array.rating_memory, levels[2])), levels[2]));
        }
    }

    /**
     * The (?) at the end of the Accuracy text, which opens the errors of
     * test result {@code info}; none when {@code info} is null. It wraps with
     * the last word, so it always shows in full.
     */
    private void showErrorsIcon(View row, ModelInfo info) {
        View line = row.findViewById(R.id.line_model_accuracy);
        if (info != null) {
            TextView accuracy = row.findViewById(R.id.txt_model_accuracy);
            Drawable icon = ContextCompat.getDrawable(this, R.drawable.ic_help).mutate();
            icon.setTint(MaterialColors.getColor(accuracy,
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            int size = Math.round(accuracy.getTextSize()); // 14dp at 14sp text
            icon.setBounds(0, 0, size, size);
            SpannableStringBuilder text = new SpannableStringBuilder(accuracy.getText());
            text.append("\u00a0?");
            text.setSpan(new CenteredImageSpan(icon), text.length() - 1, text.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            accuracy.setText(text);
        }
        line.setOnClickListener(info != null ? v -> showErrors(info) : null);
        line.setClickable(info != null);
    }

    /**
     * The errors of test result {@code info} in a dialog, worked out off the
     * main thread: by the references of its test audio, or its transcripts
     * after a note when that audio is no more known (the recording changed).
     */
    private void showErrors(ModelInfo info) {
        Context app = getApplicationContext();
        WeakReference<MainActivity> ref = new WeakReference<>(this);
        new Thread(() -> {
            List<String> references = new ArrayList<>();
            List<String> headings = new ArrayList<>();
            if (info.audio.isEmpty()) {
                references = clipReferences(app);
                for (int i = 0; i < references.size(); i++) {
                    headings.add(app.getString(R.string.model_errors_clip, i + 1));
                }
            } else if (info.audio.equals(
                    Recording.fingerprint(Recording.scriptId(app), Recording.clips(app)))) {
                String[] script = Recording.sentences(app);
                for (int i = 0; i < script.length; i++) {
                    if (!Recording.has(app, i)) continue;
                    references.add(script[i]);
                    headings.add(app.getString(R.string.model_errors_sentence, i + 1));
                }
            } else {
                references = null;
            }
            String text;
            if (references != null) {
                text = ModelTest.errorsText(Recording.language(info.audio), references,
                        info.text, headings,
                        app.getString(R.string.model_errors_missing),
                        app.getString(R.string.model_errors_extra),
                        app.getString(R.string.model_errors_none));
            } else {
                StringBuilder out = new StringBuilder(
                        app.getString(R.string.model_errors_other_audio));
                for (String t : info.text.split("\t")) {
                    if (!t.trim().isEmpty()) out.append("\n\n").append(t.trim());
                }
                text = out.toString();
            }
            new Handler(Looper.getMainLooper()).post(() -> {
                MainActivity activity = ref.get();
                if (activity == null || activity.isDestroyed()) return;
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.model_errors_title)
                        .setMessage(text)
                        .setPositiveButton(R.string.action_close, null)
                        .show();
            });
        }, "model-errors").start();
    }

    /** The Type line: Streaming in green, or Batch in blue. */
    private void setKind(TextView kind, boolean streaming) {
        SpannableString type = new SpannableString(getString(streaming
                ? R.string.models_streaming : R.string.models_batch));
        type.setSpan(new ForegroundColorSpan(ContextCompat.getColor(this,
                streaming ? R.color.status_ok : R.color.type_batch)),
                0, type.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        setInfo(kind, R.string.model_kind_label, type);
    }

    /**
     * The accuracy in percent of test result {@code info}, -1 when none. A
     * test of other audio than the test clip stored its accuracy. A result of
     * an earlier test clip, of another length, is not rated.
     */
    private static double accuracyPercent(ModelInfo info, List<String> references) {
        return !info.audio.isEmpty() ? info.accuracy
                : info.audioMs == ModelTest.TEST_CLIP_MS
                        ? ModelTest.clipsPercent(Languages.ENGLISH, references, info.text) : -1;
    }

    /** The RAM line with the estimate from the size of model {@code file} ({@link ModelTest#estimatedMemKb}). */
    private void showRamEstimate(TextView ram, File file, long totalMem) {
        long kb = ModelTest.estimatedMemKb(file.length());
        int level = totalMem > 0 ? ModelTest.memoryLevel(kb, totalMem) : -1;
        setInfo(ram, R.string.model_memory_label, colored(ModelTest.ramText(kb,
                rating(R.array.rating_memory, level), true), level));
    }

    /**
     * The speed estimates of untested models by file path and size: the
     * speed in x speech (0: none) and 1 for a streaming model, 0 for a
     * batch one, -1 without a header; null while the header is read.
     */
    private final Map<String, double[]> speedEstimates = new HashMap<>();

    /**
     * The Speed line of an untested model {@code file} with its estimate
     * ({@link ModelTest#estimatedTimes}), from its header read off the main
     * thread once; "Not tested" meanwhile and without an estimate.
     */
    private void showSpeedEstimate(View row, File file) {
        String key = file.getPath() + " " + file.length();
        if (speedEstimates.containsKey(key)) {
            setSpeedEstimate(row, speedEstimates.get(key));
            return;
        }
        speedEstimates.put(key, null);
        Context app = getApplicationContext();
        new Thread(() -> {
            GgufInfo header = GgufInfo.read(file);
            double[] estimate = {0, -1};
            if (header != null) {
                String name = header.name + " " + header.variant + " " + file.getName();
                boolean streaming = ModelTest.estimatedStreaming(header.architecture, name);
                int score = SpeedScore.best(0, ModelStore.readConfig(app, SpeedScore.FILE),
                        Build.FINGERPRINT);
                estimate = new double[] {ModelTest.estimatedTimes(file.length(),
                        header.architecture, streaming, name, score), streaming ? 1 : 0};
            }
            double[] result = estimate;
            runOnUiThread(() -> {
                speedEstimates.put(key, result);
                if (file.equals(row.getTag()) && ModelInfo.read(ModelInfo.file(file)) == null) {
                    setSpeedEstimate(row, result);
                }
            });
        }, "model-estimate").start();
    }

    /** The speed estimate of {@code file} of {@link #speedEstimates} in x speech, or 0. */
    double speedEstimate(File file) {
        double[] estimate = speedEstimates.get(file.getPath() + " " + file.length());
        return estimate != null ? estimate[0] : 0;
    }

    /**
     * Shows a speed estimate of {@link #speedEstimates} and its Type; none
     * (null or 0) leaves the Speed line, no header the Type line.
     */
    private void setSpeedEstimate(View row, double[] estimate) {
        if (estimate != null && estimate[1] >= 0) {
            setKind(row.findViewById(R.id.txt_model_kind), estimate[1] > 0);
        }
        if (estimate == null || estimate[0] <= 0) return;
        boolean streaming = estimate[1] > 0;
        int level = ModelTest.speedLevel(estimate[0], streaming);
        setInfo(row.findViewById(R.id.txt_model_speed), R.string.model_speed_label,
                colored(ModelTest.estimatedSpeedText(estimate[0], streaming,
                        rating(R.array.rating_speed, level),
                        getString(R.string.model_speed_live),
                        getString(R.string.model_speed_wait)), level));
    }

    /** The colors of the rating steps of ModelTest, best to worst. */
    private static final int[] RATING_COLORS = {R.color.rating_1, R.color.rating_2,
            R.color.rating_3, R.color.rating_4, R.color.rating_5};

    /** {@code value} in the color of rating step {@code level}; as is for -1 or null. */
    private CharSequence colored(String value, int level) {
        if (value == null || level < 0) return value;
        SpannableString text = new SpannableString(value);
        text.setSpan(new ForegroundColorSpan(ContextCompat.getColor(this, RATING_COLORS[level])),
                0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    /** The word of rating step {@code level} from the {@code words} array; null for -1. */
    private String rating(int words, int level) {
        return level < 0 ? null : getResources().getStringArray(words)[level];
    }

    /** Shows an info line as "Label: value", or hides it when there is no value. */
    private void setInfo(TextView line, int label, CharSequence value) {
        line.setVisibility(value != null ? View.VISIBLE : View.GONE);
        if (value != null) line.setText(hanging(line, getString(label), value));
    }

    /**
     * "label value" with the wrapped lines indented to the start of the value,
     * measured with the paint of {@code line}.
     */
    private static CharSequence hanging(TextView line, CharSequence label, CharSequence value) {
        SpannableString text = new SpannableString(TextUtils.concat(label, " ", value));
        int indent = (int) Math.ceil(line.getPaint().measureText(label + " "));
        text.setSpan(new LeadingMarginSpan.Standard(0, indent), 0, text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text;
    }

    /** The reference texts of the clips of the test clip; none when they can't be read. */
    private static List<String> clipReferences(Context ctx) {
        if (clipTexts == null) {
            List<String> texts = new ArrayList<>();
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                    ctx.getAssets().open(TEST_CLIP_TEXT), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    if (!line.trim().isEmpty()) texts.add(line.trim());
                }
            } catch (IOException e) {
                Log.e(TAG, "Failed to read the test clip text", e);
                return new ArrayList<>();
            }
            clipTexts = texts;
        }
        return clipTexts;
    }

    /**
     * The status of a row: "Testing model...", the seconds left and the
     * progress while its model is tested or its test waits, or its red note; for the import
     * row its copy or its error; for a picked file that waits "Queued for import...".
     */
    private void showStatus(View row) {
        if (row.getTag() == IMPORT_ROW) {
            int phase = ModelJobs.phase();
            int percent = ModelJobs.importPercent();
            if (phase == ModelJobs.COPYING) {
                setStatus(row, getString(R.string.models_importing, percent < 0 ? ""
                        : NumberFormat.getPercentInstance().format(percent / 100.0)), "",
                        percent, false);
            } else if (phase == ModelJobs.FAILED) {
                setStatus(row, ModelJobs.importError(this), "", -1, true);
                setReason(row, ModelJobs.importReason());
                return;
            } else {
                setStatus(row, null, "", -1, false);
            }
            setReason(row, null);
            return;
        }
        if (row.getTag() instanceof ModelJobs.Pick) {
            setStatus(row, getString(R.string.models_import_queued), "", -1, false);
            setReason(row, null);
            return;
        }
        File file = (File) row.getTag();
        ModelTest.Run run = ModelJobs.run(file.getPath());
        int note = ModelJobs.note(file.getName());
        if (run != null || ModelJobs.waits(file.getPath())) {
            showTesting(row, run);
            View skip = row.findViewById(R.id.btn_model_skip);
            skip.setVisibility(View.VISIBLE);
            skip.setOnClickListener(v -> ModelJobs.skip(file.getPath()));
        } else {
            setStatus(row, note == 0 ? null : ModelTest.isFailNote(note)
                    ? getString(R.string.model_test_failed, getString(note)) : getString(note), "", -1, true);
        }
        setReason(row, run == null && note == R.string.model_cant_load ? ModelJobs.reason(file.getName()) : null);
    }

    /** The reason under "Can't load this model" in a row; none when null. */
    private void setReason(View row, String reason) {
        TextView line = row.findViewById(R.id.txt_model_reason);
        line.setVisibility(reason != null ? View.VISIBLE : View.GONE);
        line.setText(reason);
    }

    /**
     * "Testing model...", the seconds left and the progress; null: the test
     * waits to start, "Queued for testing...".
     */
    private void showTesting(View row, ModelTest.Run run) {
        setStatus(row, getString(run != null ? R.string.model_testing : R.string.model_test_queued),
                run != null ? run.countdown(SystemClock.elapsedRealtime(),
                        getString(R.string.test_left_seconds), getString(R.string.auto_stop_seconds),
                        getString(R.string.test_overrun_seconds))
                        : "",
                run != null ? run.percent() : -1, false);
    }

    /**
     * Shows the status of a row: a text with a value at its end over a
     * progress bar at {@code percent} (moving when below 0), or an error in
     * red without the bar; nothing when {@code text} is null.
     */
    private void setStatus(View row, String text, String value, int percent, boolean error) {
        View status = row.findViewById(R.id.model_status);
        status.setVisibility(text != null ? View.VISIBLE : View.GONE);
        row.findViewById(R.id.btn_model_skip).setVisibility(View.GONE);
        if (text == null) return;
        TextView line = row.findViewById(R.id.txt_model_status);
        line.setText(text);
        line.setTextColor(themeColor(error ? com.google.android.material.R.attr.colorError
                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        ((TextView) row.findViewById(R.id.txt_model_status_value)).setText(value);
        ProgressBar bar = row.findViewById(R.id.model_progress);
        bar.setVisibility(error ? View.GONE : View.VISIBLE);
        bar.setIndeterminate(percent < 0);
        if (percent >= 0) bar.setProgress(percent);
    }

    /** A change of the import or the model tests: the rows follow it. */
    void onModelJobsChanged() {
        refreshList();
        // The import row shows the Your models card before the first model.
        updateSetup();
    }

    /** An import ended with a new model: the first one becomes active. */
    void onModelImported(String name) {
        ModelName shown = ModelName.read(new File(ModelStore.modelsDir(this), name));
        snackbar(getString(R.string.models_import_done,
                shown != null ? shown.name : ModelName.base(name)));
        String before = ModelStore.activeModel(this);
        refreshList();
        updateSetup();
        if (!before.equals(ModelStore.activeModel(this))) {
            reloadModelNative(this);
        }
    }

    /** An imported model that can't load was deleted: another one may become active. */
    void onModelRemoved() {
        String before = ModelStore.activeModel(this);
        refreshList();
        updateSetup();
        if (!before.equals(ModelStore.activeModel(this))) {
            reloadModelNative(this);
        }
    }

    /** A model imported already: the list scrolls to its row, which pulses briefly. */
    void showModel(String fileName) {
        for (int i = 0; i < modelList.getChildCount(); i++) {
            View row = modelList.getChildAt(i);
            if (!(row.getTag() instanceof File)
                    || !((File) row.getTag()).getName().equals(fileName)) {
                continue;
            }
            ScrollView scroll = findViewById(R.id.main_scroll);
            int top = 0;
            for (View v = row; v != scroll; v = (View) v.getParent()) top += v.getTop();
            scroll.smoothScrollTo(0, top - scroll.getPaddingTop());
            ObjectAnimator.ofFloat(row, View.ALPHA, 1f, 0.3f, 1f, 0.3f, 1f)
                    .setDuration(1200).start();
            return;
        }
    }

    /** The Delete of the note under a row failed: its original stays. */
    void onOriginalNotDeleted() {
        snackbar(getString(R.string.models_original_not_deleted));
    }

    /** Progress of the import or a model test: the status of the rows follows it. */
    void onModelJobProgress() {
        for (int i = 0; i < modelList.getChildCount(); i++) {
            showStatus(modelList.getChildAt(i));
        }
    }

    /**
     * The Translation part of the details, for a model that can translate:
     * its typed language, which a tap picks from "Same as spoken" and the
     * targets of the model. The pick of the active model goes to the engine.
     */
    private void showTranslation(View row, String model, ModelInfo info) {
        boolean translates = info != null && info.translate;
        row.findViewById(R.id.txt_model_translation).setVisibility(
                translates ? View.VISIBLE : View.GONE);
        View line = row.findViewById(R.id.line_model_typed);
        line.setVisibility(translates ? View.VISIBLE : View.GONE);
        if (!translates) return;
        Locale display = Locale.getDefault();
        List<String> codes = Languages.choices(Languages.targets(info.translateTargets), display);
        TextView value = row.findViewById(R.id.txt_model_typed);
        value.setText(typedName(ModelStore.typedLanguage(this, model), display));
        line.setOnClickListener(v -> {
            CharSequence[] items = new CharSequence[codes.size()];
            for (int i = 0; i < items.length; i++) items[i] = typedName(codes.get(i), display);
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.model_typed_language_title)
                    .setSingleChoiceItems(items,
                            codes.indexOf(ModelStore.typedLanguage(this, model)),
                            (dialog, which) -> {
                                dialog.dismiss();
                                String code = codes.get(which);
                                if (code.equals(ModelStore.typedLanguage(this, model))) return;
                                value.setText(typedName(code, display));
                                if (ModelStore.setTypedLanguage(this, model, code)) {
                                    reloadModelNative(this);
                                }
                            })
                    .show();
        });
    }

    /** "Same as spoken" for "", else the name of the language. */
    private String typedName(String code, Locale display) {
        return code.isEmpty() ? getString(R.string.model_typed_same)
                : Languages.name(code, display);
    }

    private void selectModel(String fileNameOrNull) {
        ModelStore.setActiveModel(this, fileNameOrNull);
        refreshList();
        reloadModelNative(this);
    }

    /** The trash of a row: deletes the model file and its side files. */
    private void confirmDelete(String fileName, String name, String size) {
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.models_delete_title, name))
                .setMessage(getString(R.string.models_delete_size, size))
                .setPositiveButton(R.string.models_delete_ok, (d, w) -> {
                    File file = new File(ModelStore.modelsDir(this), fileName);
                    // A model that can't be deleted stays as it is.
                    if (!file.delete() && file.exists()) return;
                    // Its test result, its name and its typed language.
                    ModelInfo.file(file).delete();
                    ModelName.file(file).delete();
                    ModelImport.hashFile(file).delete();
                    new File(file.getPath() + ModelStore.TRANSLATE_SUFFIX).delete();
                    ModelJobs.modelDeleted(fileName);
                    if (fileName.equals(ModelStore.activeModel(this))) {
                        selectModel(null);
                    } else {
                        refreshList();
                    }
                    updateSetup();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        Button delete = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (delete != null) {
            delete.setTextColor(themeColor(com.google.android.material.R.attr.colorError));
        }
    }

    /** The Delete of the note under a row: deletes the original of the import. */
    private void confirmDeleteOriginal(ModelJobs.Original original, String size) {
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.models_original_delete_title, original.model))
                .setMessage(getString(R.string.models_delete_size, size))
                .setPositiveButton(R.string.models_delete_ok,
                        (d, w) -> ModelJobs.deleteOriginal(this, original))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        Button delete = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        if (delete != null) {
            delete.setTextColor(themeColor(com.google.android.material.R.attr.colorError));
        }
    }

    // --- Import ---------------------------------------------------------------

    private void pickModelFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        // Start in Downloads; a provider that does not know the URI ignores it.
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                "com.android.providers.downloads.documents", "downloads"));
        try {
            startActivityForResult(intent, REQ_PICK_MODEL);
            picking = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot open the file picker", e);
            snackbar(getString(R.string.setup_not_available));
        }
    }

    /**
     * The picked files: imported one after another, each in its own row
     * (ModelJobs). Their grants, names and sizes come from their provider off
     * the main thread: for many files a slow provider would block it.
     */
    private void onModelsPicked(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) uris.add(clip.getItemAt(i).getUri());
        } else {
            uris.add(data.getData());
        }
        // Kept grants: the Delete of an original works after a restart too.
        int grant = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        ContentResolver resolver = getApplicationContext().getContentResolver();
        ModelJobs.keepGrants(uris);
        new Thread(() -> {
            List<ModelJobs.Pick> picks = new ArrayList<>();
            for (Uri uri : uris) {
                if (uri == null) continue;
                try {
                    resolver.takePersistableUriPermission(uri, grant);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Cannot keep the grant of " + uri, e);
                }
                picks.add(pick(resolver, uri));
            }
            runOnUiThread(() -> ModelJobs.startImports(picks));
        }, "model-picks").start();
    }

    /** A picked document with the display name and size its provider reports: null and -1 when not known. */
    private static ModelJobs.Pick pick(ContentResolver resolver, Uri uri) {
        String name = null;
        long size = -1;
        try (Cursor c = resolver.query(uri, new String[] {OpenableColumns.DISPLAY_NAME,
                OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
                idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) size = c.getLong(idx);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to query the picked file", e);
        }
        return new ModelJobs.Pick(uri, name, size);
    }

    // --- Model test ---------------------------------------------------------

    // Called from Rust with the engine status while it loads. The main screen
    // does not show it; the keyboard shows engine errors.
    public void onStatusUpdate(String status) {
        Log.d(TAG, "engine: " + status);
    }

    private native void initNative(MainActivity activity);

    private native void reloadModelNative(MainActivity activity);

    /** The device speed score (src/speed.rs), about 1 s: call it off the main thread. 0 or less = failed. */
    private static native float speedScoreNative();
}
