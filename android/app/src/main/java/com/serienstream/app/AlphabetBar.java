package com.serienstream.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

public class AlphabetBar extends View {

    public interface Listener { void onLetter(char letter); }

    private static final String LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Listener listener;

    public AlphabetBar(Context c, AttributeSet a) {
        super(c, a);
        paint.setColor(0xFFFF6B35);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    public void setListener(Listener l) { listener = l; }

    @Override
    protected void onDraw(Canvas canvas) {
        float h = getHeight() / (float) LETTERS.length();
        float size = Math.min(h * 0.75f, 13 * getResources().getDisplayMetrics().scaledDensity);
        paint.setTextSize(size);
        for (int i = 0; i < LETTERS.length(); i++) {
            canvas.drawText(String.valueOf(LETTERS.charAt(i)), getWidth() / 2f, h * i + h / 2f + size / 3f, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
            getParent().requestDisallowInterceptTouchEvent(true);
            float h = getHeight() / (float) LETTERS.length();
            int idx = Math.max(0, Math.min(LETTERS.length() - 1, (int) (e.getY() / h)));
            if (listener != null) listener.onLetter(LETTERS.charAt(idx));
            return true;
        }
        return true;
    }
}
