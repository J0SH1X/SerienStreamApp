package com.serienstream.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** The few icons of the old UI, drawn on a 24 x 24 grid: those systems know no vector files, and their fonts lack the glyphs. */
final class LegacyIcon extends Drawable {
    enum Shape { BACK, SEARCH, SETTINGS, STAR, STAR_EMPTY, DOWNLOAD, CHECK, PLAY, PAUSE, REWIND, FORWARD }

    private final Shape shape;
    private final int size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    LegacyIcon(Context c, Shape shape, int sizeDp, int color) {
        this.shape = shape;
        size = Math.round(sizeDp * c.getResources().getDisplayMetrics().density);
        paint.setColor(color);
        paint.setStrokeWidth(2);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        boolean fill = shape == Shape.STAR || shape == Shape.PLAY || shape == Shape.REWIND || shape == Shape.FORWARD;
        paint.setStyle(fill ? Paint.Style.FILL : Paint.Style.STROKE);
        switch (shape) {
            case BACK: line(20, 12, 5, 12); line(11, 6, 5, 12, 11, 18); break;
            case SEARCH: path.addCircle(10.5f, 10.5f, 6, Path.Direction.CW); line(15, 15, 20, 20); break;
            case SETTINGS:
                path.addCircle(12, 12, 3, Path.Direction.CW);
                path.addCircle(12, 12, 6.5f, Path.Direction.CW);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float x = (float) Math.cos(a), y = (float) Math.sin(a);
                    line(12 + 7 * x, 12 + 7 * y, 12 + 9.5f * x, 12 + 9.5f * y);
                }
                break;
            case STAR: case STAR_EMPTY:
                for (int i = 0; i < 10; i++) {
                    double a = Math.PI / 5 * i - Math.PI / 2;
                    float r = i % 2 == 0 ? 9.5f : 4;
                    float x = 12 + r * (float) Math.cos(a), y = 12.5f + r * (float) Math.sin(a);
                    if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
                }
                path.close();
                break;
            case DOWNLOAD: line(12, 4, 12, 15); line(7, 10.5f, 12, 15.5f, 17, 10.5f); line(5, 20, 19, 20); break;
            case CHECK: line(5, 12.5f, 10, 17.5f, 19, 7); break;
            case PLAY: line(7, 4, 20, 12, 7, 20); path.close(); break;
            case PAUSE: paint.setStrokeWidth(4); line(8, 6, 8, 18); line(16, 6, 16, 18); break;
            case REWIND: line(12, 5, 2, 12, 12, 19); path.close(); line(22, 5, 12, 12, 22, 19); path.close(); break;
            case FORWARD: line(12, 5, 22, 12, 12, 19); path.close(); line(2, 5, 12, 12, 2, 19); path.close(); break;
        }
    }

    private void line(float... p) {
        path.moveTo(p[0], p[1]);
        for (int i = 2; i < p.length; i += 2) path.lineTo(p[i], p[i + 1]);
    }

    @Override public void draw(Canvas c) {
        RectF b = new RectF(getBounds());
        float s = Math.min(b.width(), b.height()) / 24;
        c.save();
        c.translate(b.centerX() - 12 * s, b.centerY() - 12 * s);
        c.scale(s, s);
        c.drawPath(path, paint);
        c.restore();
    }

    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int a) { paint.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter f) { paint.setColorFilter(f); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
