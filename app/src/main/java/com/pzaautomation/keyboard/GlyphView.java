package com.pzaautomation.keyboard;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small icons drawn in code (not letters), so they are always in the middle of their button. */
public class GlyphView extends View {

    /** OPEN = arrow down: opens the panel. */
    public static final int MIN = 0, CLOSE = 1, OPEN = 2, GRIP = 3, SWITCH = 4;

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

    /** SWITCH: on or off. OPEN: points up instead of down. */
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
        setMeasuredDimension(kind == SWITCH ? Math.round(38 * density) : sizePx, sizePx);
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        if (bg.getColor() >>> 24 != 0 && kind != SWITCH) {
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
                float side = ticked ? 0.57f : 0.43f;
                path.moveTo(w * 0.34f, h * side);
                path.lineTo(w * 0.5f, h * (1.02f - side));
                path.lineTo(w * 0.66f, h * side);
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
            case SWITCH:
                float th = 10 * density, tw = 18 * density;
                Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
                track.setColor(ticked ? 0xFF43A047 : 0xFF555555);
                rect.set(w / 2f - tw, h / 2f - th, w / 2f + tw, h / 2f + th);
                c.drawRoundRect(rect, th, th, track);
                track.setColor(fg.getColor());
                c.drawCircle(w / 2f + (ticked ? tw - th : th - tw), h / 2f, th - 2 * density, track);
                break;
            default:
                break;
        }
    }
}
