package com.ionecho.privatevoicekeyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import com.google.android.material.color.MaterialColors;

/**
 * Level band around the mic that reacts to the mic level (0..1), smoothed by
 * MicLevel: a solid round band in the button color that rests thin in silence,
 * grows with the voice, and takes the heard color while the level is above the
 * noise floor. While listening, a thin rim just outside the button goes from
 * orange toward yellow and widens with the level. The band color follows the
 * Material 3 theme (colorPrimary) until set, so it matches the app, the
 * keyboard, and the recognizer popup in both light and dark mode.
 */
public class MicLevelView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final MicLevel level = new MicLevel();
    private int baseColor = Color.WHITE;
    private int heardColor = Color.WHITE;
    private boolean rim;

    public MicLevelView(Context c) { super(c); init(); }
    public MicLevelView(Context c, AttributeSet a) { super(c, a); init(); }
    public MicLevelView(Context c, AttributeSet a, int s) { super(c, a, s); init(); }

    private void init() {
        paint.setStyle(Paint.Style.STROKE);
        // Resolve the theme's primary color from the (Material-themed) context.
        baseColor = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorPrimary, Color.WHITE);
        heardColor = baseColor;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    /**
     * Override the band color (defaults to the theme's colorPrimary), its
     * color while the voice is heard (defaults to the same), and whether the
     * level rim shows (while listening).
     */
    public void setColor(int color, int heardColor, boolean rim) {
        baseColor = color;
        this.heardColor = heardColor;
        this.rim = rim;
        invalidate();
    }

    /** level: the engine level, 0..1; on the main thread. */
    public void setLevel(float level) {
        this.level.set(MicLevel.fromEngine(level), SystemClock.uptimeMillis());
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        // Frame-driven: move the level on to this frame. The next frame is
        // asked for only while the ring moves; a detached view gets none.
        boolean moving = level.step(SystemClock.uptimeMillis());
        float shown = level.shown();  // 0 = at rest

        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        // Around the 67dp record button of ime_mic_area, from 3dp past its
        // edge out to 2.2dp at rest and 20dp at full level: a 113dp circle.
        float inner = dp(33.5f + 3f);
        float full = Math.min(1f, shown * 1.3f);
        float outer = inner + dp(2.2f + 17.8f * full);

        paint.setStrokeWidth(outer - inner);
        paint.setColor(level.heard() ? heardColor : baseColor);
        paint.setAlpha(Math.round(255 * (0.4f + 0.55f * shown)));
        canvas.drawCircle(cx, cy, (inner + outer) / 2f, paint);

        if (rim) {
            paint.setStrokeWidth(dp(1f + 1.5f * full));
            paint.setColor(Color.argb(Math.round(255 * (0.4f + 0.6f * full)),
                    255, Math.round(120 + 100 * full), Math.round(100 * full)));
            canvas.drawCircle(cx, cy, inner + dp(0.8f), paint);
        }

        if (moving) postInvalidateOnAnimation();
    }
}
