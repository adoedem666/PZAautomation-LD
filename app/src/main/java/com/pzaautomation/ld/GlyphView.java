package com.pzaautomation.ld;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small icons drawn in code (not letters), so they are always in the middle of their button. */
public class GlyphView extends View {

    /** OPEN = arrow down: opens the panel. */
    public static final int MIN = 0, CLOSE = 1, OPEN = 2, GRIP = 3, TICK = 4;

    private final int kind, sizePx;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final float density;
    private boolean round = false, ticked = false;

    public GlyphView(Context c, int kind, int color, int bgColor, float sizeDp) {
        super(c);
        this.kind = kind;
        density = c.getResources().getDisplayMetrics().density;
        sizePx = Math.round(sizeDp * density);
        bg.setColor(bgColor);
        fg.setColor(color);
        fg.setStyle(Paint.Style.STROKE);
        fg.setStrokeWidth(2f * density);
        fg.setStrokeCap(Paint.Cap.ROUND);
        fg.setStrokeJoin(Paint.Join.ROUND);
        setClickable(true);
    }

    /** A circle behind it instead of a rounded square. */
    public void setRound(boolean r) {
        round = r;
        invalidate();
    }

    /** TICK: ticked or not. */
    public void setTicked(boolean on) {
        if (ticked == on) return;
        ticked = on;
        invalidate();
    }

    /** Change the background (the ✕ turns bright red while it waits for the second tap). */
    public void setBgColor(int color) {
        bg.setColor(color);
        invalidate();
    }

    @Override
    protected void onMeasure(int w, int h) {
        setMeasuredDimension(sizePx, sizePx);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (bg.getColor() >>> 24 != 0) {
            if (round) {
                c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, bg);
            } else {
                rect.set(0, 0, w, h);
                c.drawRoundRect(rect, 8 * density, 8 * density, bg);
            }
        }
        switch (kind) {
            case MIN:
                c.drawLine(w * 0.32f, h * 0.5f, w * 0.68f, h * 0.5f, fg);
                break;
            case CLOSE:
                c.drawLine(w * 0.34f, h * 0.34f, w * 0.66f, h * 0.66f, fg);
                c.drawLine(w * 0.66f, h * 0.34f, w * 0.34f, h * 0.66f, fg);
                break;
            case OPEN:
                // a little above the middle, which looks centred inside a circle
                path.reset();
                path.moveTo(w * 0.34f, h * 0.43f);
                path.lineTo(w * 0.5f, h * 0.59f);
                path.lineTo(w * 0.66f, h * 0.43f);
                c.drawPath(path, fg);
                break;
            case GRIP:
                Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
                dot.setColor(fg.getColor());
                float r = 1.7f * density;
                for (int i = 0; i < 3; i++) {
                    float y = h * (0.32f + i * 0.18f);
                    c.drawCircle(w * 0.4f, y, r, dot);
                    c.drawCircle(w * 0.6f, y, r, dot);
                }
                break;
            case TICK:
                float half = 8 * density, cx = w / 2f, cy = h / 2f;
                Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
                box.setColor(fg.getColor());
                box.setStyle(ticked ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
                box.setStrokeWidth(1.5f * density);
                rect.set(cx - half, cy - half, cx + half, cy + half);
                c.drawRoundRect(rect, 4 * density, 4 * density, box);
                if (!ticked) break;
                box.setStyle(Paint.Style.STROKE);
                box.setColor(0xFF1B1B1B);
                box.setStrokeWidth(2.2f * density);
                box.setStrokeCap(Paint.Cap.ROUND);
                box.setStrokeJoin(Paint.Join.ROUND);
                path.reset();
                path.moveTo(cx - half * 0.5f, cy + half * 0.05f);
                path.lineTo(cx - half * 0.1f, cy + half * 0.45f);
                path.lineTo(cx + half * 0.55f, cy - half * 0.4f);
                c.drawPath(path, box);
                break;
            default:
                break;
        }
    }
}
