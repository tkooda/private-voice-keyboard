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
 * Level ring around the mic that reacts to the mic level (0..1), smoothed by
 * MicLevel: it rests in silence, grows with the voice, and takes the heard
 * color while the level is above the noise floor. The ring color follows the
 * Material 3 theme (colorPrimary), so it matches the app, the keyboard, and the
 * recognizer popup in both light and dark mode.
 */
public class MicLevelView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final MicLevel level = new MicLevel();
    private int baseColor = Color.WHITE;
    private int heardColor = Color.WHITE;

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
     * Override the ring color (defaults to the theme's colorPrimary) and its
     * color while the voice is heard (defaults to the same).
     */
    public void setColor(int color, int heardColor) {
        baseColor = color;
        this.heardColor = heardColor;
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
        float min = Math.min(getWidth(), getHeight()) / 2f;

        // A thin light ring at rest; wider, larger and solid with the voice.
        paint.setStrokeWidth(min * (0.03f + 0.05f * shown));
        paint.setColor(level.heard() ? heardColor : baseColor);
        paint.setAlpha((int) (96 + 159 * shown));  // 96..255
        canvas.drawCircle(cx, cy, min * (0.72f + 0.2f * shown), paint);

        if (moving) postInvalidateOnAnimation();
    }
}
