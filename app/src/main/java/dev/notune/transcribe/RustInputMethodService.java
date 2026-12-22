package dev.notune.transcribe;

import android.inputmethodservice.InputMethodService;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ProgressBar;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.text.TextUtils;
import android.view.Gravity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.MotionEvent;
import android.view.inputmethod.EditorInfo;
import android.content.res.ColorStateList;
import android.view.ContextThemeWrapper;
import java.io.File;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;

public class RustInputMethodService extends InputMethodService {
    
    private static final String TAG = "OfflineVoiceInput";

    static {
        try {
            System.loadLibrary("c++_shared");
            System.loadLibrary("android_transcribe_app");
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
    private boolean pendingSwitchBack = false;
    private String lastStatus = "Initializing...";
    // Key repeat settings
    private static final long REPEAT_INITIAL_DELAY = 400; // ms before repeat starts
    private static final long REPEAT_INTERVAL = 50; // ms between repeats
    // Looks of the mic button (tintRecordButton)
    private static final int MIC_IDLE = 0;
    private static final int MIC_LISTENING = 1;
    private static final int MIC_BUSY = 2;
    private static final int MIC_BLOCKED = 3;
    private Runnable backspaceRepeatRunnable;
    private Runnable spaceRepeatRunnable;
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
    // Live dictation: partial text from a streaming model is shown as
    // composing text until the final text replaces it. composingPrefix is
    // the separator decided before the partial text hid the previous char.
    private boolean composingActive = false;
    private String composingPrefix = "";
    // Text before the cursor when the live text started, for TextRules.
    private CharSequence composingBefore = "";
    // An edit or cursor move by the user during live dictation keeps the
    // shown text as plain text. frozenText is that part of the live text;
    // later partials and the final text only add what comes after it.
    private String frozenText = "";
    private String liveShown = "";
    private TextRules textRules;

    @Override
    public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        Log.d(TAG, "Service onCreate");
        try {
            initNative(this);
        } catch (Throwable t) {
            // Native may be unavailable (e.g. wrong-ABI emulator); don't crash the IME.
            Log.e(TAG, "Error in initNative", t);
        }
    }

    @Override
    public View onCreateInputView() {
        Log.d(TAG, "onCreateInputView");
        try {
            // The IME is a non-AppCompat Service, so AppCompat's delegate can't
            // theme it. Build a context that is night-aware (follows the
            // system), wears the Material 3 theme, and picks up Material
            // You dynamic color — matching the app.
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
            showExtraKeys();

            switchKeyboardButton.setOnClickListener(v -> {
                if (isRecording) {
                    pendingSwitchBack = true;
                    finishCapture();
                } else {
                    switchAwayFromVoiceKeyboard();
                }
            });

            // Key repeat runnable for backspace
            backspaceRepeatRunnable = new Runnable() {
                @Override
                public void run() {
                    deleteBackward();
                    mainHandler.postDelayed(this, REPEAT_INTERVAL);
                }
            };

            // Key repeat runnable for space
            spaceRepeatRunnable = new Runnable() {
                @Override
                public void run() {
                    insertSpace();
                    mainHandler.postDelayed(this, REPEAT_INTERVAL);
                }
            };

            // Touch drives the key repeat; the click listeners serve
            // activation without touch (TalkBack, Switch Access, Voice Access),
            // which calls performClick and never sends touch events.
            backspaceButton.setOnTouchListener((v, event) -> {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        deleteBackward();
                        mainHandler.postDelayed(backspaceRepeatRunnable, REPEAT_INITIAL_DELAY);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mainHandler.removeCallbacks(backspaceRepeatRunnable);
                        return true;
                }
                return false;
            });
            backspaceButton.setOnClickListener(v -> deleteBackward());

            spaceButton.setOnTouchListener((v, event) -> {
                switch (event.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        insertSpace();
                        mainHandler.postDelayed(spaceRepeatRunnable, REPEAT_INITIAL_DELAY);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        mainHandler.removeCallbacks(spaceRepeatRunnable);
                        return true;
                }
                return false;
            });
            spaceButton.setOnClickListener(v -> insertSpace());

            enterButton.setOnClickListener(v -> {
                keepLive();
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
            });

            recordContainer.setOnClickListener(v -> {
                if (!recordContainer.isEnabled()) return;

                // Check microphone permission
                if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    if (statusView != null) statusView.setText(R.string.ime_need_mic);
                    if (hintView != null) hintView.setText(R.string.ime_need_mic_hint);
                    tintRecordButton(MIC_BLOCKED);
                    return;
                }

                if (!isRecording && !ModelStore.hasAnyModel(this)) {
                    startActivity(new Intent(this, MainActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    return;
                }

                if (isRecording) {
                    finishCapture();
                } else {
                    if (isPauseAudioEnabled()) {
                        audioPauser.request(this);
                        pauseAudioActive = true;
                    }
                    startRecording(autoStopMillis());
                    updateRecordButtonUI(true);
                }
            });

            tintRecordButton(MIC_IDLE);
            updateUiState();
            return view;
        } catch (Exception e) {
            Log.e(TAG, "Error in onCreateInputView", e);
            TextView errorView = new TextView(this);
            errorView.setText("Error loading keyboard: " + e.getMessage());
            return errorView;
        }
    }

    private void deleteBackward() {
        keepLive();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL));
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DEL));
        }
    }

    private void insertSpace() {
        keepLive();
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText(" ", 1);
        }
    }

    /** Fills the key columns beside the record button from the settings. */
    private void showExtraKeys() {
        if (keysLeft == null || keysRight == null) return;
        String[] keys = ExtraKeys.load(getFilesDir());
        for (int side = 0; side < 2; side++) {
            LinearLayout column = side == 0 ? keysLeft : keysRight;
            column.removeAllViews();
            for (int i = side * 3; i < side * 3 + 3; i++) {
                if (!keys[i].isEmpty()) column.addView(extraKeyView(column, keys[i]));
            }
            column.setVisibility(column.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }
    }

    private View extraKeyView(LinearLayout column, String key) {
        Context ctx = column.getContext();
        int color = MaterialColors.getColor(ctx,
                com.google.android.material.R.attr.colorOnSurfaceVariant, 0);
        View view;
        int icon = key.equals(ExtraKeys.SPACE) ? R.drawable.ic_space
                : key.equals(ExtraKeys.NEWLINE) ? R.drawable.ic_enter
                : key.equals(ExtraKeys.BACKSPACE) ? R.drawable.ic_backspace : 0;
        if (icon != 0) {
            ImageView image = new ImageView(ctx);
            image.setImageResource(icon);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            image.setImageTintList(ColorStateList.valueOf(color));
            image.setContentDescription(getString(key.equals(ExtraKeys.SPACE) ? R.string.ime_space
                    : key.equals(ExtraKeys.NEWLINE) ? R.string.extra_key_newline
                    : R.string.ime_backspace));
            view = image;
        } else {
            TextView text = new TextView(ctx);
            if (key.equals(ExtraKeys.DELETE_WORD)) {
                text.setText("\u232B\u232B");
                text.setContentDescription(getString(R.string.extra_key_delete_word));
            } else {
                text.setText(ExtraKeys.textOf(key));
            }
            text.setTextColor(color);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            text.setGravity(Gravity.CENTER);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setMaxWidth(dp(88));
            text.setPadding(dp(6), 0, dp(6), 0);
            view = text;
        }
        view.setBackgroundResource(R.drawable.bg_ime_key);
        view.setMinimumWidth(dp(56));
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> onExtraKey(key));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.setMargins(0, dp(4), 0, dp(4));
        if (column == keysLeft) lp.setMarginEnd(dp(8)); else lp.setMarginStart(dp(8));
        view.setLayoutParams(lp);
        return view;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    /**
     * Types an extra key. Like the other keys, it first keeps the live text
     * as it is, so later partials only add what comes after it.
     */
    private void onExtraKey(String key) {
        switch (key) {
            case ExtraKeys.SPACE:
                insertSpace();
                return;
            case ExtraKeys.BACKSPACE:
                deleteBackward();
                return;
        }
        keepLive();
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if (key.equals(ExtraKeys.NEWLINE)) {
            // A plain line break, never the editor's action (Send, Go, ...).
            ic.commitText("\n", 1);
            return;
        }
        CharSequence before = textBefore(ic);
        if (key.equals(ExtraKeys.DELETE_WORD)) {
            CharSequence selected = ic.getSelectedText(0);
            if (selected != null && selected.length() > 0) {
                ic.commitText("", 1);
                return;
            }
            int n = ExtraKeys.deleteWordLength(before);
            if (n > 0) ic.deleteSurroundingText(n, 0);
            return;
        }
        String text = ExtraKeys.textOf(key);
        int remove = ExtraKeys.spacesToRemove(text, before);
        if (remove > 0) ic.deleteSurroundingText(remove, 0);
        ic.commitText(ExtraKeys.textToCommit(text, before), 1);
    }

    /**
     * Stops capture and hands the audio to transcription. Audio focus is
     * released right away, so paused media can resume while the (possibly
     * long) transcription runs.
     */
    private void finishCapture() {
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
        if (wasVisible) {
            // Not a real hidden -> shown transition (e.g. a cursor tap in the
            // text area); never auto-start a recording from here.
            return;
        }
        // Auto-start is default ON (its marker file is the opt-out) and, like
        // the mic tap, needs a model.
        if (!new File(getFilesDir(), "auto_record_off").exists()
                && ModelStore.hasAnyModel(this)) {
            if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) {
                if (isPauseAudioEnabled()) {
                    audioPauser.request(this);
                    pauseAudioActive = true;
                }
                startRecording(autoStopMillis());
                updateRecordButtonUI(true);
            }
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        windowVisible = false;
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
        keepLive();
        inputActive = isTextEditor(attribute);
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
        showExtraKeys();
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
        // A field is focused and the input connection is live again — commit any
        // text that finished transcribing while nothing was focused.
        flushPendingText();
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
            keepLive();
        }
    }

    @Override
    public void onFinishInput() {
        keepLive();
        super.onFinishInput();
        inputActive = false;
    }

    private void updateRecordButtonUI(boolean recording) {
        isRecording = recording;
        // Keep the screen awake while recording so it never sleeps mid-capture
        // and cuts the recording short. Cleared automatically once we stop.
        if (inputView != null) {
            inputView.setKeepScreenOn(recording);
        }
        tintRecordButton(recording ? MIC_LISTENING : MIC_BUSY);
        if (recording) {
            statusView.setText(listeningStatus());
            hintView.setText(R.string.ime_tap_to_stop);
        } else {
            statusView.setText(R.string.voice_processing);
            hintView.setText(R.string.ime_tap_to_record);
            if (micLevelView != null) micLevelView.setLevel(0f);
        }
    }

    /**
     * Shows a look of the round record button, its mic and level ring:
     * idle = accent; listening = red, with a ring that turns brighter red
     * while the voice is heard; busy (transcribing) = accent with the spinner
     * in place of the mic; blocked or error = grey with a red slash on the mic.
     */
    private void tintRecordButton(int look) {
        if (recordCircle == null || micIcon == null) return;
        int circle = look == MIC_LISTENING ? getColor(R.color.record_red)
                : MaterialColors.getColor(recordCircle, look == MIC_BLOCKED
                        ? com.google.android.material.R.attr.colorSurfaceContainerHighest
                        : com.google.android.material.R.attr.colorPrimary);
        recordCircle.setBackgroundTintList(ColorStateList.valueOf(circle));
        if (look == MIC_BLOCKED) {
            // Drawn in its own colors: a grey mic and a red slash.
            micIcon.setImageResource(R.drawable.ic_mic_off);
            micIcon.clearColorFilter();
        } else {
            micIcon.setImageResource(R.drawable.ic_mic);
            micIcon.setColorFilter(look == MIC_LISTENING ? getColor(R.color.white)
                    : MaterialColors.getColor(micIcon, com.google.android.material.R.attr.colorOnPrimary));
        }
        micIcon.setVisibility(look == MIC_BUSY ? View.INVISIBLE : View.VISIBLE);
        if (progressBar != null) {
            progressBar.setVisibility(look == MIC_BUSY ? View.VISIBLE : View.GONE);
        }
        if (micLevelView != null) {
            micLevelView.setColor(circle,
                    look == MIC_LISTENING ? getColor(R.color.record_red_heard) : circle);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        cleanupNative(this);
        releaseAudioFocus();
    }

    // Native methods
    private native void initNative(RustInputMethodService service);
    private native void cleanupNative(RustInputMethodService self);
    private native void startRecording(int autoStopMs);
    private native void stopRecording();
    private native void cancelRecording();

    // Called from Rust
    public void onStatusUpdate(String status) {
        mainHandler.post(() -> {
            Log.d(TAG, "Status: " + status);
            lastStatus = status;
            updateUiState();
            if (pendingSwitchBack && status.startsWith("Error")) {
                pendingSwitchBack = false;
                switchAwayFromVoiceKeyboard();
            }
            if (status != null && status.startsWith("Error")) {
                releaseAudioFocus();
                clearComposing();
            }
            if ("Canceled".equals(status)) clearComposing();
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
        boolean isLoading = lastStatus.contains("Loading") || lastStatus.contains("Initializing");
        boolean isWaiting = lastStatus.contains("Waiting");
        boolean isTranscribing = lastStatus.contains("Transcribing") || lastStatus.contains("Processing");
        boolean isError = lastStatus.startsWith("Error");
        boolean isReady = lastStatus.equals("Ready");
        boolean noModel = !isRecording && !ModelStore.hasAnyModel(this);

        // Don't show internal loading states to the user: model loading
        // shows as idle, without the spinner.
        if (statusView != null && !isRecording) {
            int look = MIC_IDLE;
            if (isError && !lastStatus.equals(ModelStore.NO_MODEL_STATUS)) {
                statusView.setText(lastStatus);
                look = MIC_BLOCKED;
            } else if (isTranscribing || isWaiting) {
                statusView.setText(R.string.voice_processing);
                look = MIC_BUSY;
            } else if (noModel) {
                statusView.setText(R.string.no_model_title);
            } else {
                statusView.setText(R.string.ime_tap_to_record);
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
    }

    // Called from Rust (streaming models only): the text recognized so far.
    public void onPartialText(String partial) {
        mainHandler.post(() -> {
            // A partial posted just before a stop or cancel may run after it.
            if (!isRecording) return;
            InputConnection ic = getCurrentInputConnection();
            if (!inputActive || ic == null) return;
            if (!composingActive) composingBefore = textBefore(ic);
            String applied = rules().apply(afterFrozen(partial), composingBefore);
            String text = ExtraKeys.dropRepeated(applied, composingBefore);
            if (!composingActive) {
                if (text.isEmpty()) {
                    // Punctuation the user already typed with a key: count
                    // it as inserted, so a later chunk doesn't bring it back.
                    if (!applied.isEmpty() && partial.length() > frozenText.length()) {
                        frozenText = partial;
                    }
                    return;
                }
                composingPrefix = separatorBefore(ic);
                composingActive = true;
            }
            liveShown = partial;
            ic.setComposingText(prefixFor(composingPrefix, text) + text, 1);
        });
    }

    /** The part of the live text after frozenText. */
    private String afterFrozen(String text) {
        return text.substring(Math.min(frozenText.length(), text.length())).trim();
    }

    /** Counts all live text shown so far as inserted, wherever it went. */
    private void keepLive() {
        if (!composingActive) return;
        composingActive = false;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) ic.finishComposingText();
        frozenText = liveShown;
    }

    /** Removes live partial text that won't be committed (cancel, error). */
    private void clearComposing() {
        frozenText = "";
        if (!composingActive) return;
        composingActive = false;
        InputConnection ic = getCurrentInputConnection();
        if (ic != null) {
            ic.commitText("", 1);
        }
    }

    // Called from Rust
    public void onTextTranscribed(String result) {
        mainHandler.post(() -> {
            // After a freeze, only what follows the frozen text is new.
            String text = result == null || frozenText.isEmpty() ? result : afterFrozen(result.trim());
            frozenText = "";
            boolean recognized = text != null && !text.trim().isEmpty();
            if (text != null) {
                InputConnection ic = getCurrentInputConnection();
                CharSequence before = composingActive ? composingBefore
                        : inputActive && ic != null ? textBefore(ic) : "";
                text = ExtraKeys.dropRepeated(rules().apply(text, before), before);
            }
            if (text == null || text.trim().isEmpty()) {
                // Nothing recognized — don't insert a stray space.
                clearComposing();
                updateRecordButtonUI(false);
                if (statusView != null) statusView.setText(
                        recognized ? R.string.ime_tap_to_record : R.string.voice_no_speech);
                tintRecordButton(MIC_IDLE);
                releaseAudioFocus();
                if (pendingSwitchBack) {
                    pendingSwitchBack = false;
                    switchAwayFromVoiceKeyboard();
                }
                return;
            }
            String committed = text + " ";
            InputConnection ic = getCurrentInputConnection();
            if (inputActive && ic != null) {
                commitTranscribedText(ic, committed);
            } else {
                // No editor is focused right now (common on long transcribes where
                // a web field in Firefox/Gemini dropped focus while we processed
                // audio). Committing now would be silently dropped, so defer the
                // text until a field is focused again instead of losing it.
                pendingCommitText = committed;
            }
            releaseAudioFocus();
            updateRecordButtonUI(false);
            if (statusView != null) statusView.setText(R.string.ime_tap_to_record);
            tintRecordButton(MIC_IDLE);
            if (pendingSwitchBack) {
                pendingSwitchBack = false;
                switchAwayFromVoiceKeyboard();
            }
        });
    }

    // Commits transcribed text into the active input connection, optionally
    // selecting it afterwards (select_transcription setting).
    private void commitTranscribedText(InputConnection ic, String committed) {
        // Keep the dictation apart from a word right before the cursor
        // ("hello wor" + "Weather" must not become "hello worWeather").
        // While composing, the char before the cursor is our partial text.
        if (prefixFor(" ", committed).isEmpty()) {
            // Spoken punctuation after a pause: drop the space the previous
            // dictation ended with ("hello ," must become "hello,").
            if (composingActive) ic.setComposingText("", 1);
            CharSequence before = ic.getTextBeforeCursor(1, 0);
            if (before != null && before.length() == 1 && before.charAt(0) == ' ') {
                ic.deleteSurroundingText(1, 0);
            }
        }
        committed = prefixFor(composingActive ? composingPrefix : separatorBefore(ic), committed)
                + committed;
        composingActive = false;
        ic.commitText(committed, 1);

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

    private static CharSequence textBefore(InputConnection ic) {
        CharSequence before = ic.getTextBeforeCursor(256, 0);
        return before == null ? "" : before;
    }

    /** No space before spoken punctuation (",", "?", ...) that starts the text. */
    private static String prefixFor(String separator, String text) {
        return !text.isEmpty() && TextRules.MODEL_PUNCTUATION.indexOf(text.charAt(0)) >= 0
                ? "" : separator;
    }

    private static String separatorBefore(InputConnection ic) {
        CharSequence before = textBefore(ic);
        // No space right after "(" or an opening quote.
        return before.length() > 0
                && !Character.isWhitespace(before.charAt(before.length() - 1))
                && !ExtraKeys.noSpaceAfter(before) ? " " : "";
    }

    // Commits text that finished transcribing while no field was focused. Called
    // from onStartInputView when an editor (and a live input connection) is
    // available again.
    private void flushPendingText() {
        if (pendingCommitText == null) return;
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
    private int autoStopMillis() {
        return AutoStop.millis(ModelStore.readConfig(this, AutoStop.KEYBOARD),
                AutoStop.KEYBOARD_DEFAULT);
    }

    /** "Listening...", with the code of a Spoken language that is not Auto: "Listening (DE)...". */
    private String listeningStatus() {
        String code = Languages.statusCode(
                ModelStore.readConfig(this, SettingsActivity.LANGUAGE_FILE));
        return code.isEmpty() ? getString(R.string.ime_listening)
                : getString(R.string.ime_listening_language, code);
    }
}
