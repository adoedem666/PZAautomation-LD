package com.pzaautomation.ld;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Ikon kecil yang digambar sendiri (bukan huruf), supaya selalu pas di tengah tombolnya. */
public class GlyphView extends View {

    public static final int MIN = 0, CLOSE = 1, EXPAND = 2, GRIP = 3;

    private final int kind, sizePx;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();
    private final float density;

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

    /** Ganti warna latar (misalnya ✕ jadi merah terang saat menunggu ketukan kedua). */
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
            rect.set(0, 0, w, h);
            c.drawRoundRect(rect, 8 * density, 8 * density, bg);
        }
        switch (kind) {
            case MIN:
                c.drawLine(w * 0.32f, h * 0.5f, w * 0.68f, h * 0.5f, fg);
                break;
            case CLOSE:
                c.drawLine(w * 0.34f, h * 0.34f, w * 0.66f, h * 0.66f, fg);
                c.drawLine(w * 0.66f, h * 0.34f, w * 0.34f, h * 0.66f, fg);
                break;
            case EXPAND:
                path.reset();
                path.moveTo(w * 0.55f, h * 0.3f);
                path.lineTo(w * 0.7f, h * 0.3f);
                path.lineTo(w * 0.7f, h * 0.45f);
                path.moveTo(w * 0.45f, h * 0.7f);
                path.lineTo(w * 0.3f, h * 0.7f);
                path.lineTo(w * 0.3f, h * 0.55f);
                path.moveTo(w * 0.7f, h * 0.3f);
                path.lineTo(w * 0.3f, h * 0.7f);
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
            default:
                break;
        }
    }
}
