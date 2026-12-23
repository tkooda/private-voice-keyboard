package com.ionecho.privatevoicekeyboard;

import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.format.DateUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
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
    /** The test clip of the model test and its reference text (assets). */
    private static final String TEST_CLIP = "bench_clip.wav";
    private static final String TEST_CLIP_TEXT = "bench_clip.txt";

    /** The line, the details and the title of each Setup step, in step order. */
    private static final int[] STEP_LINES = {R.id.step_model, R.id.step_import, R.id.step_mic,
            R.id.step_keyboard_on, R.id.step_voice};
    private static final int[] STEP_DETAILS = {R.id.step_model_details, R.id.step_import_details,
            R.id.step_mic_details, R.id.step_keyboard_on_details, R.id.step_voice_details};
    private static final int[] STEP_TITLES = {R.string.setup_model, R.string.setup_import,
            R.string.setup_mic, R.string.setup_keyboard_on, R.string.setup_voice};
    /** The lines of the model details whose label comes first: part 1, then the measured part. */
    private static final int[] LABELED_LINES = {R.id.line_model_file, R.id.line_model_added,
            R.id.line_model_type, R.id.line_model_params, R.id.line_model_languages,
            R.id.line_model_typed, R.id.line_model_speed, R.id.line_model_accuracy,
            R.id.line_model_memory};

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
    /** The tag of the import row; a model row has its model file. */
    private static final Object IMPORT_ROW = new Object();
    /** The reference text of the test clip, once read. */
    private static String clipText;
    /** True while the speed score runs for "Download other models". */
    private boolean checkingSpeed;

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
            onModelPicked(data.getData());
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
     * Lists the imported models and the import; a deleted active model falls
     * back to another one.
     */
    private void refreshList() {
        String active = ModelStore.ensureValidSelection(this);
        List<String> names = ModelStore.importedModels(this);
        boolean importRow = ModelJobs.phase() != ModelJobs.NONE;
        findViewById(R.id.text_no_models).setVisibility(
                names.isEmpty() && !importRow ? View.VISIBLE : View.GONE);
        // The rows of kept models are updated in place, so their height, the
        // scroll and the focus stay; only the others are removed.
        Map<String, View> rows = new HashMap<>();
        for (int i = modelList.getChildCount() - 1; i >= 0; i--) {
            View row = modelList.getChildAt(i);
            if (row.getTag() instanceof File
                    && names.contains(((File) row.getTag()).getName())) {
                rows.put(((File) row.getTag()).getName(), row);
            } else {
                modelList.removeViewAt(i);
            }
        }
        List<String> rowNames = rowNames(names);
        for (int i = 0; i < names.size(); i++) {
            addModelRow(i, rows.get(names.get(i)), names.get(i), rowNames.get(i),
                    names.get(i).equals(active));
        }
        if (importRow) addImportRow();
        // One import at a time, also across a restart of this screen.
        importButton.setEnabled(!ModelJobs.importing());
        findViewById(R.id.btn_setup_import).setEnabled(!ModelJobs.importing());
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

    /** The row of the import: its name and its state; the trash dismisses an error. */
    private void addImportRow() {
        View row = getLayoutInflater().inflate(R.layout.item_model, modelList, false);
        row.setTag(IMPORT_ROW);
        row.findViewById(R.id.model_divider).setVisibility(
                modelList.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        ((TextView) row.findViewById(R.id.txt_model_name)).setText(
                ModelName.base(ModelJobs.importName()));
        for (int id : new int[] {R.id.model_pills_line, R.id.img_model_expand}) {
            row.findViewById(id).setVisibility(View.GONE);
        }
        // The empty size keeps the trash at the end of its line.
        row.findViewById(R.id.model_actions).setVisibility(
                ModelJobs.phase() == ModelJobs.FAILED ? View.VISIBLE : View.GONE);
        View trash = row.findViewById(R.id.btn_model_import_dismiss);
        trash.setVisibility(View.VISIBLE);
        trash.setOnClickListener(v -> ModelJobs.dismissImport());
        row.findViewById(R.id.model_header).setClickable(false);
        showStatus(row);
        modelList.addView(row);
    }

    /**
     * Puts the row of an imported model at {@code index}: the kept
     * {@code row} updated, or a new one when null. A tap on it shows or hides
     * the details.
     */
    private void addModelRow(int index, View row, String fileName, String name,
            boolean active) {
        if (row == null) {
            row = getLayoutInflater().inflate(R.layout.item_model, modelList, false);
        } else {
            ViewGroup pills = row.findViewById(R.id.model_pills);
            pills.removeAllViews();
            pills.setVisibility(View.VISIBLE);
        }
        if (modelList.getChildAt(index) != row) {
            if (row.getParent() != null) modelList.removeView(row);
            modelList.addView(row, index);
        }
        File file = new File(ModelStore.modelsDir(this), fileName);
        row.setTag(file);
        // What the test of the model reported; null before its first test.
        ModelInfo info = ModelInfo.read(ModelInfo.file(file));
        String size = ModelImport.sizeText(file.length());
        row.findViewById(R.id.model_divider).setVisibility(
                index == 0 ? View.GONE : View.VISIBLE);
        ((TextView) row.findViewById(R.id.txt_model_name)).setText(name);
        // Invisible, not gone: the slot keeps the width of the wider one.
        row.findViewById(R.id.txt_model_active).setVisibility(
                active ? View.VISIBLE : View.INVISIBLE);
        View use = row.findViewById(R.id.btn_model_use);
        use.setVisibility(active ? View.INVISIBLE : View.VISIBLE);
        use.setOnClickListener(v -> selectModel(fileName));
        row.findViewById(R.id.btn_model_delete).setOnClickListener(v ->
                confirmDelete(fileName, name, size));
        View shown = row;
        row.findViewById(R.id.model_header).setOnClickListener(v -> {
            if (!expanded.remove(fileName)) expanded.add(fileName);
            showDetails(shown, file, info);
        });
        showDetails(row, file, info);
        showPills(row, file, info);
        showStatus(row);
        showOriginal(row, ModelJobs.original(fileName));
    }

    /**
     * The note under the row of a model just imported: its original may be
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
     * file picker ends with the screen that picked it.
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
     * megabytes. {@code result} is the test result of the model, or null.
     */
    private void showDetails(View row, File file, ModelInfo result) {
        boolean open = expanded.contains(file.getName());
        row.findViewById(R.id.img_model_expand).setRotation(open ? -90 : 90);
        View details = row.findViewById(R.id.model_details);
        details.setVisibility(open ? View.VISIBLE : View.GONE);
        if (!open) return;
        if (details.getTag() != null) {
            // Read before: only the parts of the test result can change.
            showMeasured(row, file);
            showLanguages(row, file.getName(), result);
            showTranslation(row, file.getName(), result);
            alignLabels(row);
            return;
        }
        details.setTag(file);
        showMeasured(row, file);

        long added = file.lastModified();
        setLine(row, R.id.line_model_file, R.id.txt_model_file, file.getName());
        setLine(row, R.id.line_model_added, R.id.txt_model_added, added <= 0 ? ""
                : DateUtils.formatDateTime(this, added, DateUtils.FORMAT_SHOW_DATE
                        | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH));
        new Thread(() -> {
            GgufInfo info = GgufInfo.read(file);
            if (info == null) return;
            runOnUiThread(() -> {
                setLine(row, R.id.line_model_type, R.id.txt_model_type,
                        info.typeText(file.getName()));
                setLine(row, R.id.line_model_params, R.id.txt_model_params,
                        GgufInfo.parametersText(info.parameters));
            });
        }, "model-header").start();
        showLanguages(row, file.getName(), result);
        showTranslation(row, file.getName(), result);
        alignLabels(row);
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
     * Gives every label of the details the width of the widest, so the values
     * of the measured part start where the values of part 1 start. A hidden
     * Typed language line does not count: only a model that can translate
     * shows it, and its long label would narrow the values of the others.
     */
    private static void alignLabels(View row) {
        int unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        int width = 0;
        for (int id : LABELED_LINES) {
            ViewGroup line = row.findViewById(id);
            if (id == R.id.line_model_typed && line.getVisibility() == View.GONE) continue;
            View label = line.getChildAt(0);
            label.measure(unspecified, unspecified);
            width = Math.max(width, label.getMeasuredWidth());
        }
        for (int id : LABELED_LINES) {
            ((ViewGroup) row.findViewById(id)).getChildAt(0).setMinimumWidth(width);
        }
    }

    /** Shows a line of the details with its value, or hides it when there is none. */
    private static void setLine(View row, int lineId, int valueId, String value) {
        ((TextView) row.findViewById(valueId)).setText(value);
        row.findViewById(lineId).setVisibility(value.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /**
     * The measured part of the details: Speed, Accuracy and Memory of the
     * kept test result, and Re-test; without a result only Re-test. Hidden
     * while the model is tested; Re-test is hidden while any test runs.
     */
    private void showMeasured(View row, File file) {
        row.findViewById(R.id.model_measured).setVisibility(
                ModelJobs.run(file.getPath()) != null ? View.GONE : View.VISIBLE);
        View retest = row.findViewById(R.id.btn_model_retest);
        retest.setVisibility(ModelJobs.canTest() ? View.VISIBLE : View.GONE);
        retest.setOnClickListener(v -> ModelJobs.retest(this, file));

        ModelInfo info = ModelInfo.read(ModelInfo.file(file));
        if (info == null) return;
        String reference = clipReference();
        int words = Accuracy.words(reference);
        if (words > 0) {
            // A stopped test reads "Too slow" instead of a rating word.
            setMeasured(row, R.id.line_model_speed, R.id.txt_model_speed,
                    ModelTest.speedText(info, getString(R.string.model_speed_live),
                            getString(R.string.model_speed_wait),
                            getString(R.string.model_too_slow),
                            getString(R.string.model_too_slow_speed)),
                    ModelTest.speedLevel(info), info.stopped ? 0 : R.array.rating_speed);
        }
        int percent = Accuracy.percent(reference, info.text);
        setMeasured(row, R.id.line_model_accuracy, R.id.txt_model_accuracy,
                ModelTest.accuracyText(info, percent, getString(R.string.model_accuracy),
                        getString(R.string.model_accuracy_na)),
                info.hasEnglish() ? ModelTest.accuracyLevel(percent) : -1,
                R.array.rating_accuracy);
        if (info.memKb > 0) {
            ActivityManager.MemoryInfo memory = ModelJobs.memoryInfo(this);
            setMeasured(row, R.id.line_model_memory, R.id.txt_model_memory,
                    ModelImport.sizeText(info.memKb * 1024),
                    memory != null && memory.totalMem > 0
                            ? ModelTest.memoryLevel(info.memKb, memory.totalMem) : -1,
                    R.array.rating_memory);
        }
    }

    /**
     * The pills of a collapsed row, in this order: Streaming, then Speed,
     * Accuracy and RAM of the test result {@code info}, rated as in the
     * measured part; "Not tested"
     * before the first test; none while the model is tested.
     */
    private void showPills(View row, File file, ModelInfo info) {
        ViewGroup pills = row.findViewById(R.id.model_pills);
        if (ModelJobs.run(file.getPath()) != null) return;
        if (info == null) {
            addPill(pills, getString(R.string.model_not_tested), -1);
        } else {
            String reference = clipReference();
            ActivityManager.MemoryInfo memory = ModelJobs.memoryInfo(this);
            int[] levels = ModelTest.pillLevels(info, Accuracy.words(reference),
                    Accuracy.percent(reference, info.text),
                    memory != null ? memory.totalMem : 0);
            int[] labels = {R.string.model_speed_label, R.string.model_accuracy_label,
                    R.string.model_memory_label};
            int[] words = {R.array.rating_speed, R.array.rating_accuracy,
                    R.array.rating_memory};
            String[] values = ModelTest.pillValues(info, Accuracy.percent(reference, info.text));
            // Pill order, most important first: Streaming, Speed, Accuracy, RAM.
            if (info.streaming) addStreamingPill(pills);
            for (int i = 0; i < levels.length; i++) {
                if (levels[i] < 0) continue;
                addPill(pills, getString(labels[i]) + " "
                        + getResources().getStringArray(words[i])[levels[i]] + values[i], levels[i]);
            }
        }
        pills.setVisibility(pills.getChildCount() > 0 ? View.VISIBLE : View.GONE);
    }

    /** Adds the Streaming pill: the model shows text while it listens. */
    private void addStreamingPill(ViewGroup pills) {
        TextView pill = (TextView) getLayoutInflater().inflate(R.layout.item_model_pill,
                pills, false);
        pill.setText(R.string.models_streaming);
        pill.setBackgroundTintList(ContextCompat.getColorStateList(this,
                R.color.model_streaming_pill));
        pill.setTextColor(MaterialColors.getColor(pill,
                com.google.android.material.R.attr.colorPrimary));
        pills.addView(pill);
    }

    /** Adds a pill in the color of its rating {@code level}; muted for -1. */
    private void addPill(ViewGroup pills, String text, int level) {
        TextView pill = (TextView) getLayoutInflater().inflate(R.layout.item_model_pill,
                pills, false);
        pill.setText(text);
        if (level >= 0) pill.setTextColor(ContextCompat.getColor(this, RATING_COLORS[level]));
        pills.addView(pill);
    }

    /** The colors of the rating steps of ModelTest, best to worst. */
    private static final int[] RATING_COLORS = {R.color.rating_1, R.color.rating_2,
            R.color.rating_3, R.color.rating_4, R.color.rating_5};

    /**
     * Shows a measured line, or hides it when there is no value. A rating
     * {@code level} (ModelTest, 0 best; -1 for none) colors the value and puts
     * its word from the {@code words} array before it ("Fast: ..."; 0 for the
     * color alone).
     */
    private void setMeasured(View row, int lineId, int valueId, String value, int level,
            int words) {
        if (value != null && level >= 0 && words != 0) {
            value = getString(R.string.model_rated,
                    getResources().getStringArray(words)[level], value);
        }
        setLine(row, lineId, valueId, value != null ? value : "");
        if (level < 0) return;
        ((TextView) row.findViewById(valueId)).setTextColor(
                ContextCompat.getColor(this, RATING_COLORS[level]));
    }

    /** The reference text of the test clip; "" when it can't be read. */
    private String clipReference() {
        if (clipText == null) {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                    getAssets().open(TEST_CLIP_TEXT), StandardCharsets.UTF_8))) {
                String line = in.readLine();
                clipText = line != null ? line.trim() : "";
            } catch (IOException e) {
                Log.e(TAG, "Failed to read the test clip text", e);
                return "";
            }
        }
        return clipText;
    }

    /**
     * The status of a row: "Testing model...", the seconds left and the
     * progress while its model is tested, or its red note; for the import
     * row its copy, its test or its error.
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
            } else if (phase != ModelJobs.NONE) {
                showTesting(row, ModelJobs.importRun());
            } else {
                setStatus(row, null, "", -1, false);
            }
            return;
        }
        File file = (File) row.getTag();
        ModelTest.Run run = ModelJobs.run(file.getPath());
        int note = ModelJobs.note(file.getName());
        if (run != null) {
            showTesting(row, run);
        } else {
            setStatus(row, note != 0 ? getString(note) : null, "", -1, true);
        }
    }

    /** "Testing model...", the seconds left and the progress; null: the test waits to start. */
    private void showTesting(View row, ModelTest.Run run) {
        long left = run != null ? run.secondsLeft(SystemClock.elapsedRealtime()) : -1;
        setStatus(row, getString(R.string.model_testing),
                left < 0 ? "" : getString(R.string.auto_stop_seconds, left),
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
        // Start in Downloads; a provider that does not know the URI ignores it.
        intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildRootUri(
                "com.android.providers.downloads.documents", "downloads"));
        try {
            startActivityForResult(intent, REQ_PICK_MODEL);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot open the file picker", e);
            snackbar(getString(R.string.setup_not_available));
        }
    }

    /** The picked file: imported in its own row (ModelJobs). */
    private void onModelPicked(Uri uri) {
        if (uri == null) return;
        ModelJobs.startImport(this, uri, queryDisplayName(uri), querySize(uri));
    }

    /** The display name the provider reports for a document, or null. */
    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to query display name", e);
        }
        return null;
    }

    private long querySize(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.SIZE);
                if (idx >= 0 && !c.isNull(idx)) return c.getLong(idx);
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to query size", e);
        }
        return -1;
    }

    // --- Model test ---------------------------------------------------------

    /**
     * Reads a 16 kHz mono 16-bit PCM WAV from assets into float samples. Only
     * handles the format the bundled clip is stored in; no general WAV support.
     */
    private float[] readWavAsset(String name) throws IOException {
        byte[] bytes;
        try (java.io.InputStream in = getAssets().open(name);
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[64 * 1024];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            bytes = out.toByteArray();
        }

        // Find the "data" chunk instead of assuming a 44-byte header.
        int offset = 12;
        while (offset + 8 <= bytes.length) {
            int chunkSize = (bytes[offset + 4] & 0xff) | ((bytes[offset + 5] & 0xff) << 8)
                    | ((bytes[offset + 6] & 0xff) << 16) | ((bytes[offset + 7] & 0xff) << 24);
            if (bytes[offset] == 'd' && bytes[offset + 1] == 'a'
                    && bytes[offset + 2] == 't' && bytes[offset + 3] == 'a') {
                int start = offset + 8;
                int count = Math.min(chunkSize, bytes.length - start) / 2;
                float[] samples = new float[count];
                for (int i = 0; i < count; i++) {
                    int lo = bytes[start + 2 * i] & 0xff;
                    int hi = bytes[start + 2 * i + 1];
                    samples[i] = ((hi << 8) | lo) / 32768.0f;
                }
                return samples;
            }
            offset += 8 + chunkSize + (chunkSize & 1);
        }
        throw new IOException("no data chunk in " + name);
    }

    // Called from Rust with the engine status while it loads. The main screen
    // does not show it; the keyboard shows engine errors.
    public void onStatusUpdate(String status) {
        Log.d(TAG, "engine: " + status);
    }

    /** Tests a model file with the test clip; the native test reports to this activity. */
    void startModelTest(String path) {
        new Thread(() -> {
            float[] samples;
            try {
                samples = readWavAsset(TEST_CLIP);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "Failed to read the test clip", e);
                // No result: the row leaves the testing state.
                ModelJobs.onTestResult(path, "", "");
                return;
            }
            testModelNative(path, samples, samples.length);
        }, "model-test-start").start();
    }

    // Called from Rust while a model test runs: the percent of the clip done,
    // -1 when not known (batch model). The first call marks the start of the
    // timed run. This activity may be gone by then: ModelJobs takes it.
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

    private native void initNative(MainActivity activity);

    private native void reloadModelNative(MainActivity activity);

    private native void testModelNative(String modelPath, float[] samples, int length);

    native void cancelModelTestNative();

    /** The device speed score (src/speed.rs), about 1 s: call it off the main thread. 0 or less = failed. */
    private static native float speedScoreNative();
}
