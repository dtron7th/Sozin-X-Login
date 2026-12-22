package com.sozinx.login;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** The thin loader along the bottom of the window. */
final class LoaderView extends View {
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float progress;

    LoaderView(Context context) {
        super(context);
        track.setColor(0x1F1B2733);
        fill.setColor(0xFF2196F3);
    }

    void setProgress(float value) {
        progress = Math.max(0f, Math.min(1f, value));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight(), r = h / 2f;
        canvas.drawRoundRect(0, 0, w, h, r, r, track);
        if (progress > 0f) {
            canvas.drawRoundRect(0, 0, Math.max(h, w * progress), h, r, r, fill);
        }
    }
}
