package dev.notune.transcribe;

import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.snackbar.Snackbar;

import java.io.IOException;

public class MainActivity extends AppCompatActivity {
    private static final String TAG = "MainActivity";
    private static final int PERM_REQ_CODE = 101;
    // Setup markers in filesDir.
    private static final String MIC_BLOCKED = "mic_blocked";
    private static final String VOICE_SKIPPED = "setup_voice_skipped";
    private static final String SETUP_HIDDEN = "setup_hidden";
    /** The default speech recognition service, a Settings.Secure key Android does not publish. */
    private static final String VOICE_RECOGNITION_SERVICE = "voice_recognition_service";

    /** The line, the details and the title of each Setup step, in step order. */
    private static final int[] STEP_LINES = {R.id.step_model, R.id.step_mic,
            R.id.step_keyboard_on, R.id.step_keyboard_pick, R.id.step_voice};
    private static final int[] STEP_DETAILS = {R.id.step_model_details, R.id.step_mic_details,
            R.id.step_keyboard_on_details, R.id.step_keyboard_pick_details,
            R.id.step_voice_details};
    private static final int[] STEP_TITLES = {R.string.setup_model, R.string.setup_mic,
            R.string.setup_keyboard_on, R.string.setup_keyboard_pick, R.string.setup_voice};

    static {
        try {
            System.loadLibrary("c++_shared");
        } catch (UnsatisfiedLinkError e) {
            Log.w(TAG, "Failed to load c++_shared", e);
        }
        System.loadLibrary("android_transcribe_app");
    }

    private TextView statusText;
    private Button benchButton;
    private TextView benchResultText;
    private Button modelsButton;
    private boolean benchRunning;
    private SetupState setup;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusText = findViewById(R.id.text_status);

        modelsButton = findViewById(R.id.btn_models);
        modelsButton.setOnClickListener(v ->
                startActivity(new Intent(this, ModelsActivity.class)));

        benchButton = findViewById(R.id.btn_benchmark);
        benchResultText = findViewById(R.id.text_bench_result);
        benchButton.setOnClickListener(v -> runBenchmark());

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
    protected void onResume() {
        super.onResume();
        // Re-check on return from the keyboard chooser, settings, or a test run.
        updateSetup();
        updateModelState();
        // (Re)load the engine: on first start, and after models were added or
        // removed. Reports "Ready" right away if it is already loaded.
        initNative(this);
    }

    /**
     * Without any speech model (F-Droid builds start without one), nothing
     * that transcribes can work: say so in red and lead to the models screen.
     */
    private void updateModelState() {
        boolean hasModel = ModelStore.hasAnyModel(this);
        statusText.setVisibility(hasModel ? View.VISIBLE : View.GONE);
        modelsButton.setText(hasModel ? R.string.btn_models : R.string.btn_add_model);
        benchButton.setEnabled(hasModel && !benchRunning);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // The keyboard picker is a dialog: closing it gives the focus back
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
        findViewById(R.id.btn_setup_other_models).setOnClickListener(v ->
                openUrl(ModelStore.BROWSE_URL));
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
        findViewById(R.id.btn_setup_keyboard_pick).setOnClickListener(v -> showKeyboardPicker());
        findViewById(R.id.btn_setup_voice).setOnClickListener(v -> openVoiceInputSettings());
        findViewById(R.id.btn_setup_voice_try).setOnClickListener(v ->
                VoiceInputHelp.launchTest(this));
        findViewById(R.id.btn_setup_skip).setOnClickListener(v ->
                setSetupMarker(VOICE_SKIPPED, true));
        View voiceLine = findViewById(R.id.step_voice);
        voiceLine.findViewById(R.id.step_skipped).setOnClickListener(v ->
                setSetupMarker(VOICE_SKIPPED, false));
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
                ModelStore.hasMarker(this, MIC_BLOCKED), isKeyboardEnabled(),
                isKeyboardChosen(), isVoiceInputDefault(),
                ModelStore.hasMarker(this, VOICE_SKIPPED), ModelStore.hasMarker(this, SETUP_HIDDEN));

        findViewById(R.id.card_setup).setVisibility(
                setup.card == SetupState.CARD_HIDDEN ? View.GONE : View.VISIBLE);
        findViewById(R.id.setup_complete).setVisibility(
                setup.card == SetupState.CARD_COMPLETE ? View.VISIBLE : View.GONE);
        findViewById(R.id.setup_steps).setVisibility(
                setup.card == SetupState.CARD_STEPS ? View.VISIBLE : View.GONE);
        for (int i = 0; i < SetupState.STEPS; i++) {
            showStep(i, setup.step(i));
        }

        View voiceLine = findViewById(R.id.step_voice);
        int voice = setup.step(SetupState.VOICE);
        voiceLine.findViewById(R.id.step_help).setVisibility(
                voice == SetupState.CURRENT ? View.VISIBLE : View.GONE);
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

    /** Step 3: this keyboard is in the list of enabled keyboards. */
    private boolean isKeyboardEnabled() {
        try {
            return RecognizeActivity.isKeyboard(this, getPackageName());
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot read the enabled keyboards", e);
            return false;
        }
    }

    /** Step 4: this keyboard is the current one. */
    private boolean isKeyboardChosen() {
        return isOurComponent(secureSetting(Settings.Secure.DEFAULT_INPUT_METHOD));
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

    private void showKeyboardPicker() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showInputMethodPicker();
                return;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Cannot show the keyboard picker", e);
        }
        snackbar(getString(R.string.setup_not_available));
    }

    /**
     * Step 5 "Set up": the Android voice input settings, else the default apps
     * settings, the closest screen, else the help.
     */
    private void openVoiceInputSettings() {
        if (!tryStart(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                && !tryStart(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) {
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
        VoiceInputHelp.showTestResult(this, requestCode, resultCode, data);
        // onResume() also refreshes, but do it here too for an immediate update.
        updateSetup();
    }

    private void snackbar(String message) {
        Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG).show();
    }

    private void checkAndRequestPermissions() {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, PERM_REQ_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == PERM_REQ_CODE) {
            // Denied while Android shows no rationale: it will not ask again,
            // so the mic is blocked. An empty result is a cancelled request.
            if (grantResults != null && grantResults.length > 0
                    && grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                ModelStore.setMarker(this, MIC_BLOCKED, !shouldShowRequestPermissionRationale(
                        android.Manifest.permission.RECORD_AUDIO));
            }
            updateSetup();
        }
    }

    // --- Benchmark ----------------------------------------------------------

    /**
     * Transcribes the bundled test clip through the active model and shows the
     * speed as a real-time factor. The clip is a fixed English recording so
     * results are comparable across models and devices; the run uses the
     * current model settings (language hint, translate).
     */
    private void runBenchmark() {
        benchRunning = true;
        benchButton.setEnabled(false);
        benchResultText.setVisibility(View.VISIBLE);
        benchResultText.setText(R.string.bench_running);

        new Thread(() -> {
            float[] samples;
            try {
                samples = readWavAsset("bench.wav");
            } catch (IOException e) {
                Log.e(TAG, "Failed to read benchmark clip", e);
                runOnUiThread(() -> {
                    benchResultText.setText(getString(R.string.bench_error, e.getMessage()));
                    benchRunning = false;
                    benchButton.setEnabled(true);
                });
                return;
            }
            benchmarkNative(this, samples, samples.length);
        }, "benchmark-load").start();
    }

    // Called from Rust when the benchmark run finishes.
    public void onBenchmarkResult(float audioSecs, float computeSecs, String error) {
        runOnUiThread(() -> {
            benchRunning = false;
            benchButton.setEnabled(true);
            benchResultText.setVisibility(View.VISIBLE);
            if (error != null && !error.isEmpty()) {
                benchResultText.setText(getString(R.string.bench_error, error));
            } else {
                benchResultText.setText(getString(R.string.bench_result,
                        String.format(java.util.Locale.getDefault(), "%.1f", audioSecs),
                        String.format(java.util.Locale.getDefault(), "%.1f", computeSecs),
                        String.format(java.util.Locale.getDefault(), "%.1f",
                                computeSecs > 0 ? audioSecs / computeSecs : 0)));
            }
        });
    }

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

    // Called from Rust
    public void onStatusUpdate(String status) {
        runOnUiThread(() -> {
            statusText.setText(ModelStore.displayStatus(this, status));
        });
    }

    // Called from Rust while a model test runs: the percent of the clip done,
    // -1 when not known (batch model). The first call marks the start of the
    // timed run.
    public void onModelTestProgress(String modelPath, int percent) {
        Log.d(TAG, "model test " + modelPath + ": " + percent + "%");
    }

    // Called from Rust once per testModelNative call: the info lines that
    // ModelInfo.parse reads, or a non-empty error.
    public void onModelTestResult(String modelPath, String info, String error) {
        Log.i(TAG, "model test " + modelPath + ": "
                + (error != null && !error.isEmpty() ? error : info));
    }

    private native void initNative(MainActivity activity);

    private native void benchmarkNative(MainActivity activity, float[] samples, int length);

    private native void testModelNative(String modelPath, float[] samples, int length);

    private native void cancelModelTestNative();
}
