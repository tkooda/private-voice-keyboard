package com.ionecho.privatevoicekeyboard;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaPlayer;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * The recorder of "My recording", opened by Edit in the settings: records
 * the sentences of the script one at a time into the files of
 * {@link Recording}, then shows the review of the whole script. Edit opens
 * the review when all sentences have audio, else the recorder at the first
 * sentence without audio. Recording and playback stop when the screen goes.
 */
public class RecordActivity extends AppCompatActivity {

    private static final String TAG = "RecordActivity";
    private static final int PERM_REQ_CODE = 102;
    /** Saved state: the sentence shown and whether the review shows. */
    private static final String STATE_INDEX = "index";
    private static final String STATE_REVIEW = "review";
    /** The longest take: longer audio stops the recording. */
    private static final int MAX_BYTES = 60 * Recording.RATE * 2;
    /** Bytes per read: 50 ms, the rate of the engine levels. */
    private static final int CHUNK = Recording.RATE / 20 * 2;

    private String[] script;
    private boolean[] has;
    /** The sentence of the recorder, or the selected one of the review. */
    private int index;
    private boolean review;

    private MaterialToolbar toolbar;
    private View recPage;
    private View reviewPage;
    private TextView position;
    private LinearProgressIndicator progress;
    private TextView sentence;
    private View take;
    private View mic;
    private MicLevelView micLevel;
    private View micCircle;
    private ImageView micIcon;
    private TextView hint;
    private View nav;
    private View previous;
    private View next;
    private MaterialButton playAll;
    private TextView reviewPosition;
    private ScrollView reviewScroll;
    private LinearLayout reviewList;

    /** The running take, or null. */
    private Take recording;
    private MediaPlayer player;
    /** Whether the player goes on to the next sentence (Play all). */
    private boolean playingAll;
    /** The mic request was denied: the mic shows blocked. */
    private boolean micDenied;
    /** Android will not ask for the mic again: a tap on the mic opens the app's permissions. */
    private boolean micBlocked;
    /** Android showed a mic rationale before the last request. */
    private boolean rationaleBefore;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_record);
        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }
        recPage = findViewById(R.id.rec_page);
        reviewPage = findViewById(R.id.review_page);
        position = findViewById(R.id.rec_position);
        progress = findViewById(R.id.rec_progress);
        sentence = findViewById(R.id.rec_sentence);
        take = findViewById(R.id.rec_take);
        mic = findViewById(R.id.rec_mic);
        micLevel = findViewById(R.id.rec_mic_level);
        micCircle = findViewById(R.id.rec_mic_circle);
        micIcon = findViewById(R.id.rec_mic_icon);
        hint = findViewById(R.id.rec_hint);
        nav = findViewById(R.id.rec_nav);
        previous = findViewById(R.id.btn_previous);
        next = findViewById(R.id.btn_next);
        playAll = findViewById(R.id.btn_play_all);
        reviewPosition = findViewById(R.id.review_position);
        reviewScroll = findViewById(R.id.review_scroll);
        reviewList = findViewById(R.id.review_list);

        script = Recording.sentences(this);
        has = Recording.recorded(this);
        progress.setMax(script.length);

        mic.setOnClickListener(v -> onMicTap());
        take.findViewById(R.id.btn_play).setOnClickListener(v -> play(index, false));
        take.findViewById(R.id.btn_rerecord).setOnClickListener(v -> startRecording());
        previous.setOnClickListener(v -> showRecorder(index - 1));
        next.setOnClickListener(v -> {
            int to = index + 1 < script.length ? index + 1 : Recording.nextMissing(has, index);
            if (to < 0) showReview(0); else showRecorder(to);
        });
        playAll.setOnClickListener(v -> onPlayAllTap());
        findViewById(R.id.btn_save).setOnClickListener(v -> save());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                back();
            }
        });
        buildReviewList();

        if (savedInstanceState != null) {
            int i = Math.max(0, Math.min(script.length - 1, savedInstanceState.getInt(STATE_INDEX)));
            if (savedInstanceState.getBoolean(STATE_REVIEW)) showReview(i); else showRecorder(i);
        } else {
            int first = Recording.firstMissing(has);
            if (first < 0) showReview(0); else showRecorder(first);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(STATE_INDEX, index);
        outState.putBoolean(STATE_REVIEW, review);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The mic may have been allowed in the app's permissions meanwhile.
        if (micDenied && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            micDenied = false;
            micBlocked = false;
            if (!review) showRecorderState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // A take cut short is dropped; the sentence keeps its old audio.
        cancelRecording();
        stopPlayback();
    }

    @Override
    public boolean onSupportNavigateUp() {
        back();
        return true;
    }

    /** Back: from the recorder to the review once all have audio; else out. */
    private void back() {
        if (!review && Recording.firstMissing(has) < 0) {
            cancelRecording();
            showReview(index);
        } else {
            finish();
        }
    }

    // --- The recorder ------------------------------------------------------

    private void showRecorder(int i) {
        stopPlayback();
        review = false;
        index = i;
        toolbar.setTitle(R.string.test_audio_mine);
        recPage.setVisibility(View.VISIBLE);
        reviewPage.setVisibility(View.GONE);
        showRecorderState();
    }

    /** The recorder for the sentence: its take, or the mic. */
    private void showRecorderState() {
        boolean rec = recording != null;
        position.setText(getString(R.string.recording_sentence, index + 1, script.length));
        progress.setProgress(index + 1);
        sentence.setText(script[index]);
        // A recorded sentence shows its take; Re-record, or a denied mic, brings the mic back.
        boolean recorded = has[index] && !rec && !micDenied;
        take.setVisibility(recorded ? View.VISIBLE : View.GONE);
        mic.setVisibility(recorded ? View.INVISIBLE : View.VISIBLE);
        hint.setVisibility(recorded ? View.INVISIBLE : View.VISIBLE);
        nav.setVisibility(rec ? View.INVISIBLE : View.VISIBLE);
        previous.setEnabled(index > 0);
        next.setEnabled(has[index]);
        if (micDenied && !rec) {
            Dictation.tintMic(micCircle, micIcon, null, micLevel, Dictation.MIC_BLOCKED);
            micLevel.setLevel(0f);
            hint.setText(R.string.recording_need_mic);
            return;
        }
        int red = getColor(R.color.record_red);
        micCircle.setBackgroundTintList(ColorStateList.valueOf(red));
        micIcon.setImageResource(rec ? R.drawable.ic_stop : R.drawable.ic_mic);
        micIcon.setColorFilter(getColor(R.color.white));
        micLevel.setColor(red, rec ? getColor(R.color.record_red_heard) : red, rec);
        if (!rec) micLevel.setLevel(0f);
        hint.setText(rec ? R.string.recording_stop_hint : R.string.ime_tap_to_record);
    }

    private void onMicTap() {
        if (recording != null) {
            recording.finish(true);
        } else {
            startRecording();
        }
    }

    /** Records the sentence {@code index}, from the recorder or the review. */
    private void startRecording() {
        if (recording != null) return;
        stopPlayback();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            if (micBlocked) {
                openAppSettings();
                return;
            }
            rationaleBefore = shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PERM_REQ_CODE);
            return;
        }
        micDenied = false;
        int min = AudioRecord.getMinBufferSize(Recording.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec;
        try {
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Recording.RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, 8 * CHUNK));
        } catch (RuntimeException e) {
            Log.w(TAG, "No mic", e);
            return;
        }
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            return;
        }
        if (review) showRecorder(index);
        recording = new Take(rec, index);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        showRecorderState();
        recording.start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // An empty result is a cancelled request.
        if (requestCode != PERM_REQ_CODE || grantResults == null || grantResults.length == 0) return;
        if (grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startRecording();
        } else {
            // Blocked as in Setup (SetupState.micBlockedAfterDenial), or after a
            // second denial in a row without any dialog.
            boolean rationaleAfter =
                    shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO);
            micBlocked = SetupState.micBlockedAfterDenial(rationaleBefore, rationaleAfter)
                    || (micDenied && !rationaleBefore && !rationaleAfter);
            micDenied = true;
            if (review) showRecorder(index); else showRecorderState();
        }
    }

    /** The app's Android permission page, the only place to allow a blocked mic. */
    private void openAppSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (ActivityNotFoundException e) {
            Log.w(TAG, "Cannot open the app settings", e);
        }
    }

    /** Drops the running take. */
    private void cancelRecording() {
        if (recording == null) return;
        recording.finish(false);
        endRecording();
    }

    private void endRecording() {
        recording = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (!review) showRecorderState();
    }

    /** A take ended, saved or not; a saved one goes on. On the main thread. */
    private void onTakeEnded(Take t, boolean saved) {
        if (recording != t) return;
        endRecording();
        if (!saved) return;
        has[t.sentence] = true;
        int to = Recording.nextMissing(has, t.sentence);
        if (to < 0) showReview(t.sentence); else showRecorder(to);
    }

    /**
     * One take of a sentence: reads the mic on its own thread, shows the
     * level, and on a kept finish writes the audio to the sentence file.
     */
    private final class Take extends Thread {
        private final AudioRecord rec;
        final int sentence;
        private volatile boolean stop;
        private volatile boolean keep;

        Take(AudioRecord rec, int sentence) {
            this.rec = rec;
            this.sentence = sentence;
        }

        void finish(boolean keep) {
            this.keep = keep;
            stop = true;
        }

        @Override
        public void run() {
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            byte[] buf = new byte[CHUNK];
            try {
                rec.startRecording();
                while (!stop) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n < 0) break;
                    pcm.write(buf, 0, n);
                    float level = Recording.level(buf, n);
                    runOnUiThread(() -> {
                        if (recording == this) micLevel.setLevel(level);
                    });
                    if (pcm.size() >= MAX_BYTES) finish(true);
                }
                rec.stop();
            } catch (RuntimeException e) {
                Log.w(TAG, "Recording failed", e);
                keep = false;
            } finally {
                rec.release();
            }
            boolean saved = false;
            if (keep && pcm.size() > 0) {
                try {
                    Recording.write(Recording.file(getApplicationContext(), sentence),
                            pcm.toByteArray());
                    saved = true;
                } catch (IOException e) {
                    Log.w(TAG, "Cannot save the recording", e);
                }
            }
            boolean ok = saved;
            runOnUiThread(() -> onTakeEnded(this, ok));
        }
    }

    // --- The review --------------------------------------------------------

    private void buildReviewList() {
        for (int i = 0; i < script.length; i++) {
            View item = getLayoutInflater().inflate(R.layout.item_recording_sentence,
                    reviewList, false);
            ((TextView) item.findViewById(R.id.txt_sentence)).setText(script[i]);
            int at = i;
            item.setOnClickListener(v -> {
                if (index == at) return;
                stopPlayback();
                index = at;
                showReviewState();
            });
            View buttons = item.findViewById(R.id.sentence_take);
            buttons.findViewById(R.id.btn_play).setOnClickListener(v -> play(at, false));
            buttons.findViewById(R.id.btn_rerecord).setOnClickListener(v -> {
                index = at;
                startRecording();
            });
            reviewList.addView(item);
        }
    }

    private void showReview(int selected) {
        review = true;
        index = selected;
        toolbar.setTitle(R.string.recording_check);
        recPage.setVisibility(View.GONE);
        reviewPage.setVisibility(View.VISIBLE);
        showReviewState();
        scrollToSelected();
    }

    /** The selected sentence on its panel, the position and Play all / Pause. */
    private void showReviewState() {
        reviewPosition.setText(getString(R.string.recording_sentence, index + 1, script.length));
        boolean playing = player != null && player.isPlaying();
        playAll.setIconResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        playAll.setContentDescription(getString(playing ? R.string.recording_pause
                : R.string.recording_play_all));
        int panel = MaterialColors.getColor(reviewList,
                com.google.android.material.R.attr.colorSurfaceContainerHigh);
        int on = MaterialColors.getColor(reviewList, com.google.android.material.R.attr.colorOnSurface);
        int onVariant = MaterialColors.getColor(reviewList,
                com.google.android.material.R.attr.colorOnSurfaceVariant);
        for (int i = 0; i < reviewList.getChildCount(); i++) {
            View item = reviewList.getChildAt(i);
            boolean sel = i == index;
            TextView text = item.findViewById(R.id.txt_sentence);
            text.setTypeface(null, sel ? Typeface.BOLD : Typeface.NORMAL);
            text.setTextColor(sel ? on : onVariant);
            if (sel) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(panel);
                bg.setCornerRadius(12 * getResources().getDisplayMetrics().density);
                item.setBackground(bg);
            } else {
                item.setBackground(null);
            }
            item.findViewById(R.id.sentence_take).setVisibility(sel ? View.VISIBLE : View.GONE);
        }
    }

    /** Scrolls the selected sentence to the middle of the script. */
    private void scrollToSelected() {
        reviewScroll.post(() -> {
            View item = reviewList.getChildAt(index);
            if (item == null) return;
            int y = item.getTop() + item.getHeight() / 2 - reviewScroll.getHeight() / 2;
            reviewScroll.smoothScrollTo(0, Math.max(0, y));
        });
    }

    /** Play all from the selected sentence; Pause and go on while it plays. */
    private void onPlayAllTap() {
        if (player != null && player.isPlaying()) {
            player.pause();
        } else if (player != null) {
            player.start();
        } else {
            play(index, true);
            return;
        }
        showReviewState();
    }

    /** Plays sentence {@code i}; with {@code all}, then the ones after it. */
    private void play(int i, boolean all) {
        stopPlayback();
        if (review) {
            index = i;
            scrollToSelected();
        }
        MediaPlayer p = new MediaPlayer();
        try {
            p.setDataSource(Recording.file(this, i).getPath());
            p.prepare();
        } catch (IOException | RuntimeException e) {
            Log.w(TAG, "Cannot play sentence " + (i + 1), e);
            p.release();
            if (review) showReviewState();
            return;
        }
        player = p;
        playingAll = all;
        p.setOnCompletionListener(done -> {
            if (player != done) return;
            boolean more = playingAll && i + 1 < script.length;
            stopPlayback();
            if (more) play(i + 1, true);
        });
        p.start();
        if (review) showReviewState();
    }

    private void stopPlayback() {
        if (player == null) return;
        player.release();
        player = null;
        playingAll = false;
        if (review) showReviewState();
    }

    /**
     * Save: the audio is already in the files. With models installed, offers
     * Re-test all models with the new recording; then back to the settings.
     */
    private void save() {
        stopPlayback();
        if (!ModelStore.hasAnyModel(this)) {
            finish();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.recording_saved)
                .setPositiveButton(R.string.setting_retest_all,
                        (d, w) -> ModelJobs.retestAll(getApplicationContext()))
                .setNegativeButton(R.string.action_close, null)
                .setOnDismissListener(d -> finish())
                .show();
    }
}
