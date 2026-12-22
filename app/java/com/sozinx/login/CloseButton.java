package com.sozinx.login;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

/** The round close button from sozin-x.com: gray glass, thin white border, white X. */
final class CloseButton extends View {
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);

    CloseButton(Context context) {
        super(context);
        line.setColor(Color.WHITE);
        line.setStrokeCap(Paint.Cap.ROUND);
        GradientDrawable glass = new GradientDrawable();
        glass.setShape(GradientDrawable.OVAL);
        glass.setColor(GLASS);
        glass.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), BORDER);
        setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), glass, null));
        setContentDescription("Close");
        setClickable(true);
        setFocusable(true);
    }

    private static final int GLASS = 0x44797979;
    private static final int BORDER = 0x1FFFFFFF;

    @Override
    protected void onDraw(Canvas canvas) {
        // Same proportions as the site's icon: the X is a quarter of the button, the line 1/24 of it.
        float size = getWidth(), a = size * 0.375f, b = size * 0.625f;
        line.setStrokeWidth(size / 24f);
        canvas.drawLine(a, a, b, b, line);
        canvas.drawLine(b, a, a, b, line);
    }
}
