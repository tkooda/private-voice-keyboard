package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.google.android.material.color.MaterialColors;

/**
 * The dictation text of the keyboard and of the other-apps panel, in the
 * InputConnection each of them hands over: live text from a streaming model,
 * kept as plain text when the user edits it, the final text, and the keys
 * that edit it (backspace, space and the extra keys, whose views it builds).
 * Also the looks of the mic area that both show. Used on the main thread only.
 */
final class Dictation {

    // Key repeat settings
    private static final long REPEAT_INITIAL_DELAY = 400; // ms before repeat starts
    private static final long REPEAT_INTERVAL = 50; // ms between repeats
    // Looks of the mic button (tintMic)
    static final int MIC_IDLE = 0;
    static final int MIC_LISTENING = 1;
    static final int MIC_BUSY = 2;
    static final int MIC_BLOCKED = 3;

    private final Context context;
    private final Supplier<InputConnection> connection;
    private final BooleanSupplier active;
    private final Supplier<TextRules> textRules;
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
    // Types an extra key; the keyboard may queue it behind dictated text.
    private Consumer<Runnable> keyGate = Runnable::run;

    /**
     * @param context for the settings and the texts of the extra keys
     * @param connection the connection to edit; it may give null
     * @param active whether an editor is focused for input
     * @param textRules the text rules for dictated text
     */
    Dictation(Context context, Supplier<InputConnection> connection, BooleanSupplier active,
            Supplier<TextRules> textRules) {
        this.context = context;
        this.connection = connection;
        this.active = active;
        this.textRules = textRules;
    }

    /** Sets what types the extra keys (keyGate). */
    void setKeyGate(Consumer<Runnable> gate) {
        keyGate = gate;
    }

    void deleteBackward() {
        keepLive();
        InputConnection ic = connection.get();
        if (ic != null) {
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DEL));
            ic.sendKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_DEL));
        }
    }

    void insertSpace() {
        keepLive();
        InputConnection ic = connection.get();
        if (ic != null) {
            ic.commitText(" ", 1);
        }
    }

    /**
     * Makes {@code key} run {@code action} on touch down and again while it
     * is held. Touch drives the key repeat; the click listener serves
     * activation without touch (TalkBack, Switch Access, Voice Access),
     * which calls performClick and never sends touch events.
     */
    static void repeatKey(View key, Handler handler, Runnable action) {
        Runnable repeatRunnable = new Runnable() {
            @Override
            public void run() {
                action.run();
                handler.postDelayed(this, REPEAT_INTERVAL);
            }
        };
        key.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    action.run();
                    handler.postDelayed(repeatRunnable, REPEAT_INITIAL_DELAY);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(repeatRunnable);
                    return true;
            }
            return false;
        });
        key.setOnClickListener(v -> action.run());
    }

    /** Fills the key columns beside the record button from the settings. */
    void showExtraKeys(LinearLayout keysLeft, LinearLayout keysRight) {
        if (keysLeft == null || keysRight == null) return;
        String[] keys = ExtraKeys.load(context.getFilesDir());
        for (int side = 0; side < 2; side++) {
            LinearLayout column = side == 0 ? keysLeft : keysRight;
            column.removeAllViews();
            for (int i = side * 3; i < side * 3 + 3; i++) {
                if (!keys[i].isEmpty()) column.addView(extraKeyView(column, keys[i], side == 0));
            }
            column.setVisibility(column.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }
    }

    private View extraKeyView(LinearLayout column, String key, boolean left) {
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
            image.setContentDescription(context.getString(key.equals(ExtraKeys.SPACE) ? R.string.ime_space
                    : key.equals(ExtraKeys.NEWLINE) ? R.string.extra_key_newline
                    : R.string.ime_backspace));
            view = image;
        } else {
            TextView text = new TextView(ctx);
            if (key.equals(ExtraKeys.DELETE_WORD)) {
                text.setText("\u232B\u232B");
                text.setContentDescription(context.getString(R.string.extra_key_delete_word));
            } else if (key.equals(ExtraKeys.SHIFT)) {
                text.setText("\u21E7");
                text.setContentDescription(context.getString(R.string.extra_key_shift));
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
        view.setOnClickListener(v -> keyGate.accept(() -> onExtraKey(key)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.setMargins(0, dp(1), 0, dp(1));
        if (left) lp.rightMargin = dp(8); else lp.leftMargin = dp(8);
        view.setLayoutParams(lp);
        return view;
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics()));
    }

    /**
     * Types an extra key. Like the other keys, it first keeps the live text
     * as it is, so later partials only add what comes after it.
     */
    void onExtraKey(String key) {
        switch (key) {
            case ExtraKeys.SPACE:
                insertSpace();
                return;
            case ExtraKeys.BACKSPACE:
                deleteBackward();
                return;
        }
        keepLive();
        InputConnection ic = connection.get();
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
        if (key.equals(ExtraKeys.SHIFT)) {
            // With text selected, change the last word of the selection.
            CharSequence selected = ic.getSelectedText(0);
            if (selected != null && selected.length() > 0) {
                ic.commitText(selected, 1);
                before = textBefore(ic);
            }
            String shifted = ExtraKeys.shiftWord(before);
            if (!shifted.isEmpty()) {
                ic.deleteSurroundingText(shifted.length(), 0);
                ic.commitText(shifted, 1);
            }
            return;
        }
        String text = ExtraKeys.textOf(key);
        int remove = ExtraKeys.spacesToRemove(text, before);
        if (remove > 0) ic.deleteSurroundingText(remove, 0);
        ic.commitText(ExtraKeys.textToCommit(text, before), 1);
    }

    /** Shows the text recognized so far (streaming models only) as live text. */
    void showPartial(String partial) {
        InputConnection ic = connection.get();
        if (!active.getAsBoolean() || ic == null) return;
        if (!composingActive) composingBefore = textBefore(ic);
        String applied = textRules.get().apply(afterFrozen(partial), composingBefore);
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
    }

    /** The part of the live text after frozenText. */
    private String afterFrozen(String text) {
        return text.substring(Math.min(frozenText.length(), text.length())).trim();
    }

    /** Counts all live text shown so far as inserted, wherever it went. */
    void keepLive() {
        if (!composingActive) return;
        composingActive = false;
        InputConnection ic = connection.get();
        if (ic != null) ic.finishComposingText();
        frozenText = liveShown;
    }

    /** Removes live partial text that won't be committed (cancel, error). */
    void clearComposing() {
        frozenText = "";
        if (!composingActive) return;
        composingActive = false;
        InputConnection ic = connection.get();
        if (ic != null) {
            ic.commitText("", 1);
        }
    }

    /**
     * The final text of a recording, after the text rules: the text to
     * commit, with a space after it; "" when the rules left nothing of it,
     * and null when nothing was recognized. For "" and null the live text is
     * removed.
     */
    String finalText(String result) {
        // After a freeze, only what follows the frozen text is new.
        String text = result == null || frozenText.isEmpty() ? result : afterFrozen(result.trim());
        frozenText = "";
        boolean recognized = text != null && !text.trim().isEmpty();
        if (text != null) {
            InputConnection ic = connection.get();
            CharSequence before = composingActive ? composingBefore
                    : active.getAsBoolean() && ic != null ? textBefore(ic) : "";
            text = ExtraKeys.dropRepeated(textRules.get().apply(text, before), before);
        }
        if (text == null || text.trim().isEmpty()) {
            // Nothing recognized - don't insert a stray space.
            clearComposing();
            return recognized ? "" : null;
        }
        return text + " ";
    }

    /**
     * Commits the final text in place of the live text, spaced against the
     * text before the cursor; returns the text committed.
     */
    String commit(InputConnection ic, String committed) {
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
        return committed;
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
        return separator(textBefore(ic));
    }

    /**
     * {@code before} and then {@code piece}, spaced as commit spaces them:
     * for the pieces of a recording that are joined without an editor.
     */
    static String join(String before, String piece) {
        piece = piece == null ? "" : piece.trim();
        if (piece.isEmpty()) return before;
        return before + prefixFor(separator(before), piece) + piece;
    }

    private static String separator(CharSequence before) {
        // No space right after "(" or an opening quote.
        return before.length() > 0
                && !Character.isWhitespace(before.charAt(before.length() - 1))
                && !ExtraKeys.noSpaceAfter(before) ? " " : "";
    }

    /**
     * Shows a look of the round record button, its mic and level ring:
     * idle = accent; listening = red, with a ring that turns brighter red
     * while the voice is heard; busy (transcribing) = accent with the spinner
     * in place of the mic; blocked or error = grey with a red slash on the mic.
     */
    static void tintMic(View recordCircle, ImageView micIcon, ProgressBar progressBar,
            MicLevelView micLevelView, int look) {
        if (recordCircle == null || micIcon == null) return;
        Context ctx = recordCircle.getContext();
        int circle = look == MIC_LISTENING ? ctx.getColor(R.color.record_red)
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
            micIcon.setColorFilter(look == MIC_LISTENING ? ctx.getColor(R.color.white)
                    : MaterialColors.getColor(micIcon, com.google.android.material.R.attr.colorOnPrimary));
        }
        micIcon.setVisibility(look == MIC_BUSY ? View.INVISIBLE : View.VISIBLE);
        if (progressBar != null) {
            progressBar.setVisibility(look == MIC_BUSY ? View.VISIBLE : View.GONE);
        }
        if (micLevelView != null) {
            micLevelView.setColor(circle,
                    look == MIC_LISTENING ? ctx.getColor(R.color.record_red_heard) : circle,
                    look == MIC_LISTENING);
        }
    }

    /** How long text kept for a field that lost focus may still be typed. */
    static final long PENDING_TEXT_MS = 60_000;
    /** The same with "Keep listening when you switch apps" on. */
    static final long KEEP_LISTENING_PENDING_MS = 10 * 60_000;

    /**
     * Whether text kept when its field lost focus may go into the field now
     * focused: only in the same app and soon after, never into some other
     * app's field (a password or search box) much later.
     */
    static boolean mayFlushPending(String pendingPackage, long pendingAt,
            String packageName, long now, boolean keepListening) {
        return sameApp(pendingPackage, packageName)
                && !pendingExpired(pendingAt, now, keepListening);
    }

    /**
     * Whether text kept when its field lost focus must be dropped when a
     * field it may not go into is focused. With "Keep listening when you
     * switch apps" on, a field of another app keeps it until it expires.
     */
    static boolean dropPending(long pendingAt, long now, boolean keepListening) {
        return !keepListening || pendingExpired(pendingAt, now, true);
    }

    private static boolean pendingExpired(long pendingAt, long now, boolean keepListening) {
        return now - pendingAt < 0 || now - pendingAt
                > (keepListening ? KEEP_LISTENING_PENDING_MS : PENDING_TEXT_MS);
    }

    /** Whether text meant for app {@code target} may go into a field of app {@code packageName}. */
    static boolean sameApp(String target, String packageName) {
        return target != null && target.equals(packageName);
    }

    /**
     * Whether a status from the native side says the recording never started
     * (no mic, or the mic is busy): nothing is recorded, so the mic must not
     * stay in its listening look.
     */
    static boolean micFailed(String status) {
        return status != null && (status.startsWith("Error: failed to open microphone")
                || status.startsWith("Error: no microphone available"));
    }

    /**
     * The message for a recording that gave no text, by the reason code the
     * native side sends (engine::NoText); 0 for an unknown code.
     */
    static int noTextMessage(int reason) {
        switch (reason) {
            case 1: return R.string.no_text_silence;
            case 2: return R.string.no_text_model;
            case 3: return R.string.no_text_filtered;
            case 4: return R.string.no_text_failed;
            default: return 0;
        }
    }

    /** How long the keyboard shows that message as its status. */
    static final long NO_TEXT_MS = 4000;

    /** Shows the toast of {@link #noTextMessage}, if any. */
    static void showNoText(Context ctx, int reason) {
        int message = noTextMessage(reason);
        if (message != 0) Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show();
    }

    /** "Listening...", with the code of a Spoken language that is not Auto: "Listening (DE)...". */
    static String listeningStatus(Context ctx) {
        String code = Languages.statusCode(
                ModelStore.readConfig(ctx, SettingsActivity.LANGUAGE_FILE));
        return code.isEmpty() ? ctx.getString(R.string.ime_listening)
                : ctx.getString(R.string.ime_listening_language, code);
    }

    /**
     * Hides the hint under the status while it is empty (listening) or both
     * say the same ("Tap to record" when idle), so the status sits at the
     * bottom of the mic area, under the level band.
     */
    static void showHint(TextView status, TextView hint) {
        if (status == null || hint == null) return;
        boolean same = TextUtils.equals(status.getText(), hint.getText());
        hint.setVisibility(same || hint.length() == 0 ? View.GONE : View.VISIBLE);
    }
}
