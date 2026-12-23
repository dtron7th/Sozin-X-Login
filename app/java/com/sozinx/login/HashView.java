package com.sozinx.login;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

import java.util.Random;

/**
 * Shows the SHA-256 being made: every character flickers, and they lock into place from left to right.
 * Each character has its own fixed spot, so the text doesn't jump around while it changes.
 */
final class HashView extends View {
    private static final String HEX = "0123456789abcdef";
    private static final int PER_LINE = 32;
    private static final long FLICKER_MS = 45;
    // the last character locks in here, which leaves a moment to see the finished value
    private static final float LOCKED_AT = 0.8f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random random = new Random();
    private final char[] noise = new char[PER_LINE * 2];
    private final char[] one = new char[1];
    private String hash = "";
    private float progress;
    private long flickered;
    private float textSize = 1f;

    HashView(Context context, Typeface font, int color) {
        super(context);
        paint.setTypeface(font);
        paint.setColor(color);
    }

    void setTextSize(float px) {
        textSize = px;
        paint.setTextSize(px);
        invalidate();
    }

    int neededHeight() {
        return (int) Math.ceil(textSize * 4.6f);
    }

    void setHash(String value) {
        hash = value;
        progress = 0f;
        flickered = 0;
        setContentDescription(value.isEmpty() ? null : "SHA-256");
        invalidate();
    }

    /** 0 is all flickering, 1 is finished. */
    void setProgress(float value) {
        progress = value;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (hash.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (now - flickered >= FLICKER_MS) {
            flickered = now;
            for (int i = 0; i < noise.length; i++) noise[i] = HEX.charAt(random.nextInt(16));
        }
        int locked = Math.min(hash.length(), (int) (hash.length() * progress / LOCKED_AT));
        float line = textSize * 1.6f;
        float cell = Math.min(textSize * 0.68f, getWidth() / (float) PER_LINE);
        paint.setAlpha(255);
        paint.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("SHA-256:", 0, textSize, paint);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int i = 0; i < hash.length(); i++) {
            boolean done = i < locked;
            one[0] = done ? hash.charAt(i) : noise[i];
            paint.setAlpha(done ? 255 : 110);
            canvas.drawText(one, 0, 1, (i % PER_LINE + 0.5f) * cell, textSize + line * (i / PER_LINE + 1), paint);
        }
    }
}
