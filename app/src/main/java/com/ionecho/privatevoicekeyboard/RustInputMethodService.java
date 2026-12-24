package com.ionecho.privatevoicekeyboard;

import android.inputmethodservice.InputMethodService;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ProgressBar;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.inputmethod.EditorInfo;
import android.view.ContextThemeWrapper;
import java.io.File;

import com.google.android.material.color.DynamicColors;

public class RustInputMethodService extends InputMethodService {
    
    private static final String TAG = "PrivateVoiceKeyboard";

    static {
        try {
            System.loadLibrary("c++_shared");
            System.loadLibrary("private_voice_keyboard");
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Failed to load native libraries", e);
        }
    }

    private TextView statusView;
    private TextView hintView;
    private View recordContainer;
    private android.widget.ImageView micIcon;
    private ProgressBar progressBar;
    private View backspaceButton;
    private View spaceButton;
    private View enterButton;
    private View switchKeyboardButton;
    private LinearLayout keysLeft;
    private LinearLayout keysRight;
    private View inputView;
    private MicLevelView micLevelView;
    private View recordCircle;
    // Night flag the current input view was inflated with, so it can be rebuilt
    // if the system dark mode changes while this process stays alive.
    private boolean viewIsNight = false;
    private Handler mainHandler;
    private boolean isRecording = false;
    // A stopped recording's text or error has not arrived yet. No new
    // recording starts meanwhile, so a late result never ends a newer one.
    private boolean awaitingResult = false;
    private boolean pendingSwitchBack = false;
    // initNative ran; without the native library (wrong-ABI device) every
    // native call would crash the keyboard.
    private boolean nativeReady = false;
    private String lastStatus = "Initializing...";
    // Why the last recording gave no text (Dictation.noTextMessage), shown
    // as the status until the next recording or Dictation.NO_TEXT_MS.
    private int noText = 0;
    private final Runnable clearNoText = () -> {
        noText = 0;
        updateUiState();
    };
    private final AudioFocusPauser audioPauser = new AudioFocusPauser();
    private boolean pauseAudioActive = false;
    // Whether an editor is currently focused/started for input. Tracked via
    // onStartInput/onFinishInput because getCurrentInputConnection() returns a
    // non-null no-op connection when nothing is focused, so commitText would be
    // silently dropped.
    private boolean inputActive = false;
    // Whether the keyboard window is currently on screen. Some frameworks
    // (notably OEM builds) call onWindowShown again for events that don't
    // follow an onWindowHidden, e.g. tapping the text area to move the
    // cursor while the keyboard stays visible. Auto-record must only fire on
    // a genuine hidden -> shown transition, or a cursor tap starts a
    // recording the user never asked for.
    private boolean windowVisible = false;
    // Transcribed text waiting to be committed because no editor was focused
    // when transcription finished. This happens on long transcribes where the
    // target field (e.g. a web field in Firefox/Gemini) drops focus while we
    // process audio. Flushed from onStartInputView once a field is focused
    // again so the text is never lost.
    private String pendingCommitText = null;
    // App the pending text was meant for, and when it was kept: it is typed
    // only into that app, and only soon after (Dictation.mayFlushPending).
    private String pendingPackage = null;
    private long pendingAt = 0;
    // App of the last focused text field.
    private String editorPackage = null;
    // App the current recording is for: its text is typed only there.
    private String recordPackage = null;
    private TextRules textRules;
    // "Keep listening when you switch apps" was on when the current or last
    // recording started: it goes on while the keyboard is hidden, in
    // ListeningService, and its text waits for its app (Dictation.dropPending).
    private boolean keepListening = false;
    private boolean listeningServiceOn = false;
    // Live dictation text and the keys that edit it, in the editor's connection.
    // While listening on in another app, its fields get no live text.
    private final Dictation dictation = new Dictation(this, this::getCurrentInputConnection,
            () -> inputActive && (!keepListening || Dictation.sameApp(recordPackage, editorPackage)),
            this::rules);
    // A batch recording cut at each key press: its segments and the keys
    // pressed between them, typed in that order (typeKey).
    private final SegmentQueue<Runnable> segments = new SegmentQueue<>();

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        Log.d(TAG, "Service onCreate");
        try {
            initNative(this);
            nativeReady = true;
        } catch (Throwable t) {
            // Native may be unavailable (e.g. wrong-ABI emulator); don't crash the IME.
            Log.e(TAG, "Error in initNative", t);
        }
        // The Stop action of the listening notification: the same as the mic tap that stops.
        ListeningService.onStop = () -> mainHandler.post(() -> {
            if (isRecording) finishCapture();
        });
    }

    @Override
    public View onCreateInputView() {
        Log.d(TAG, "onCreateInputView");
        try {
            // The IME is a non-AppCompat Service, so AppCompat's delegate can't
            // theme it. Build a context that is night-aware (follows the
            // system), wears the Material 3 theme, and picks up Material
            // You dynamic color - matching the app.
            viewIsNight = ThemePrefs.isNight(this);
            Context themed = DynamicColors.wrapContextIfAvailable(
                    new ContextThemeWrapper(this, R.style.AppTheme));
            View view = LayoutInflater.from(themed).inflate(R.layout.ime_layout, null);
            inputView = view;

            // Keep the keys above the navigation bar: pad the bottom by its
            // height. When the keyboard starts cold, Android 16 can size the
            // window from a layout pass that ran before these insets arrived and
            // keep that size, cutting off the bottom row; lay out again once the
            // padding changes so the window grows to fit it.
            view.setOnApplyWindowInsetsListener((v, insets) -> {
                int paddingBottom = v.getPaddingTop() + insets.getSystemWindowInsetBottom();
                if (v.getPaddingBottom() != paddingBottom) {
                    v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(), paddingBottom);
                    v.post(v::requestLayout);
                }
                return insets;
            });

            statusView = view.findViewById(R.id.ime_status_text);
            progressBar = view.findViewById(R.id.ime_progress);
            recordContainer = view.findViewById(R.id.ime_record_container);
            micIcon = view.findViewById(R.id.ime_mic_icon);
            micLevelView = view.findViewById(R.id.ime_mic_level);
            recordCircle = view.findViewById(R.id.ime_record_circle);
            hintView = view.findViewById(R.id.ime_hint);
            backspaceButton = view.findViewById(R.id.ime_backspace);
            spaceButton = view.findViewById(R.id.ime_space);
            enterButton = view.findViewById(R.id.ime_enter);
            switchKeyboardButton = view.findViewById(R.id.ime_switch_keyboard);
            keysLeft = view.findViewById(R.id.ime_keys_left);
            keysRight = view.findViewById(R.id.ime_keys_right);
            dictation.setKeyGate(this::typeKey);
            dictation.showExtraKeys(keysLeft, keysRight);

            switchKeyboardButton.setOnClickListener(v -> {
                if (isRecording) {
                    pendingSwitchBack = true;
                    finishCapture();
                } else if (awaitingResult) {
                    // Switch once the text is in; switching now loses it.
                    pendingSwitchBack = true;
                } else {
                    switchAwayFromVoiceKeyboard();
                }
            });

            Dictation.repeatKey(backspaceButton, mainHandler, () -> typeKey(dictation::deleteBackward));
            Dictation.repeatKey(spaceButton, mainHandler, () -> typeKey(dictation::insertSpace));

            enterButton.setOnClickListener(v -> typeKey(() -> {
                dictation.keepLive();
                InputConnection ic = getCurrentInputConnection();
                if (ic != null) {
                    android.view.inputmethod.EditorInfo editorInfo = getCurrentInputEditorInfo();
                    if (editorInfo == null) {
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER));
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER));
                        return;
                    }
                    int imeOptions = editorInfo.imeOptions;
                    int action = imeOptions & android.view.inputmethod.EditorInfo.IME_MASK_ACTION;
                    boolean noEnterAction = (imeOptions & android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;

                    // If the editor flags IME_FLAG_NO_ENTER_ACTION (e.g. multi-line fields in
                    // messaging apps like Signal), or if there's no meaningful action, insert a
                    // newline. Otherwise perform the editor action (Go, Search, Send, etc.).
                    if (!noEnterAction && (
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_GO ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND ||
                            action == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT)) {
                        ic.performEditorAction(action);
                    } else {
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ENTER));
                        ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_ENTER));
                    }
                }
            }));

            recordContainer.setOnClickListener(v -> {
                if (!recordContainer.isEnabled()) return;
                if (!nativeReady) {
                    if (statusView != null) statusView.setText(R.string.voice_test_failed);
                    Dictation.showHint(statusView, hintView);
                    tintRecordButton(Dictation.MIC_BLOCKED);
                    return;
                }

                // Check microphone permission
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    if (statusView != null) statusView.setText(R.string.ime_need_mic);
                    if (hintView != null) hintView.setText(R.string.ime_need_mic_hint);
                    Dictation.showHint(statusView, hintView);
                    tintRecordButton(Dictation.MIC_BLOCKED);
                    return;
                }

                if (!isRecording && !ModelStore.hasAnyModel(this)) {
                    startActivity(new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }

                if (isRecording) {
                    finishCapture();
                } else if (!awaitingResult) {
                    if (isPauseAudioEnabled()) {
                        audioPauser.request(this);
                        pauseAudioActive = true;
                    }
                    recordPackage = editorPackage;
                    startRecording(autoStopMillis(), transcribeWhileListening());
                    updateRecordButtonUI(true);
                }
            });

            tintRecordButton(Dictation.MIC_IDLE);
            updateUiState();
            // Rebuilt while recording: show the recording look again.
            if (isRecording) updateRecordButtonUI(true);
            return view;
        } catch (Exception e) {
            Log.e(TAG, "Error in onCreateInputView", e);
            TextView errorView = new TextView(this);
            errorView.setText("Error loading keyboard: " + e.getMessage());
            return errorView;
        }
    }

    /**
     * Stops capture and hands the audio to transcription. Audio focus is
     * released right away, so paused media can resume while the (possibly
     * long) transcription runs.
     */
    private void finishCapture() {
        awaitingResult = true;
        // Keys typed while the rest transcribes wait behind it too.
        if (!segments.isEmpty()) segments.addSegment();
        stopRecording();
        releaseAudioFocus();
        updateRecordButtonUI(false);
    }

    private void releaseAudioFocus() {
        if (pauseAudioActive) {
            audioPauser.abandon(this);
            pauseAudioActive = false;
        }
    }

    /**
     * Leaves the voice keyboard. There is no previous keyboard when ours was
     * picked in the system settings (common on Android TV) or after the input
     * method history was reset; then fall back to the next enabled keyboard,
     * and finally to the system picker, so the button never does nothing.
     */
    private void switchAwayFromVoiceKeyboard() {
        if (switchToLastKeyboard() || switchToNextKeyboard()) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showInputMethodPicker();
    }

    // InputMethodService#switchToPreviousInputMethod / #switchToNextInputMethod
    // only exist since API 28; older versions take the window token.
    @SuppressWarnings("deprecation")
    private boolean switchToLastKeyboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return switchToPreviousInputMethod();
            }
            IBinder token = imeWindowToken();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            return token != null && imm != null && imm.switchToLastInputMethod(token);
        } catch (RuntimeException e) {
            Log.w(TAG, "switching to the previous keyboard failed", e);
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private boolean switchToNextKeyboard() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return switchToNextInputMethod(false);
            }
            IBinder token = imeWindowToken();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            return token != null && imm != null && imm.switchToNextInputMethod(token, false);
        } catch (RuntimeException e) {
            Log.w(TAG, "switching to the next keyboard failed", e);
            return false;
        }
    }

    private IBinder imeWindowToken() {
        android.app.Dialog window = getWindow();
        if (window == null || window.getWindow() == null) return null;
        return window.getWindow().getAttributes().token;
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        boolean wasVisible = windowVisible;
        windowVisible = true;
        if (isRecording) {
            // Still listening from before the keyboard hid ("Keep listening
            // when you switch apps"): show the recording look again.
            updateRecordButtonUI(true);
            return;
        }
        if (wasVisible) {
            // Not a real hidden -> shown transition (e.g. a cursor tap in the
            // text area); never auto-start a recording from here.
            return;
        }
        // Auto-start is default ON (its marker file is the opt-out) and, like
        // the mic tap, needs a model.
        if (!awaitingResult && !new File(getFilesDir(), "auto_record_off").exists()
                && nativeReady && ModelStore.hasAnyModel(this)) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                if (isPauseAudioEnabled()) {
                    audioPauser.request(this);
                    pauseAudioActive = true;
                }
                recordPackage = editorPackage;
                startRecording(autoStopMillis(), transcribeWhileListening());
                updateRecordButtonUI(true);
            }
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        windowVisible = false;
        // "Keep listening when you switch apps": the recording and the paused
        // audio go on; the text waits for the app of the recording.
        if (isRecording && keepListening) return;
        if (isRecording) {
            // Discard the recording when the keyboard hides.
            try {
                cancelRecording();
            } catch (Throwable t) {
                Log.w(TAG, "cancelRecording failed, falling back to stopRecording", t);
                try { stopRecording(); } catch (Throwable ignored) { }
            }
            updateRecordButtonUI(false);
        }
        releaseAudioFocus();
    }

    @Override
    public void onStartInput(EditorInfo attribute, boolean restarting) {
        super.onStartInput(attribute, restarting);
        // A restart (e.g. a chat app clearing its field on send) drops the
        // live text without onFinishInput.
        dictation.keepLive();
        inputActive = isTextEditor(attribute);
        if (inputActive) editorPackage = attribute.packageName;
    }

    /**
     * Since Android 11 the keyboard also gets onStartInput for windows without
     * any text field (e.g. the launcher after pressing Home, or a browser
     * between page focus changes), with a placeholder EditorInfo. Text
     * committed there is silently lost, so it doesn't count as an editor.
     * Terminal-style views that really use TYPE_NULL still have a view id.
     */
    private static boolean isTextEditor(EditorInfo info) {
        return info != null && !(info.inputType == android.text.InputType.TYPE_NULL
                && info.initialSelStart < 0 && info.fieldId == 0);
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputActive = true;
        // Pick up changes made in the app's settings.
        textRules = TextRules.load(getFilesDir());
        dictation.showExtraKeys(keysLeft, keysRight);
        // Rebuild the keyboard if the system dark mode changed while this
        // (long-lived) keyboard service stayed alive.
        if (inputView != null
                && ThemePrefs.isNight(this) != viewIsNight) {
            View rebuilt = onCreateInputView();
            setInputView(rebuilt);
            // The window already dispatched its insets to the old view; ask
            // for a new pass so the replacement gets its navigation-bar
            // padding (otherwise the bottom key row is cut off).
            rebuilt.requestApplyInsets();
        }
        // A field is focused and the input connection is live again - commit any
        // text that finished transcribing while nothing was focused.
        flushPendingText();
        drainSegments();
    }

    @Override
    public void onUpdateSelection(int oldSelStart, int oldSelEnd, int newSelStart,
            int newSelEnd, int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd,
                candidatesStart, candidatesEnd);
        // Our own partial text keeps the cursor at its end; anything else is
        // the user editing the field or the editor ending the live text itself
        // (e.g. a chat app sent and cleared it).
        if (candidatesEnd == -1 || newSelStart != candidatesEnd || newSelEnd != candidatesEnd) {
            dictation.keepLive();
        }
    }

    @Override
    public void onFinishInput() {
        dictation.keepLive();
        super.onFinishInput();
        inputActive = false;
    }

    private void updateRecordButtonUI(boolean recording) {
        if (recording && !isRecording) {
            keepListening = ModelStore.hasMarker(this, ListeningService.KEEP_LISTENING);
            noText = 0;
            mainHandler.removeCallbacks(clearNoText);
            segments.clear();
        }
        isRecording = recording;
        // Started while the keyboard is on screen, as Android requires.
        if (recording && keepListening && !listeningServiceOn) {
            ListeningService.start(this);
            listeningServiceOn = true;
        } else if (!recording && listeningServiceOn) {
            ListeningService.stop(this);
            listeningServiceOn = false;
        }
        // Keep the screen awake while recording so it never sleeps mid-capture
        // and cuts the recording short. Cleared automatically once we stop.
        if (inputView != null) {
            inputView.setKeepScreenOn(recording);
        }
        tintRecordButton(recording ? Dictation.MIC_LISTENING : Dictation.MIC_BUSY);
        if (recording) {
            statusView.setText(Dictation.listeningStatus(this));
            hintView.setText(null);
        } else {
            statusView.setText(R.string.voice_processing);
            hintView.setText(R.string.ime_tap_to_record);
            if (micLevelView != null) micLevelView.setLevel(0f);
        }
        Dictation.showHint(statusView, hintView);
    }

    /** Shows a look of the record button (Dictation.tintMic). */
    private void tintRecordButton(int look) {
        Dictation.tintMic(recordCircle, micIcon, progressBar, micLevelView, look);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ListeningService.onStop = null;
        if (listeningServiceOn) ListeningService.stop(this);
        if (nativeReady) cleanupNative(this);
        releaseAudioFocus();
    }

    // Native methods
    private native void initNative(RustInputMethodService service);
    private native void cleanupNative(RustInputMethodService self);
    private native void startRecording(int autoStopMs, boolean pauseCuts);
    private native void stopRecording();
    private native void cancelRecording();
    private native boolean cutSegment();

    /**
     * Types a key. While a batch model records, the audio so far is cut off
     * and transcribed as a segment, and the key goes in after its text.
     */
    private void typeKey(Runnable key) {
        if (isRecording && nativeReady && cutSegment()) segments.addSegment();
        if (segments.addKey(key)) drainSegments(); else key.run();
    }

    // Called from Rust (batch models, "Transcribe while listening"): the
    // speaker paused, so the audio so far is cut and transcribed as a segment.
    public void onPauseCut() {
        mainHandler.post(() -> {
            if (isRecording && nativeReady && cutSegment()) segments.addSegment();
        });
    }

    // Called from Rust: the text of a segment cut by typeKey; null on an error.
    public void onSegmentTranscribed(String text) {
        mainHandler.post(() -> {
            if (segments.setText(text)) drainSegments();
        });
    }

    /** Types the segments and keys that are ready, once the recording's app has a field focused. */
    private void drainSegments() {
        if (!inputActive || !Dictation.sameApp(recordPackage, editorPackage)) return;
        segments.drain(new SegmentQueue.Sink<Runnable>() {
            @Override
            public void text(String text) {
                String committed = dictation.finalText(text);
                // A key may have restarted the field (Send): use its connection now.
                InputConnection ic = getCurrentInputConnection();
                if (committed == null || committed.isEmpty() || ic == null) return;
                // Only the last text of the recording may be selected.
                if (!isRecording && !awaitingResult && segments.isEmpty()) {
                    commitTranscribedText(ic, committed);
                } else {
                    dictation.commit(ic, committed);
                }
            }

            @Override
            public void key(Runnable key) {
                key.run();
            }
        });
    }

    /**
     * Keeps the texts the recording's app could not take as pending text
     * (flushPendingText), so they never go into another app; the keys are dropped.
     */
    private void keepUndrained() {
        String joined = "";
        for (String text : segments.takeTexts()) {
            joined = Dictation.join(joined, dictation.finalText(text));
        }
        if (joined.isEmpty()) return;
        pendingCommitText = joined + " ";
        pendingPackage = recordPackage;
        pendingAt = android.os.SystemClock.elapsedRealtime();
    }

    // Called from Rust
    public void onStatusUpdate(String status) {
        mainHandler.post(() -> {
            Log.d(TAG, "Status: " + status);
            lastStatus = status;
            if (status.startsWith("Error") || "Canceled".equals(status)) awaitingResult = false;
            // The mic never opened: leave the listening look so the error shows.
            if (isRecording && Dictation.micFailed(status)) updateRecordButtonUI(false);
            updateUiState();
            if (pendingSwitchBack && status.startsWith("Error")) {
                pendingSwitchBack = false;
                switchAwayFromVoiceKeyboard();
            }
            if (status.startsWith("Error")) {
                releaseAudioFocus();
                dictation.clearComposing();
                // The rest of a recording failed: type what came before it.
                if (!isRecording) {
                    segments.failAll();
                    drainSegments();
                    keepUndrained();
                }
            }
            if ("Canceled".equals(status)) {
                dictation.clearComposing();
                segments.clear();
            }
        });
    }

    // Called from Rust (monitor thread) after the auto-stop silence time:
    // the same as the mic tap that stops.
    public void onAutoStop() {
        mainHandler.post(() -> {
            if (isRecording) finishCapture();
        });
    }

    private void updateUiState() {
        boolean isWaiting = lastStatus.contains("Waiting");
        boolean isTranscribing = awaitingResult
                || lastStatus.contains("Transcribing") || lastStatus.contains("Processing");
        boolean isError = lastStatus.startsWith("Error");
        boolean noModel = !isRecording && !ModelStore.hasAnyModel(this);

        // Don't show internal loading states to the user: model loading
        // shows as idle, without the spinner.
        if (statusView != null && !isRecording) {
            int look = Dictation.MIC_IDLE;
            if (isError && !lastStatus.equals(ModelStore.NO_MODEL_STATUS)) {
                statusView.setText(lastStatus);
                look = Dictation.MIC_BLOCKED;
            } else if (isTranscribing || isWaiting) {
                statusView.setText(R.string.voice_processing);
                look = Dictation.MIC_BUSY;
            } else if (noModel) {
                statusView.setText(R.string.no_model_title);
            } else {
                statusView.setText(noText != 0 ? noText : R.string.ime_tap_to_record);
            }
            tintRecordButton(look);
        }

        // Disable the button only while busy. After an error it stays usable:
        // most errors are transient (no audio, storage was full while
        // extracting the model, mic busy), and the next attempt retries.
        if (recordContainer != null) {
            boolean disable = isTranscribing || isWaiting;
            recordContainer.setEnabled(!disable);
            // After a stop the spinner shows the wait; only a mic that still
            // listens is dimmed.
            recordContainer.setAlpha(disable && isRecording ? 0.5f : 1.0f);
        }

        if (hintView != null && !isRecording) {
            hintView.setText(noModel ? R.string.ime_no_model_hint : R.string.ime_tap_to_record);
        }
        Dictation.showHint(statusView, hintView);
    }

    // Called from Rust (streaming models only): the text recognized so far.
    public void onPartialText(String partial) {
        mainHandler.post(() -> {
            // A partial posted just before a stop or cancel may run after it.
            if (!isRecording) return;
            dictation.showPartial(partial);
        });
    }

    // Called from Rust: the recording gave no text, and why (Dictation.noTextMessage).
    public void onNoText(int reason) {
        mainHandler.post(() -> {
            noText = Dictation.noTextMessage(reason);
            mainHandler.removeCallbacks(clearNoText);
            if (noText != 0) mainHandler.postDelayed(clearNoText, Dictation.NO_TEXT_MS);
        });
    }

    // Called from Rust
    public void onTextTranscribed(String result) {
        mainHandler.post(() -> {
            awaitingResult = false;
            updateUiState();
            // Segments were cut: the text goes in after them (drainSegments).
            boolean queued = segments.setText(result);
            if (queued) {
                drainSegments();
                keepUndrained();
            }
            String committed = queued ? "" : dictation.finalText(result);
            if (committed == null || committed.isEmpty()) {
                updateRecordButtonUI(false);
                if (statusView != null) statusView.setText(noText != 0 ? noText
                        : committed != null ? R.string.ime_tap_to_record : R.string.voice_no_speech);
                Dictation.showHint(statusView, hintView);
                tintRecordButton(Dictation.MIC_IDLE);
                releaseAudioFocus();
                if (pendingSwitchBack) {
                    pendingSwitchBack = false;
                    switchAwayFromVoiceKeyboard();
                }
                return;
            }
            InputConnection ic = getCurrentInputConnection();
            if (inputActive && ic != null && Dictation.sameApp(recordPackage, editorPackage)) {
                commitTranscribedText(ic, committed);
            } else {
                // No editor of the recording's app is focused right now (common on
                // long transcribes where a web field in Firefox/Gemini dropped focus
                // while we processed audio, or the user switched apps). Committing
                // now would be lost or go to another app, so defer the text until
                // a field of that app is focused again (mayFlushPending).
                pendingCommitText = committed;
                pendingPackage = recordPackage;
                pendingAt = android.os.SystemClock.elapsedRealtime();
            }
            releaseAudioFocus();
            updateRecordButtonUI(false);
            if (statusView != null) statusView.setText(R.string.ime_tap_to_record);
            Dictation.showHint(statusView, hintView);
            tintRecordButton(Dictation.MIC_IDLE);
            if (pendingSwitchBack) {
                pendingSwitchBack = false;
                switchAwayFromVoiceKeyboard();
            }
        });
    }

    // Commits transcribed text into the active input connection, optionally
    // selecting it afterwards (select_transcription setting).
    private void commitTranscribedText(InputConnection ic, String committed) {
        committed = dictation.commit(ic, committed);

        if (!pendingSwitchBack && new File(getFilesDir(), "select_transcription").exists()) {
            android.view.inputmethod.ExtractedText et = ic.getExtractedText(
                new android.view.inputmethod.ExtractedTextRequest(), 0);
            if (et != null) {
                int end = et.startOffset + et.selectionStart;
                int start = end - committed.length();
                if (start >= 0) {
                    ic.setSelection(start, end);
                }
            }
        }
    }

    private TextRules rules() {
        if (textRules == null) textRules = TextRules.load(getFilesDir());
        return textRules;
    }

    // Commits text that finished transcribing while no field was focused. Called
    // from onStartInputView when an editor (and a live input connection) is
    // available again.
    private void flushPendingText() {
        if (pendingCommitText == null) return;
        EditorInfo info = getCurrentInputEditorInfo();
        long now = android.os.SystemClock.elapsedRealtime();
        if (!Dictation.mayFlushPending(pendingPackage, pendingAt,
                info != null ? info.packageName : null, now, keepListening)) {
            if (Dictation.dropPending(pendingAt, now, keepListening)) pendingCommitText = null;
            return;
        }
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            commitTranscribedText(ic, pendingCommitText);
            pendingCommitText = null;
        }
    }
    public void onAudioLevel(float level) {
        if (micLevelView != null) {
            mainHandler.post(() -> {
                // A level posted just before a stop may run after it.
                if (isRecording) micLevelView.setLevel(level);
            });
        }
    }

    /** "Pause audio" is default ON; the marker file is the opt-out. */
    private boolean isPauseAudioEnabled() {
        return !new File(getFilesDir(), "pause_audio_off").exists();
    }

    /** The "Auto-stop after silence" time of the keyboard in ms; 0 = never. */
    /** "Transcribe while listening", default ON: its marker file is the opt-out. */
    private boolean transcribeWhileListening() {
        return !new File(getFilesDir(), SettingsActivity.TRANSCRIBE_LISTENING_OFF).exists();
    }

    private int autoStopMillis() {
        return AutoStop.millis(ModelStore.readConfig(this, AutoStop.KEYBOARD),
                AutoStop.KEYBOARD_DEFAULT);
    }
}
