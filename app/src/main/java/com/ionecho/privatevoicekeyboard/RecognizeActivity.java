package com.ionecho.privatevoicekeyboard;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.TextUtils;
import android.util.Log;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.content.pm.PackageManager;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.Lifecycle;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;

public class RecognizeActivity extends AppCompatActivity {

    private static final String TAG = "PrivateVoiceKeyboard";
    /** How long a keyboard gets to insert the result before it is copied. */
    private static final long CLIPBOARD_DELAY_MS = 1000;
    /** The panel sends the text as recognized: no text rules. */
    private static final TextRules NO_RULES = new TextRules(TextRules.FIRST_UNCHANGED, "", "",
            Collections.<TextRules.Rule>emptyList());

    static {
        try {
            System.loadLibrary("c++_shared");
            System.loadLibrary("private_voice_keyboard");
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to load native libraries", e);
        }
    }

    private TextView status;
    private TextView hint;
    private View recordContainer;
    private View recordCircle;
    private ImageView micIcon;
    private ProgressBar progress;
    private boolean isRecording = false;
    // Stopped; the final text of the recording is still to come.
    private boolean busy = false;
    // "Done" (or auto-stop) waits for that text, then sends.
    private boolean donePending = false;
    // Sent, or left without sending: late callbacks change nothing.
    private boolean closed = false;
    /** Why the last recording gave no text (onNoText), shown as the status for a while. */
    private int noText = 0;
    private final Runnable clearNoText = () -> {
        boolean shown = noText != 0 && TextUtils.equals(status.getText(), getString(noText));
        noText = 0;
        if (shown) showState();
    };
    private boolean nativeStarted = false;
    private MicLevelView micLevel;
    // The text so far, edited by the dictation code through its own connection.
    private EditText preview;
    private InputConnection previewConnection;
    private Dictation dictation;
    // A batch recording cut at pauses: its pieces, in order.
    private final SegmentQueue<Void> segments = new SegmentQueue<>();
    // Some text of this recording is in the preview.
    private boolean heard = false;
    private final AudioFocusPauser audioPauser = new AudioFocusPauser();
    private boolean pauseAudioActive = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Made again after a change such as dark mode: the panel before it
        // canceled its recording when it stopped, so this one closes too.
        if (savedInstanceState != null) {
            closed = true;
            setResult(Activity.RESULT_CANCELED);
            finish();
            return;
        }
        setContentView(R.layout.recognize_activity);

        // Keep the screen awake for the lifetime of this recording screen so it
        // never sleeps mid-capture and cuts the recording short.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        micLevel = findViewById(R.id.ime_mic_level);
        status = findViewById(R.id.ime_status_text);
        hint = findViewById(R.id.ime_hint);
        recordContainer = findViewById(R.id.ime_record_container);
        recordCircle = findViewById(R.id.ime_record_circle);
        micIcon = findViewById(R.id.ime_mic_icon);
        progress = findViewById(R.id.ime_progress);
        preview = findViewById(R.id.voice_preview);

        // The keys edit the preview through its own connection. The preview
        // never takes focus (a focused field would bring up a keyboard), so
        // its key events go to it directly, not to the focused view.
        InputConnection own = preview.onCreateInputConnection(new EditorInfo());
        if (own != null) {
            previewConnection = new InputConnectionWrapper(own, false) {
                @Override
                public boolean sendKeyEvent(KeyEvent event) {
                    return preview.dispatchKeyEvent(event);
                }
            };
        }
        dictation = new Dictation(this, () -> previewConnection, () -> true, () -> NO_RULES);
        dictation.showExtraKeys(findViewById(R.id.ime_keys_left), findViewById(R.id.ime_keys_right));
        Handler keyRepeat = new Handler(Looper.getMainLooper());
        Dictation.repeatKey(findViewById(R.id.ime_backspace), keyRepeat, dictation::deleteBackward);
        Dictation.repeatKey(findViewById(R.id.ime_space), keyRepeat, dictation::insertSpace);
        tint(Dictation.MIC_IDLE);

        // X and Back discard
        findViewById(R.id.btn_close).setOnClickListener(v -> cancel());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                cancel();
            }
        });
        findViewById(R.id.btn_done).setOnClickListener(v -> done());
        recordContainer.setOnClickListener(v -> onMicTap());

        // Tap outside the panel to stop
        findViewById(R.id.root).setOnClickListener(v -> stop());

        // Permission check
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            showNeedMic();
            return;
        }

        // Nothing to transcribe with yet: tapping the panel opens the screen
        // that adds a model.
        if (!ModelStore.hasAnyModel(this)) {
            status.setText(R.string.voice_no_model);
            hint.setVisibility(View.GONE);
            findViewById(R.id.root).setOnClickListener(v -> openModels());
            return;
        }

        if (!isStreamingModel() && !SettingsActivity.transcribeWhileListening(this)) {
            preview.setHint(R.string.voice_text_on_stop);
        }
        startListening();
    }

    /** Starts a recording; its text goes after the text in the preview. */
    private void startListening() {
        if (!nativeStarted) {
            initNative(this);
            nativeStarted = true;
        }
        isRecording = true;
        heard = false;
        noText = 0;
        status.removeCallbacks(clearNoText);
        showState();
        if (isPauseAudioEnabled()) {
            audioPauser.request(this);
            pauseAudioActive = true;
        }
        startRecording(autoStopMillis(), SettingsActivity.transcribeWhileListening(this));
    }

    /** The mic stops a recording, or starts one whose text is added. */
    private void onMicTap() {
        if (closed || busy) return;
        if (isRecording) {
            stop();
            return;
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            showNeedMic();
            return;
        }
        if (!ModelStore.hasAnyModel(this)) {
            openModels();
            return;
        }
        startListening();
    }

    /** Stops capture and transcribes; the text goes to the preview. */
    private void stop() {
        if (!isRecording) return;
        isRecording = false;
        busy = true;
        showState();
        // The rest of the recording goes after its pieces.
        if (!segments.isEmpty()) segments.addSegment();
        stopRecording();
        releaseAudioFocus();
    }

    /**
     * "Done": stops a recording and sends the preview once its text is in;
     * while transcribing, sends when the text arrives; else sends now.
     */
    private void done() {
        if (closed || donePending) return;
        donePending = true;
        if (isRecording) {
            stop();
        } else if (!busy) {
            send();
        }
    }

    /** Sends the text of the preview to the app; none = nothing recognized. */
    private void send() {
        closed = true;
        String text = preview.getText().toString().trim();
        if (text.isEmpty()) {
            // Nothing was recognized (e.g. auto-stop after silence only).
            // Say so: otherwise the panel just vanishes as if it broke.
            Toast.makeText(getApplicationContext(), noText != 0 ? noText : R.string.voice_no_speech,
                    Toast.LENGTH_SHORT).show();
            setResult(Activity.RESULT_CANCELED);
            finish();
            return;
        }
        deliverResult(text);
    }

    /** X, Back: discards the recording and the text, and closes. */
    private void cancel() {
        exit();
        finish();
    }

    /**
     * Leaves without sending: cancels a recording or transcription that
     * still runs, so its late result is never sent or copied.
     */
    private void exit() {
        if (closed) return;
        closed = true;
        if (isRecording || busy) {
            isRecording = false;
            busy = false;
            segments.clear();
            try { cancelRecording(); } catch (Throwable t) { /* ignore */ }
        }
        releaseAudioFocus();
        setResult(Activity.RESULT_CANCELED);
    }

    /** Opens the screen that adds a model, and closes. */
    private void openModels() {
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        setResult(Activity.RESULT_CANCELED);
        finish();
    }

    /** The mic area while listening, transcribing, or idle. */
    private void showState() {
        if (isRecording) {
            status.setText(Dictation.listeningStatus(this));
            hint.setText(null);
            tint(Dictation.MIC_LISTENING);
        } else {
            status.setText(busy ? R.string.voice_processing
                    : noText != 0 ? noText : R.string.ime_tap_to_record);
            hint.setText(R.string.ime_tap_to_record);
            tint(busy ? Dictation.MIC_BUSY : Dictation.MIC_IDLE);
            micLevel.setLevel(0f);
        }
        Dictation.showHint(status, hint);
        // While transcribing, the mic waits for the text.
        recordContainer.setEnabled(!busy);
    }

    /** No mic permission: the message and the blocked mic. */
    private void showNeedMic() {
        status.setText(R.string.voice_need_mic);
        hint.setVisibility(View.GONE);
        tint(Dictation.MIC_BLOCKED);
    }

    private void tint(int look) {
        Dictation.tintMic(recordCircle, micIcon, progress, micLevel, look);
    }

    private void releaseAudioFocus() {
        if (pauseAudioActive) {
            audioPauser.abandon(this);
            pauseAudioActive = false;
        }
    }

    /** Whether the active model shows text while it listens, as its test found. */
    private boolean isStreamingModel() {
        String model = ModelStore.activeModel(this);
        if (model.isEmpty()) return false;
        ModelInfo info = ModelInfo.read(ModelInfo.file(new File(ModelStore.modelsDir(this), model)));
        return info != null && info.streaming;
    }

    // Called from Rust (monitor thread) after the auto-stop silence time:
    // the same as "Done".
    public void onAutoStop() {
        runOnUiThread(() -> {
            if (isRecording) done();
        });
    }

    @Override
    protected void onStop() {
        super.onStop();
        // The popup is no longer visible (user switched apps or went home).
        // It runs in its own task (singleTask), so it would otherwise keep
        // recording invisibly in the background and never reappear. Discard
        // and close so the next mic tap starts fresh. (Background recording
        // is a keyboard-only feature; a popup must not record unseen.) After
        // "Done" it still sends the text once it is in.
        if (!donePending && !isFinishing()) cancel();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        exit();
        releaseAudioFocus();
        try { cleanupNative(this); } catch (Throwable t) { /* ignore */ }
    }

    // Called from Rust
    public void onStatusUpdate(String s) {
        runOnUiThread(() -> {
            if (closed) return;
            // Errors are shown as they are; everything else (model loading,
            // "Transcribing...") just means listening or busy for the user.
            if (s != null && s.startsWith("Error")) {
                // No text comes for this recording.
                dictation.clearComposing();
                // The rest of a recording failed: show the pieces before it.
                if (!isRecording) {
                    segments.failAll();
                    drainSegments();
                }
                busy = false;
                if (Dictation.micFailed(s)) {
                    // The mic never opened: nothing is recording.
                    isRecording = false;
                    releaseAudioFocus();
                }
                // Left after "Done": onStop kept the panel for the send, which
                // now never comes. Close as onStop would have; nothing is sent.
                if (donePending && !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) {
                    cancel();
                    return;
                }
                donePending = false;
                showState();
                status.setText(ModelStore.displayStatus(this, s));
                Dictation.showHint(status, hint);
                if (!isRecording) tint(Dictation.MIC_BLOCKED);
            } else if (isRecording || busy) {
                showState();
            }
        });
    }

    // Called from Rust with 0..1
    public void onAudioLevel(float level) {
        runOnUiThread(() -> {
            // A level posted just before a stop may run after it.
            if (isRecording) micLevel.setLevel(level);
        });
    }

    // Called from Rust (streaming models only): the text recognized so far.
    public void onPartialText(String partial) {
        runOnUiThread(() -> {
            // A partial posted just before a stop or cancel may run after it.
            if (isRecording) dictation.showPartial(partial);
        });
    }

    // Called from Rust: the recording gave no text, and why (Dictation.noTextMessage).
    public void onNoText(int reason) {
        runOnUiThread(() -> {
            if (closed) return;
            noText = Dictation.noTextMessage(reason);
            status.removeCallbacks(clearNoText);
            if (noText != 0) status.postDelayed(clearNoText, Dictation.NO_TEXT_MS);
        });
    }

    // Called from Rust - keep same method name as IME for code reuse
    public void onTextTranscribed(String text) {
        runOnUiThread(() -> {
            if (closed) return;
            // Pieces were cut: the text goes in after them.
            if (segments.setText(text)) drainSegments(); else addText(text);
            busy = false;
            if (donePending) {
                send();
                return;
            }
            showState();
            if (!heard && noText == 0) status.setText(R.string.voice_no_speech);
            Dictation.showHint(status, hint);
        });
    }

    // Called from Rust (batch models, "Transcribe while listening"): the
    // speaker paused, so the audio so far is cut and transcribed as a piece.
    public void onPauseCut() {
        runOnUiThread(() -> {
            if (isRecording && !closed && cutSegment()) segments.addSegment();
        });
    }

    // Called from Rust: the text of a piece cut at a pause; null on an error.
    public void onSegmentTranscribed(String text) {
        runOnUiThread(() -> {
            if (!closed && segments.setText(text)) drainSegments();
        });
    }

    /** Adds the pieces that are ready to the preview, in order. */
    private void drainSegments() {
        segments.drain(new SegmentQueue.Sink<Void>() {
            @Override
            public void text(String text) {
                addText(text);
            }

            @Override
            public void key(Void key) {
            }
        });
    }

    /** Adds text of the recording to the preview, in place of the live text. */
    private void addText(String text) {
        String committed = dictation.finalText(text);
        if (committed != null) heard = true;
        if (committed != null && !committed.isEmpty() && previewConnection != null) {
            dictation.commit(previewConnection, committed);
        }
    }

    private void deliverResult(String text) {
        Intent request = getIntent();
        // Search boxes (e.g. Chrome's omnibox) want a query, not a sentence: a
        // trailing period would turn "example.com" into a search for "example.com.".
        if (RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH.equals(
                request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
                && text.endsWith(".") && !text.endsWith("..")) {
            text = text.substring(0, text.length() - 1);
        }

        ArrayList<String> results = new ArrayList<>();
        results.add(text);

        Intent data = new Intent();
        data.putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, results);
        // Callers such as Chrome's voice search drop results that come without
        // one confidence score per hypothesis. The engine has no calibrated
        // score, so the single hypothesis is reported as confident.
        data.putExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES, new float[]{1.0f});

        // Callers may ask for the results via a PendingIntent instead of the
        // activity result (part of the RecognizerIntent contract).
        PendingIntent resultsIntent = request.getParcelableExtra(
                RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT);
        if (resultsIntent != null) {
            Intent fillIn = new Intent();
            Bundle extra = request.getBundleExtra(
                    RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE);
            if (extra != null) fillIn.putExtras(extra);
            fillIn.putExtras(data);
            try {
                resultsIntent.send(this, Activity.RESULT_OK, fillIn);
            } catch (PendingIntent.CanceledException e) {
                Log.w(TAG, "Results PendingIntent was cancelled", e);
            }
        }

        // Keyboards (e.g. SwiftKey's voice key) insert the result themselves
        // once their field reconnects after this panel closes, and sometimes
        // lose it in that handover. Keep a copy on the clipboard so it can
        // still be pasted, but only after the keyboard had its chance:
        // Android 13+ shows a clipboard preview on copy, which would
        // otherwise pop up in the middle of that handover.
        if (isKeyboard(this, getCallingPackage())) {
            String copy = text;
            Context app = getApplicationContext();
            new Handler(Looper.getMainLooper()).postDelayed(
                    () -> copyToClipboard(app, copy), CLIPBOARD_DELAY_MS);
        }

        setResult(Activity.RESULT_OK, data);
        finish();
    }

    /** True if {@code pkg} is an enabled keyboard; the Setup card of MainActivity uses it too. */
    static boolean isKeyboard(Context ctx, String pkg) {
        if (pkg == null) return false;
        InputMethodManager imm = (InputMethodManager) ctx.getSystemService(INPUT_METHOD_SERVICE);
        if (imm == null) return false;
        for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
            if (pkg.equals(info.getPackageName())) return true;
        }
        return false;
    }

    private static void copyToClipboard(Context context, String text) {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        try {
            ClipData clip = ClipData.newPlainText("Transcription", text);
            // Keeps it out of clipboard previews, history and sync. The key of
            // ClipDescription.EXTRA_IS_SENSITIVE (API 33); some older devices read it too.
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            clipboard.setPrimaryClip(clip);
        } catch (RuntimeException e) {
            Log.w(TAG, "Could not copy the transcription", e);
            return;
        }
        // Android 13+ confirms copies on its own.
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(context, R.string.file_copied_auto, Toast.LENGTH_SHORT).show();
        }
    }

    /** "Pause audio" is default ON; the marker file is the opt-out. */
    private boolean isPauseAudioEnabled() {
        return !new java.io.File(getFilesDir(), "pause_audio_off").exists();
    }

    /** The "Auto-stop after silence" time for other apps in ms; 0 = never. */
    private int autoStopMillis() {
        return AutoStop.millis(ModelStore.readConfig(this, AutoStop.OTHER),
                AutoStop.OTHER_DEFAULT);
    }

    // Native methods
    private native void initNative(RecognizeActivity activity);
    private native void cleanupNative(RecognizeActivity self);
    private native void startRecording(int autoStopMs, boolean pauseCuts);
    private native void stopRecording();
    private native void cancelRecording();
    private native boolean cutSegment();
}
