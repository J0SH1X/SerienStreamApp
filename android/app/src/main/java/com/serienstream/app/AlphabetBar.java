package com.serienstream.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

public class AlphabetBar extends View {

    public interface Listener { void onLetter(char letter); }

    private static final String LETTERS = "#ABCDEFGHIJKLMNOPQRSTUVWXYZ";

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Listener listener;
    private Runnable onDone;
    private int current;

    public AlphabetBar(Context c, AttributeSet a) {
        super(c, a);
        paint.setColor(0xFFFF6B35);
        paint.setTextAlign(Paint.Align.CENTER);
    }

    public void setListener(Listener l) { listener = l; }

    /** D-pad only: called when OK / left leaves the bar. */
    public void setOnDone(Runnable r) { onDone = r; }

    public void setCurrent(char letter) {
        current = Math.max(0, LETTERS.indexOf(letter));
        invalidate();
    }

    @Override
    protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previous) {
        super.onFocusChanged(focused, direction, previous);
        invalidate();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            int step = keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
            current = Math.max(0, Math.min(LETTERS.length() - 1, current + step));
            if (listener != null) listener.onLetter(LETTERS.charAt(current));
            invalidate();
            return true;
        }
        if (onDone != null && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                || keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
            onDone.run();
            return true;
        }
        return super.onKeyDown(keyCode, e);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float h = getHeight() / (float) LETTERS.length();
        float size = Math.min(h * 0.75f, 13 * getResources().getDisplayMetrics().scaledDensity);
        paint.setTextSize(size);
        for (int i = 0; i < LETTERS.length(); i++) {
            if (isFocused() && i == current) {
                paint.setColor(0xFFFF6B35);
                canvas.drawCircle(getWidth() / 2f, h * i + h / 2f, Math.min(getWidth() / 2f, h * 0.75f), paint);
                paint.setColor(0xFFFFFFFF);
            }
            canvas.drawText(String.valueOf(LETTERS.charAt(i)), getWidth() / 2f, h * i + h / 2f + size / 3f, paint);
            paint.setColor(0xFFFF6B35);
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
