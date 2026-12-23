package com.sozinx.login;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.common.BitMatrix;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LoginActivity extends Activity {
    // Window size and place, measured from the yellow box in the mockup.
    private static final float WINDOW_WIDTH = 0.52f;
    private static final float WINDOW_RATIO = 1.583f;
    private static final float WINDOW_RAISE = 0.043f;

    // Where updates come from: the files at the top of the GitHub repo.
    private static final String UPDATE_INFO =
            "https://raw.githubusercontent.com/dtron7th/Sozin-X-Login/main/version.json";
    private static final long CHECK_EVERY_MS = 10 * 60 * 1000;

    private static final int INK = 0xFF16202B;
    private static final int GREEN = 0xFF22B45A;
    private static final int RED = 0xFFD64545;

    private static final long TO_CONNECTED_MS = 700;
    private static final long TO_DONE_MS = 1100;
    private static final long FADE_MS = 650;
    private static final long FLASH_MS = 700; // half a flash of "Updating..."
    private static final long UPDATE_MIN_MS = 2800; // a small update still shows a smooth loader

    private FrameLayout root;
    private TextView title, button, status, updatingText;
    private View dot;
    private CloseButton close;
    private LinearLayout statusRow;
    private LoaderView loader;
    private ImageView qrView;
    private ValueAnimator loading;
    private ObjectAnimator flash;
    private boolean busy;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Bitmap code;                 // the finished QR code, once connected
    private boolean visible;
    private boolean checking;
    private boolean updating;            // an update is downloading, so the QR code stays hidden
    private boolean askedPermission;
    private float shown;                 // how far the update loader has got
    private UpdateFeed.Info waiting;     // an update found while the connect loader was running
    private File ready;                  // a downloaded update, ready to install
    private final Runnable checkAgain = new Runnable() {
        @Override
        public void run() {
            checkForUpdate();
            root.postDelayed(this, CHECK_EVERY_MS);
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        buildViews();
        setContentView(root);
        layoutWindow();
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        layoutWindow();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        root.removeCallbacks(checkAgain);
        root.post(checkAgain);
    }

    @Override
    protected void onStop() {
        visible = false;
        root.removeCallbacks(checkAgain);
        // Android closes an app while it replaces it, so the new version goes in once the window is shut.
        if (Installer.canBeSilent(this)) installReady();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        if (flash != null) flash.cancel();
        if (loading != null) {
            loading.removeAllUpdateListeners();
            loading.cancel();
        }
        super.onDestroy();
    }

    private void buildViews() {
        Typeface geist = Typeface.createFromAsset(getAssets(), "fonts/Geist-Thin.ttf");

        root = new FrameLayout(this);
        root.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(22));
            }
        });
        root.setClipToOutline(true);

        ImageView wallpaper = new ImageView(this);
        wallpaper.setImageResource(R.drawable.wallpaper);
        wallpaper.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(wallpaper, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        title = text(geist, "Sozin-X Login");
        root.addView(title);

        button = text(geist, "Connect to device");
        button.setGravity(Gravity.CENTER);
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                connect();
            }
        });
        root.addView(button);

        close = new CloseButton(this);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishAndRemoveTask();
            }
        });
        root.addView(close);

        dot = new View(this);
        status = text(geist, "");
        statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER);
        statusRow.addView(dot);
        statusRow.addView(status);
        statusRow.setAlpha(0f);
        root.addView(statusRow);

        qrView = new ImageView(this);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrView.setContentDescription("Login QR code");
        qrView.setVisibility(View.INVISIBLE);
        GradientDrawable card = new GradientDrawable();
        card.setColor(Color.WHITE);
        card.setCornerRadius(dp(10));
        qrView.setBackground(card);
        root.addView(qrView);

        updatingText = text(geist, "Updating...");
        updatingText.setAlpha(0f);
        root.addView(updatingText);

        loader = new LoaderView(this);
        loader.setAlpha(0f);
        root.addView(loader);
    }

    private TextView text(Typeface font, String value) {
        TextView view = new TextView(this);
        view.setTypeface(font);
        view.setTextColor(INK);
        view.setIncludeFontPadding(false);
        view.setSingleLine(true);
        view.setText(value);
        return view;
    }

    /** Sizes the window, then places everything as a share of it so it matches on any screen. */
    private void layoutWindow() {
        Point screen = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(screen);
        int w = screen.x >= screen.y
                ? Math.max(Math.round(screen.x * WINDOW_WIDTH), Math.min(dp(480), Math.round(screen.x * 0.92f)))
                : Math.round(screen.x * 0.92f);
        w = Math.min(w, Math.round(screen.y * 0.86f * WINDOW_RATIO));
        int h = Math.round(w / WINDOW_RATIO);

        Window window = getWindow();
        WindowManager.LayoutParams attrs = window.getAttributes();
        attrs.width = w;
        attrs.height = h;
        attrs.gravity = Gravity.CENTER;
        attrs.y = -Math.round(screen.y * WINDOW_RAISE);
        window.setAttributes(attrs);

        size(title, h * 0.105f);
        place(title, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.LEFT, Math.round(w * 0.098f), Math.round(h * 0.29f), 0, 0);

        int pillHeight = Math.max(Math.round(h * 0.115f), dp(36));
        int pillPad = Math.round(pillHeight * 0.5f);
        int pillWidth;
        size(button, pillHeight * 0.38f);
        button.setPadding(pillPad, 0, pillPad, 0);
        button.setBackground(pill(pillHeight));
        pillWidth = (int) Math.ceil(button.getPaint().measureText(button.getText().toString())) + 2 * pillPad;
        int edge = Math.round(h * 0.05f);
        place(button, pillWidth, pillHeight, Gravity.TOP | Gravity.LEFT, edge, edge, 0, 0);
        place(close, pillHeight, pillHeight, Gravity.TOP | Gravity.RIGHT, 0, edge, edge, 0);

        size(status, pillHeight * 0.38f);
        int dotSize = Math.round(pillHeight * 0.24f);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotParams.rightMargin = Math.round(dotSize * 0.8f);
        dot.setLayoutParams(dotParams);
        // Same spot as the pill button, which it replaces.
        place(statusRow, pillWidth, pillHeight, Gravity.TOP | Gravity.LEFT, edge, edge, 0, 0);

        int qr = Math.round(h * 0.345f);
        place(qrView, qr, qr, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Math.round(h * 0.571f), 0, 0);

        size(updatingText, pillHeight * 0.38f);
        place(updatingText, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, 0, 0, Math.round(h * 0.075f));

        int inset = Math.round(w * 0.03f);
        place(loader, w - 2 * inset, dp(3), Gravity.BOTTOM | Gravity.LEFT, inset, 0, 0, Math.round(h * 0.032f));
    }

    private static void size(TextView view, float px) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, px);
    }

    private static void place(View view, int w, int h, int gravity, int left, int top, int right, int bottom) {
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(w, h, gravity);
        params.setMargins(left, top, right, bottom);
        view.setLayoutParams(params);
    }

    private RippleDrawable pill(int height) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(0x8CFFFFFF);
        shape.setStroke(Math.max(1, dp(1)), 0x5916202B);
        shape.setCornerRadius(height / 2f);
        return new RippleDrawable(ColorStateList.valueOf(0x2616202B), shape, null);
    }

    /** Fades the pill button out and puts the dot and text in its place. */
    private void showStatus(String label, int color) {
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(color);
        dot.setBackground(circle);
        status.setText(label);
        statusRow.animate().cancel();
        statusRow.setAlpha(0f);
        statusRow.animate().alpha(1f).setDuration(300);
        button.setEnabled(false);
        button.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            @Override
            public void run() {
                button.setVisibility(View.INVISIBLE);
            }
        });
    }

    /** Brings the pill button back so the user can try again. */
    private void showButton() {
        statusRow.animate().alpha(0f).setDuration(200);
        button.animate().cancel();
        button.setVisibility(View.VISIBLE);
        button.setAlpha(0f);
        button.setEnabled(true);
        button.animate().alpha(1f).setDuration(300);
    }

    // ---- the login steps ----

    /** Step 1: find this device's ID. */
    private void connect() {
        if (busy) return;
        busy = true;
        if (updating) {
            connectDuringUpdate();
            return;
        }
        statusRow.animate().cancel();
        statusRow.setAlpha(0f);
        qrView.animate().cancel();
        qrView.setVisibility(View.INVISIBLE);
        loader.animate().cancel();
        loader.setProgress(0f);
        loader.setAlpha(1f);

        final String id = readDeviceId();
        run(0f, 0.4f, TO_CONNECTED_MS, new Runnable() {
            @Override
            public void run() {
                if (id == null) {
                    fail("Not found");
                } else {
                    showStatus("Connected", GREEN);
                    makeCode(id);
                }
            }
        });
    }

    /** Step 2: ID to SHA-256 to QR code, while the loader runs to 100%. */
    private void makeCode(String id) {
        final Bitmap made;
        try {
            made = draw(DeviceCode.qr(DeviceCode.sha256(id)));
        } catch (Exception e) {
            fail("Try again");
            return;
        }
        run(0.4f, 1f, TO_DONE_MS, new Runnable() {
            @Override
            public void run() {
                code = made;
                busy = false;
                if (waiting != null) {
                    UpdateFeed.Info info = waiting;
                    waiting = null;
                    startUpdate(info);
                } else {
                    reveal();
                }
            }
        });
    }

    /** The loader is already busy with an update, so connect now and show the code when it ends. */
    private void connectDuringUpdate() {
        String id = readDeviceId();
        try {
            if (id == null) {
                fail("Not found");
                return;
            }
            code = draw(DeviceCode.qr(DeviceCode.sha256(id)));
            showStatus("Connected", GREEN);
            busy = false;
        } catch (Exception e) {
            fail("Try again");
        }
    }

    /** Step 3: the loader is at 100%, so fade the QR code in. */
    private void reveal() {
        BitmapDrawable image = new BitmapDrawable(getResources(), code);
        image.setFilterBitmap(true);
        qrView.animate().cancel();
        qrView.setImageDrawable(image);
        qrView.setAlpha(0f);
        qrView.setScaleX(0.94f);
        qrView.setScaleY(0.94f);
        qrView.setVisibility(View.VISIBLE);
        qrView.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(FADE_MS)
                .setInterpolator(new DecelerateInterpolator(2f));
        loader.animate().alpha(0f).setDuration(400);
    }

    private void fail(String label) {
        showStatus(label, RED);
        if (!updating) loader.animate().alpha(0f).setDuration(400);
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                busy = false;
                showButton();
                if (waiting != null) {
                    UpdateFeed.Info info = waiting;
                    waiting = null;
                    startUpdate(info);
                }
            }
        }, 2000);
    }

    // ---- automatic updates ----

    private void checkForUpdate() {
        if (checking || updating || waiting != null) return;
        checking = true;
        worker.execute(new Runnable() {
            @Override
            public void run() {
                UpdateFeed.Info found = null;
                File saved = null;
                try {
                    UpdateFeed.Info info = UpdateFeed.read(UPDATE_INFO);
                    if (info.versionCode > installedVersion()) {
                        found = info;
                        File file = updateFile();
                        if (UpdateFeed.matches(file, info)) saved = file;
                    } else {
                        updateFile().delete();
                    }
                } catch (Exception ignored) {
                    // Offline or nothing published yet: carry on without updating.
                }
                final UpdateFeed.Info info = found;
                final File file = saved;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        checking = false;
                        if (info == null || !visible) return;
                        if (file != null) {
                            ready = file;
                            if (!Installer.canBeSilent(LoginActivity.this)) installReady();
                        } else if (busy) {
                            waiting = info;
                        } else {
                            startUpdate(info);
                        }
                    }
                });
            }
        });
    }

    /** Hides the QR code and downloads the update with the same loader. */
    private void startUpdate(final UpdateFeed.Info info) {
        if (!Installer.isAllowed(this)) {
            if (code != null && qrView.getVisibility() != View.VISIBLE) reveal();
            if (!askedPermission) {
                askedPermission = true;
                try {
                    startActivity(Installer.permissionScreen(this));
                } catch (RuntimeException ignored) {
                    // No such settings screen on this device.
                }
            }
            return;
        }
        updating = true;
        shown = 0f;
        ready = null;
        hideCode();
        loader.animate().cancel();
        loader.setProgress(0f);
        loader.setAlpha(1f);
        startFlash();
        final long started = SystemClock.uptimeMillis();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                boolean ok = false;
                try {
                    UpdateFeed.download(info, updateFile(), new UpdateFeed.Progress() {
                        @Override
                        public void at(final float fraction) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    float paced = (float) (SystemClock.uptimeMillis() - started) / UPDATE_MIN_MS;
                                    shown = Math.min(fraction, paced);
                                    loader.setProgress(shown);
                                }
                            });
                        }
                    });
                    ok = true;
                } catch (Exception ignored) {
                    // The next check tries again.
                }
                final boolean done = ok;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (!done) {
                            finishUpdate(false);
                            return;
                        }
                        long left = UPDATE_MIN_MS - (SystemClock.uptimeMillis() - started);
                        LoginActivity.this.run(shown, 1f, Math.max(200, left), new Runnable() {
                            @Override
                            public void run() {
                                finishUpdate(true);
                            }
                        });
                    }
                });
            }
        });
    }

    private void finishUpdate(boolean ok) {
        updating = false;
        stopFlash();
        if (ok) {
            ready = updateFile();
        }
        if (code != null) {
            reveal();
        } else {
            loader.animate().alpha(0f).setDuration(400);
        }
        // Silent: wait until the window closes. Otherwise Android's prompt needs the window open.
        if (ok && visible != Installer.canBeSilent(this)) installReady();
    }

    /** "Updating..." softly fades in and out until the update is done. */
    private void startFlash() {
        updatingText.animate().cancel();
        flash = ObjectAnimator.ofFloat(updatingText, View.ALPHA, 0f, 1f);
        flash.setDuration(FLASH_MS);
        flash.setInterpolator(new AccelerateDecelerateInterpolator());
        flash.setRepeatMode(ValueAnimator.REVERSE);
        flash.setRepeatCount(ValueAnimator.INFINITE);
        flash.start();
    }

    private void stopFlash() {
        if (flash != null) flash.cancel();
        flash = null;
        updatingText.animate().alpha(0f).setDuration(250);
    }

    private void hideCode() {
        qrView.animate().cancel();
        if (qrView.getVisibility() != View.VISIBLE) return;
        qrView.animate().alpha(0f).setDuration(250).withEndAction(new Runnable() {
            @Override
            public void run() {
                qrView.setVisibility(View.INVISIBLE);
            }
        });
    }

    private void installReady() {
        final File apk = ready;
        ready = null;
        if (apk == null || worker.isShutdown()) return;
        final Context app = getApplicationContext();
        worker.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    Installer.install(app, apk);
                } catch (Exception ignored) {
                    // The file is kept, so the next launch tries again.
                }
            }
        });
    }

    private File updateFile() {
        return new File(getCacheDir(), "update.apk");
    }

    private int installedVersion() throws PackageManager.NameNotFoundException {
        return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
    }

    /**
     * Android 10 and newer block normal apps from reading the IMEI, so this uses Android's own
     * device ID. It stays the same when the app is updated or reinstalled with the same signing
     * key, and changes after a factory reset.
     */
    private String readDeviceId() {
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        return id == null || id.isEmpty() ? null : id;
    }

    private void run(float from, float to, final long ms, final Runnable after) {
        loading = ValueAnimator.ofFloat(from, to);
        loading.setDuration(ms);
        loading.setInterpolator(new DecelerateInterpolator(1.3f));
        loading.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            private boolean done;

            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                loader.setProgress((Float) a.getAnimatedValue());
                if (!done && a.getAnimatedFraction() >= 1f) {
                    done = true;
                    loader.post(after);
                }
            }
        });
        loading.start();
    }

    /** Draws the code large with whole-pixel squares, so it stays sharp and easy to scan. */
    private static Bitmap draw(BitMatrix code) {
        int scale = 8, n = code.getWidth(), side = n * scale;
        int[] pixels = new int[side * side];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                pixels[y * side + x] = code.get(x / scale, y / scale) ? INK : Color.WHITE;
            }
        }
        return Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
