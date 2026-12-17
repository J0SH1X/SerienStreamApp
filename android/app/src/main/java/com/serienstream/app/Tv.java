package com.serienstream.app;

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.card.MaterialCardView;

/** Android TV / Google TV helpers (D-pad focus handling). */
@androidx.annotation.RequiresApi(21)
public final class Tv {
    private Tv() {}

    public static boolean is(Context c) {
        UiModeManager m = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
        return m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
    }

    /** MaterialCardView paints its own stroke over the foreground, so highlight the stroke itself. */
    public static void highlight(View itemView) {
        MaterialCardView card = (MaterialCardView) itemView;
        int width = card.getStrokeWidth(), color = card.getStrokeColor();
        float density = card.getResources().getDisplayMetrics().density;
        card.setOnFocusChangeListener((v, focused) -> {
            card.setStrokeWidth(focused ? Math.round(3 * density) : width);
            card.setStrokeColor(focused ? Color.WHITE : color);
            card.setCardBackgroundColor(focused ? 0xFF3A3A3A : 0xFF1E1E1E);
        });
    }

    /** Scrolls to a row and focuses it once it has been laid out. No-op on phones. */
    public static void focusRow(RecyclerView list, int position) {
        if (!is(list.getContext())) return;
        RecyclerView.Adapter<?> a = list.getAdapter();
        if (a == null || a.getItemCount() == 0) return;
        int pos = Math.max(0, Math.min(position, a.getItemCount() - 1));
        list.scrollToPosition(pos);
        focusWhenReady(list, pos, 10);
    }

    private static void focusWhenReady(RecyclerView list, int pos, int tries) {
        list.postDelayed(() -> {
            RecyclerView.ViewHolder h = list.findViewHolderForAdapterPosition(pos);
            View v = h != null ? h.itemView : null;
            if ((v == null || !v.requestFocus()) && tries > 0) focusWhenReady(list, pos, tries - 1);
        }, 50);
    }
}
