package com.ionecho.privatevoicekeyboard;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * All settings, one row each: title, description and the current value. A
 * tap opens a pick list, a dialog or an editor. Each setting is a file in
 * filesDir, read by the keyboard, the voice input popup and the engine.
 */
public class SettingsActivity extends AppCompatActivity {
    private static final String TAG = "SettingsActivity";
    static final String LANGUAGE_FILE = "model_language";
    /** Marker file: "Transcribe while listening" is off. */
    static final String TRANSCRIBE_LISTENING_OFF = "transcribe_listening_off";

    /** "Transcribe while listening", default ON: its marker file is the opt-out. */
    static boolean transcribeWhileListening(Context context) {
        return !new File(context.getFilesDir(), TRANSCRIBE_LISTENING_OFF).exists();
    }

    /**
     * Locales offered in the language list when the active model reports no
     * languages. The empty tag is the model's automatic mode; display names
     * come from {@link Locale#getDisplayName()}, so they follow the device
     * language without needing translations. Tags a model doesn't support are
     * degraded by the engine at run time.
     */
    private static final String[] LANGUAGE_TAGS = {
            "", "bg-BG", "hr-HR", "cs-CZ", "da-DK", "nl-NL", "en-US", "en-GB",
            "et-EE", "fi-FI", "fr-FR", "de-DE", "el-GR", "hu-HU", "it-IT",
            "lv-LV", "lt-LT", "mt-MT", "pl-PL", "pt-PT", "pt-BR", "ro-RO",
            "ru-RU", "sk-SK", "sl-SI", "es-ES", "sv-SE", "uk-UA",
            "ar-SA", "zh-CN", "hi-IN", "ja-JP", "ko-KR", "tr-TR",
    };
    /** Present once the first run decided the Spoken language default. */
    private static final String LANGUAGE_DEFAULT_FILE = "model_language_default";

    /**
     * On the first run of a new install, with no Spoken language stored,
     * sets it to the device language when the list has it; else it stays
     * Auto. An update of an older install keeps its setting.
     */
    static void initLanguage(Context ctx) {
        if (!ModelStore.readConfig(ctx, LANGUAGE_DEFAULT_FILE).isEmpty()) return;
        ModelStore.writeConfig(ctx, LANGUAGE_DEFAULT_FILE, "1");
        if (!ModelStore.readConfig(ctx, LANGUAGE_FILE).isEmpty()) return;
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (info.firstInstallTime != info.lastUpdateTime) return;
        } catch (PackageManager.NameNotFoundException e) {
            return;
        }
        Locale device = Resources.getSystem().getConfiguration().getLocales().get(0);
        ModelStore.writeConfig(ctx, LANGUAGE_FILE,
                Languages.deviceDefault(Arrays.asList(LANGUAGE_TAGS), device.toLanguageTag()));
    }

    /** The first-letter modes in the order of the pick list, and their names. */
    private static final String[] FIRST_MODES = {
            TextRules.FIRST_UNCHANGED, TextRules.FIRST_SMART, TextRules.FIRST_LOWER};
    private static final int[] FIRST_NAMES = {
            R.string.first_letter_unchanged, R.string.first_letter_smart,
            R.string.first_letter_lower};

    private LinearLayout list;
    /** Each one shows the current value of one row. */
    private final List<Runnable> refreshers = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setSupportActionBar(findViewById(R.id.toolbar));
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        list = findViewById(R.id.settings_list);
        ((TextView) findViewById(R.id.txt_version)).setText("v" + BuildConfig.VERSION_NAME);

        addHeader(R.string.settings_dictation);
        addRow(R.string.setting_language, R.string.setting_language_desc,
                () -> languageName(ModelStore.readConfig(this, LANGUAGE_FILE)),
                v -> pickLanguage());
        // Auto-start recording and pause audio default to ON; their marker
        // files are the opt-outs.
        addOnOffRow(R.string.setting_auto_record, R.string.setting_auto_record_desc,
                "auto_record_off", true);
        addOnOffRow(R.string.setting_pause_audio, R.string.setting_pause_audio_desc,
                "pause_audio_off", true);
        // Default ON; its marker file is the opt-out.
        addOnOffRow(R.string.setting_transcribe_listening,
                R.string.setting_transcribe_listening_desc, TRANSCRIBE_LISTENING_OFF, true);
        // Default OFF. Its notification needs the permission on Android 13+.
        addOnOffRow(R.string.setting_keep_listening, R.string.setting_keep_listening_desc,
                ListeningService.KEEP_LISTENING, false, this::askNotifications);

        addHeader(R.string.settings_text);
        addRow(R.string.setting_first_letter, R.string.setting_first_letter_desc,
                () -> getString(FIRST_NAMES[firstLetterIndex()]), v -> pickFirstLetter());
        addRow(R.string.setting_strip_trailing, R.string.setting_strip_trailing_desc,
                this::stripValue, v -> editStripMarks());
        addRow(R.string.setting_replace_rules, R.string.setting_replace_rules_desc,
                this::replaceRulesValue, v -> open(ReplaceRulesActivity.class));
        addOnOffRow(R.string.setting_select_transcription,
                R.string.setting_select_transcription_desc, "select_transcription", false);

        addHeader(R.string.settings_keyboard);
        addRow(R.string.setting_extra_keys, R.string.setting_extra_keys_desc,
                this::extraKeysValue, v -> open(ExtraKeysActivity.class));
        addAutoStopRow(R.string.setting_auto_stop_keyboard_desc, AutoStop.KEYBOARD,
                AutoStop.KEYBOARD_DEFAULT);

        // A help icon at the right of the header opens the setup help.
        TextView otherApps = addHeader(R.string.settings_other_apps);
        otherApps.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_help, 0);
        otherApps.setCompoundDrawableTintList(otherApps.getTextColors());
        otherApps.setOnClickListener(v -> VoiceInputHelp.showHelp(this));
        ViewCompat.replaceAccessibilityAction(otherApps, AccessibilityActionCompat.ACTION_CLICK,
                getString(R.string.btn_voice_help), null);
        addAutoStopRow(R.string.setting_auto_stop_other_desc, AutoStop.OTHER,
                AutoStop.OTHER_DEFAULT);

        addHeader(R.string.settings_model_test);
        int[] audioNames = {R.string.test_audio_fleurs, R.string.test_audio_mine};
        addRow(R.string.setting_test_audio, R.string.setting_test_audio_desc,
                () -> getString(audioNames[Recording.selected(this) ? 1 : 0]),
                v -> showChoice(R.string.setting_test_audio,
                        new CharSequence[] {getString(audioNames[0]), getString(audioNames[1])},
                        Recording.selected(this) ? 1 : 0,
                        which -> ModelStore.writeConfig(this, Recording.SOURCE_FILE,
                                which == 1 ? Recording.MINE : "")));
        addRecordingRow();
        addRetestAllButton();
        addTestMissingButton();
        addNote(R.string.test_audio_credit);
    }

    @Override
    protected void onStart() {
        super.onStart();
        // The tests of Re-test all models run and show while this screen shows.
        ModelJobs.attachSettings(this);
    }

    @Override
    protected void onStop() {
        ModelJobs.detachSettings(this);
        super.onStop();
    }

    /** A test started, ended or was queued: Re-test all models follows. */
    void onModelJobsChanged() {
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Also after the editors, which change their rows' values.
        refresh();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        VoiceInputHelp.showTestResult(this, requestCode, resultCode, data);
    }

    private TextView addHeader(int textRes) {
        TextView header = (TextView) getLayoutInflater()
                .inflate(R.layout.item_setting_header, list, false);
        header.setText(textRes);
        list.addView(header);
        return header;
    }

    /** Adds a row; {@code value} reads the text at the right from the files. */
    private void addRow(int titleRes, int descRes, Supplier<String> value,
            View.OnClickListener onClick) {
        View row = getLayoutInflater().inflate(R.layout.item_setting, list, false);
        ((TextView) row.findViewById(R.id.txt_setting_title)).setText(titleRes);
        ((TextView) row.findViewById(R.id.txt_setting_desc)).setText(descRes);
        TextView valueView = row.findViewById(R.id.txt_setting_value);
        refreshers.add(() -> valueView.setText(value.get()));
        row.setOnClickListener(onClick);
        list.addView(row);
    }

    /**
     * A row for a marker file: with {@code defaultOn}, the file turns the
     * setting off; otherwise it turns it on.
     */
    private void addOnOffRow(int titleRes, int descRes, String marker, boolean defaultOn) {
        addOnOffRow(titleRes, descRes, marker, defaultOn, null);
    }

    /** The same; {@code onTurnOn} runs when the user picks On. */
    private void addOnOffRow(int titleRes, int descRes, String marker, boolean defaultOn,
            Runnable onTurnOn) {
        addRow(titleRes, descRes,
                () -> getString(isOn(marker, defaultOn)
                        ? R.string.setting_on : R.string.setting_off),
                v -> showChoice(titleRes,
                        new CharSequence[] {getString(R.string.setting_on),
                                getString(R.string.setting_off)},
                        isOn(marker, defaultOn) ? 0 : 1,
                        which -> {
                            ModelStore.setMarker(this, marker, (which == 0) != defaultOn);
                            if (which == 0 && onTurnOn != null) onTurnOn.run();
                        }));
    }

    private void askNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
        }
    }

    private boolean isOn(String marker, boolean defaultOn) {
        return ModelStore.hasMarker(this, marker) != defaultOn;
    }

    private void refresh() {
        for (Runnable r : refreshers) r.run();
    }

    /** The pick list of a row: a tap on an item saves it and closes the list. */
    private void showChoice(int titleRes, CharSequence[] items, int checked, IntConsumer onPick) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setSingleChoiceItems(items, checked, (dialog, which) -> {
                    dialog.dismiss();
                    onPick.accept(which);
                    refresh();
                })
                .show();
    }

    /**
     * The My recording row, shown while it is the test audio: how many
     * sentences are recorded; Export (when all are), Import, and Edit, which
     * opens the recorder.
     */
    private void addRecordingRow() {
        View row = getLayoutInflater().inflate(R.layout.item_setting_button, list, false);
        ((TextView) row.findViewById(R.id.txt_setting_title)).setText(R.string.test_audio_mine);
        TextView status = row.findViewById(R.id.txt_setting_desc);
        TextView edit = row.findViewById(R.id.btn_setting);
        edit.setText(R.string.recording_edit);
        edit.setOnClickListener(v -> {
            // Not while a model test runs, which may read the sentences.
            if (ModelJobs.testing()) {
                Toast.makeText(this, R.string.recording_import_testing, Toast.LENGTH_SHORT).show();
                return;
            }
            open(RecordActivity.class);
        });
        ViewGroup line = (ViewGroup) edit.getParent();
        View files = getLayoutInflater().inflate(R.layout.recording_file_buttons, line, false);
        line.addView(files, line.indexOfChild(edit));
        View export = files.findViewById(R.id.btn_export);
        export.setOnClickListener(v -> exportLauncher.launch(
                Recording.exportName(Recording.scriptId(this))));
        files.findViewById(R.id.btn_import).setOnClickListener(v -> importLauncher.launch(
                new String[] {"audio/wav", "audio/x-wav", "audio/*"}));
        refreshers.add(() -> {
            row.setVisibility(Recording.selected(this) ? View.VISIBLE : View.GONE);
            int n = Recording.recordedCount(this);
            int total = Recording.sentences(this).length;
            status.setText(n == 0 ? getString(R.string.recording_none)
                    : getString(R.string.recording_status, n, total));
            export.setEnabled(n == total);
        });
        list.addView(row);
    }

    /** Export: one WAV of all sentences, see {@link Recording#exportWav}. */
    private final ActivityResultLauncher<String> exportLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("audio/wav"), uri -> {
                if (uri == null) return;
                Context app = getApplicationContext();
                String script = Recording.scriptId(this);
                new Thread(() -> {
                    int message = R.string.recording_exported;
                    try (OutputStream out = app.getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new IOException("no stream");
                        out.write(Recording.exportWav(script, Recording.pcmAll(app)));
                    } catch (IOException | RuntimeException e) {
                        Log.w(TAG, "Export failed", e);
                        message = R.string.recording_file_error;
                    }
                    int shown = message;
                    runOnUiThread(() -> Toast.makeText(app, shown, Toast.LENGTH_SHORT).show());
                }).start();
            });

    /** Import: replaces the recording with a file of Export, after a check. */
    private final ActivityResultLauncher<String[]> importLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri == null) return;
                Context app = getApplicationContext();
                int count = Recording.sentences(this).length;
                String script = Recording.scriptId(this);
                new Thread(() -> {
                    int message;
                    List<byte[]> pcm = null;
                    try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("no stream");
                        pcm = Recording.importWav(Recording.readAll(in, Recording.MAX_IMPORT),
                                script, count);
                        message = 0;
                    } catch (Recording.BadFile e) {
                        message = e.message;
                    } catch (IOException | RuntimeException e) {
                        Log.w(TAG, "Import failed", e);
                        message = R.string.recording_file_error;
                    }
                    int shown = message;
                    List<byte[]> sentences = pcm;
                    runOnUiThread(() -> {
                        if (sentences == null) {
                            Toast.makeText(app, shown, Toast.LENGTH_SHORT).show();
                        } else if (isFinishing() || isDestroyed()) {
                            return;
                        } else if (Recording.recordedCount(this) > 0) {
                            new MaterialAlertDialogBuilder(this)
                                    .setMessage(R.string.recording_replace)
                                    .setPositiveButton(R.string.recording_replace_ok,
                                            (d, w) -> saveImport(sentences))
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show();
                        } else {
                            saveImport(sentences);
                        }
                    });
                }).start();
            });

    /**
     * Writes the sentences of an import and shows them in the row; not
     * while a model test runs, which may read them.
     */
    private void saveImport(List<byte[]> pcm) {
        Context app = getApplicationContext();
        if (ModelJobs.testing()) {
            Toast.makeText(app, R.string.recording_import_testing, Toast.LENGTH_SHORT).show();
            return;
        }
        new Thread(() -> {
            int message = R.string.recording_imported;
            try {
                Recording.writeAll(app, pcm);
            } catch (IOException e) {
                Log.w(TAG, "Import failed", e);
                message = R.string.recording_file_error;
            }
            int shown = message;
            runOnUiThread(() -> {
                Toast.makeText(app, shown, Toast.LENGTH_SHORT).show();
                refresh();
            });
        }).start();
    }

    /** Re-test all models, which turns into Stop tests while a test runs or waits. */
    private void addRetestAllButton() {
        View row = getLayoutInflater().inflate(R.layout.item_setting_action, list, false);
        TextView button = row.findViewById(R.id.btn_setting);
        button.setOnClickListener(v -> {
            if (ModelJobs.busy()) {
                ModelJobs.stopTests();
            } else {
                ModelJobs.retestAll(this);
            }
        });
        refreshers.add(() -> button.setText(ModelJobs.busy() ? R.string.model_stop_tests
                : R.string.setting_retest_all));
        list.addView(row);
    }

    /**
     * Test missing: tests the models without a clean result
     * ({@link ModelJobs#missing}); hidden while tests run or when there are none.
     */
    private void addTestMissingButton() {
        View row = getLayoutInflater().inflate(R.layout.item_setting_action, list, false);
        TextView button = row.findViewById(R.id.btn_setting);
        button.setText(R.string.setting_test_missing);
        button.setOnClickListener(v -> ModelJobs.testMissing(this));
        refreshers.add(() -> row.setVisibility(!ModelJobs.busy()
                && !ModelJobs.missing(this).isEmpty() ? View.VISIBLE : View.GONE));
        list.addView(row);
    }

    /** A line of small text, centered under the rows of its section. */
    private void addNote(int textRes) {
        TextView note = (TextView) getLayoutInflater()
                .inflate(R.layout.item_setting_note, list, false);
        note.setText(textRes);
        list.addView(note);
    }

    private void open(Class<?> activity) {
        try {
            startActivity(new Intent(this, activity));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "Cannot open " + activity.getSimpleName(), e);
        }
    }

    // --- Spoken language ----------------------------------------------------

    /**
     * "Auto", then only the languages of the active model when its test
     * reported them; else the full list.
     */
    private void pickLanguage() {
        String stored = ModelStore.readConfig(this, LANGUAGE_FILE);
        Locale display = Locale.getDefault();

        List<String> spoken = activeModelLanguages();
        List<String> tags;
        int checked;
        if (!spoken.isEmpty()) {
            tags = Languages.choices(spoken, display);
            // A stored language the model does not list checks nothing.
            checked = Languages.indexOf(tags, stored);
        } else {
            tags = new ArrayList<>(Arrays.asList(LANGUAGE_TAGS));
            // A value from an older version (free-text field) stays selectable.
            if (!stored.isEmpty() && !tags.contains(stored)) {
                tags.add(stored);
            }
            checked = Math.max(0, tags.indexOf(stored));
        }

        CharSequence[] labels = new CharSequence[tags.size()];
        for (int i = 0; i < labels.length; i++) {
            String tag = tags.get(i);
            labels[i] = tag.isEmpty()
                    ? getString(R.string.setting_language_auto)
                    : Languages.name(tag, display) + " (" + tag + ")";
        }
        showChoice(R.string.setting_language, labels, checked,
                which -> ModelStore.writeConfig(this, LANGUAGE_FILE, tags.get(which)));
    }

    /** The languages the test of the active model reported; empty when not known. */
    private List<String> activeModelLanguages() {
        String active = ModelStore.activeModel(this);
        ModelInfo info = active.isEmpty() ? null
                : ModelInfo.read(ModelInfo.file(new File(ModelStore.modelsDir(this), active)));
        return info != null ? info.languages : Collections.emptyList();
    }

    /** "Auto", or the name of the language in the device language. */
    private String languageName(String tag) {
        if (tag.isEmpty()) return getString(R.string.setting_language_auto);
        return Languages.name(tag, Locale.getDefault());
    }

    // --- First letter -------------------------------------------------------

    private int firstLetterIndex() {
        return Math.max(0, Arrays.asList(FIRST_MODES)
                .indexOf(TextRules.readFirstLetter(getFilesDir())));
    }

    private void pickFirstLetter() {
        CharSequence[] items = {
                withSubText(R.string.first_letter_unchanged, R.string.first_letter_unchanged_desc),
                withSubText(R.string.first_letter_smart, R.string.first_letter_smart_desc),
                getString(R.string.first_letter_lower)};
        showChoice(R.string.setting_first_letter, items, firstLetterIndex(),
                which -> ModelStore.writeConfig(this, TextRules.FIRST_LETTER, FIRST_MODES[which]));
    }

    /** A pick list item with a smaller grey line below it. */
    private CharSequence withSubText(int textRes, int subRes) {
        SpannableStringBuilder sb = new SpannableStringBuilder(getString(textRes)).append('\n');
        int start = sb.length();
        sb.append(getString(subRes));
        int grey = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnSurfaceVariant, Color.GRAY);
        sb.setSpan(new RelativeSizeSpan(0.85f), start, sb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(grey), start, sb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sb;
    }

    // --- Trailing punctuation -----------------------------------------------

    /** The value of the row: the marks removed from the end, in words. */
    private String stripValue() {
        String[] strip = TextRules.readStripMarks(getFilesDir());
        return TextRules.stripSummary(strip[0], strip[1], markNames(),
                getString(R.string.strip_none));
    }

    /** The names of TextRules.NAMED_MARKS, in that order. */
    private String[] markNames() {
        return new String[] {
                getString(R.string.strip_name_period), getString(R.string.strip_name_comma),
                getString(R.string.strip_name_question),
                getString(R.string.strip_name_exclamation),
                getString(R.string.strip_name_colon), getString(R.string.strip_name_semicolon)};
    }

    /** A check box per named mark, and a field for any other marks. */
    private void editStripMarks() {
        View view = getLayoutInflater().inflate(R.layout.dialog_strip_trailing, null);
        LinearLayout boxes = view.findViewById(R.id.strip_marks);
        EditText otherField = view.findViewById(R.id.edit_strip_other);
        String[] strip = TextRules.readStripMarks(getFilesDir());
        String chars = strip[0];
        String[] names = markNames();
        CheckBox[] checks = new CheckBox[names.length];
        for (int i = 0; i < names.length; i++) {
            char mark = TextRules.NAMED_MARKS.charAt(i);
            checks[i] = new MaterialCheckBox(this);
            checks[i].setText(mark + " " + names[i]);
            checks[i].setChecked(chars.indexOf(mark) >= 0);
            boxes.addView(checks[i]);
        }
        otherField.setText(TextRules.otherMarks(chars, strip[1]));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.setting_strip_trailing)
                .setView(view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.replace_rule_save, (d, w) -> {
                    StringBuilder checked = new StringBuilder();
                    for (int i = 0; i < checks.length; i++) {
                        if (checks[i].isChecked()) checked.append(TextRules.NAMED_MARKS.charAt(i));
                    }
                    String other = otherField.getText() == null
                            ? "" : otherField.getText().toString().trim();
                    // An empty file means no characters; a missing one means ".".
                    TextRules.writeStripChars(getFilesDir(), checked.toString());
                    ModelStore.writeConfig(this, TextRules.STRIP_OTHER, other);
                    ModelStore.setMarker(this, TextRules.STRIP_TRAILING_OFF,
                            checked.length() == 0 && other.isEmpty());
                    refresh();
                })
                .show();
    }

    // --- Editors ------------------------------------------------------------

    private String replaceRulesValue() {
        if (ModelStore.hasMarker(this, TextRules.REPLACE_OFF)) {
            return getString(R.string.setting_off);
        }
        int n = TextRules.loadRules(getFilesDir()).size();
        return getResources().getQuantityString(R.plurals.replace_rules_count, n, n);
    }

    private String extraKeysValue() {
        int n = ExtraKeys.count(ExtraKeys.load(getFilesDir()));
        return n == 0 ? getString(R.string.extra_key_none)
                : getResources().getQuantityString(R.plurals.extra_keys_count, n, n);
    }

    // --- Auto-stop after silence --------------------------------------------

    /** A row for an auto-stop value file; its pick list offers AutoStop.CHOICES. */
    private void addAutoStopRow(int descRes, String file, int defaultSeconds) {
        String[] labels = new String[AutoStop.CHOICES.length];
        for (int i = 0; i < labels.length; i++) {
            int seconds = AutoStop.CHOICES[i];
            labels[i] = seconds == 0 ? getString(R.string.auto_stop_never)
                    : getString(R.string.auto_stop_seconds, seconds);
        }
        addRow(R.string.setting_auto_stop_title, descRes,
                () -> labels[autoStopIndex(file, defaultSeconds)],
                v -> showChoice(R.string.setting_auto_stop_title, labels,
                        autoStopIndex(file, defaultSeconds),
                        which -> ModelStore.writeConfig(this, file,
                                AutoStop.value(which, defaultSeconds))));
    }

    private int autoStopIndex(String file, int defaultSeconds) {
        return AutoStop.index(ModelStore.readConfig(this, file), defaultSeconds);
    }
}
