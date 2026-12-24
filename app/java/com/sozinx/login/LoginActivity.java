package com.sozinx.login;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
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
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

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
    // The part after # stays in the browser: it is never sent to the web host.
    private static final String LOGIN_PAGE = "https://sozin-x.com/#login=";
    private static final long CHECK_EVERY_MS = 10 * 60 * 1000;

    private static final int INK = 0xFF16202B;

    private static final int CAMERA_REQUEST = 1;
    private static final long OUT_MS = 400;
    private static final long VALUE_IN_MS = 600;
    private static final long VALUE_GAP_MS = 500;   // the 3 values fade in this far apart
    // The loader's time is split in half: first the card information, then the SHA-256.
    private static final long HALF_MS = 3000;
    private static final long FADE_MS = 650;
    private static final long FLASH_MS = 700; // half a flash of "Updating..."
    private static final long UPDATE_MIN_MS = 2800; // a small update still shows a smooth loader

    private FrameLayout root;
    private TextView title, button, updatingText, tapHint;
    private final TextView[] values = new TextView[3];
    private HashView hashText;
    private FrameLayout scannerWindow;
    private IdScanner scanner;           // the open camera window
    private IdScanner warm;              // the next one, loaded ahead of time with its camera off
    private final Runnable warmUp = new Runnable() {
        @Override
        public void run() {
            if (!visible || warm != null || scanner != null) return;
            try {
                warm = new IdScanner(LoginActivity.this);
                scannerWindow.addView(warm, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } catch (RuntimeException e) {
                warm = null; // Android System WebView is not ready; Scan ID tries again
            }
        }
    };
    private CloseButton close;
    private LoaderView loader;
    private ImageView qrView;
    private ValueAnimator loading;
    private ObjectAnimator flash;
    private boolean busy;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private String login;                // the SHA-256 inside the QR code
    private Bitmap code;                 // the finished QR code, once an ID is scanned
    private boolean visible;
    private boolean checking;
    private boolean updating;            // an update is downloading, so the QR code stays hidden
    private boolean askedPermission;
    private float shown;                 // how far the update loader has got
    private UpdateFeed.Info waiting;     // an update found while an ID was being scanned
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
        root.postDelayed(warmUp, 300);
    }

    @Override
    protected void onStop() {
        visible = false;
        root.removeCallbacks(checkAgain);
        if (scanner != null) cancelScan();
        coolDown();
        // Android closes an app while it replaces it, so the new version goes in once the window is shut.
        if (Installer.canBeSilent(this)) installReady();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        if (scanner != null) closeScanner();
        coolDown();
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

        button = text(geist, "Scan ID");
        button.setGravity(Gravity.CENTER);
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                scanId();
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

        for (int i = 0; i < values.length; i++) {
            values[i] = text(geist, "");
            values[i].setEllipsize(TextUtils.TruncateAt.END);
            values[i].setAlpha(0f);
            root.addView(values[i]);
        }

        hashText = new HashView(this, geist, INK);
        hashText.setAlpha(0f);
        root.addView(hashText);

        qrView = new ImageView(this);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrView.setContentDescription("Log in to Sozin-X");
        qrView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openWebsite();
            }
        });
        qrView.setVisibility(View.INVISIBLE);
        GradientDrawable card = new GradientDrawable();
        card.setColor(Color.WHITE);
        card.setCornerRadius(dp(10));
        qrView.setBackground(card);
        root.addView(qrView);

        tapHint = text(geist, "Tap the QR code to login");
        tapHint.setAlpha(0f);
        root.addView(tapHint);

        updatingText = text(geist, "Updating...");
        updatingText.setAlpha(0f);
        root.addView(updatingText);

        loader = new LoaderView(this);
        loader.setAlpha(0f);
        root.addView(loader);

        scannerWindow = new FrameLayout(this);
        scannerWindow.setBackgroundColor(Color.BLACK);
        scannerWindow.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(14));
            }
        });
        scannerWindow.setClipToOutline(true);
        scannerWindow.setVisibility(View.INVISIBLE);
        root.addView(scannerWindow);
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

        for (int i = 0; i < values.length; i++) {
            size(values[i], h * 0.048f);
            place(values[i], Math.round(w * 0.8f), ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.LEFT, Math.round(w * 0.098f), Math.round(h * (0.285f + 0.077f * i)), 0, 0);
        }

        // the SHA-256 takes the same spot as the card information
        hashText.setTextSize(h * 0.048f);
        place(hashText, Math.round(w * 0.8f), hashText.neededHeight(),
                Gravity.TOP | Gravity.LEFT, Math.round(w * 0.098f), Math.round(h * 0.285f), 0, 0);

        // The camera window, measured from the orange box in the mockup.
        place(scannerWindow, Math.round(w * 0.577f), Math.round(h * 0.567f),
                Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Math.round(h * 0.188f), 0, 0);

        int qr = Math.round(h * 0.345f);
        place(qrView, qr, qr, Gravity.TOP | Gravity.CENTER_HORIZONTAL, 0, Math.round(h * 0.571f), 0, 0);

        // in the blue part of the wallpaper, up and to the right of the QR code
        size(tapHint, h * 0.052f);
        place(tapHint, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.RIGHT, 0, Math.round(h * 0.455f), edge, 0);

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

    // ---- the login steps ----

    /** Step 1: open the camera window. */
    private void scanId() {
        if (busy || updating || scanner != null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.CAMERA}, CAMERA_REQUEST);
            return;
        }
        hideCode();
        root.removeCallbacks(warmUp);
        if (warm == null) warmUp.run();
        if (warm == null) {
            Toast.makeText(this, "The scanner could not start. Try again in a minute.", Toast.LENGTH_LONG).show();
            cancelScan();
            return;
        }
        scanner = warm;
        warm = null;
        scannerWindow.animate().cancel();
        scannerWindow.setAlpha(0f);
        scannerWindow.setScaleX(0.94f);
        scannerWindow.setScaleY(0.94f);
        scannerWindow.setVisibility(View.VISIBLE);
        scannerWindow.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350)
                .setInterpolator(new DecelerateInterpolator(2f));
        scanner.open(new IdScanner.Listener() {
            @Override
            public void onScanned(String dn, String dob, String name) {
                closeScanner();
                showValues(dn, dob, name);
            }

            @Override
            public void onClosed() {
                cancelScan();
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request != CAMERA_REQUEST || results.length == 0) return;
        if (results[0] == PackageManager.PERMISSION_GRANTED) {
            scanId();
            return;
        }
        Toast.makeText(this, "Allow the camera to scan your ID.", Toast.LENGTH_LONG).show();
        if (!shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            // Android won't ask again, so open the app's settings page.
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    @Override
    public void onBackPressed() {
        if (scanner != null) {
            cancelScan();
        } else {
            super.onBackPressed();
        }
    }

    /** Drops the scanner that was loaded ahead of time. */
    private void coolDown() {
        root.removeCallbacks(warmUp);
        if (warm == null) return;
        scannerWindow.removeView(warm);
        warm.close();
        warm = null;
    }

    private void closeScanner() {
        final IdScanner old = scanner;
        scanner = null;
        if (old == null) return;
        scannerWindow.animate().cancel();
        scannerWindow.animate().alpha(0f).setDuration(300).withEndAction(new Runnable() {
            @Override
            public void run() {
                scannerWindow.setVisibility(View.INVISIBLE);
            }
        });
        // The window stays black while it fades; the camera goes off right away.
        scannerWindow.removeView(old);
        old.close();
        root.removeCallbacks(warmUp);
        root.postDelayed(warmUp, 1500);
    }

    /** Closed without a scan: put things back the way they were. */
    private void cancelScan() {
        closeScanner();
        if (!startWaitingUpdate() && code != null) reveal();
    }

    /** Step 2: fade the title out, then show the 3 values and the SHA-256 made from them while the loader runs. */
    private void showValues(String dn, String dob, String name) {
        busy = true;
        code = null;
        login = null;
        final String hash;
        final Bitmap made;
        try {
            hash = LoginCode.fromId(dn, dob, name);
            made = draw(LoginCode.qr(hash));
        } catch (Exception e) {
            busy = false;
            Toast.makeText(this, "That did not work. Scan your ID again.", Toast.LENGTH_LONG).show();
            startWaitingUpdate();
            return;
        }
        title.animate().alpha(0f).setDuration(OUT_MS).setStartDelay(0);
        String[] lines = {"DN: " + dn, "DOB: " + dob, "Full Name: " + name};
        for (int i = 0; i < values.length; i++) {
            values[i].animate().cancel();
            values[i].setText(lines[i]);
            values[i].setAlpha(0f);
            values[i].animate().alpha(1f).setDuration(VALUE_IN_MS).setStartDelay(OUT_MS + i * VALUE_GAP_MS);
        }
        hashText.animate().cancel();
        hashText.setAlpha(0f);
        hashText.setHash(hash);
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                convert(hash, made);
            }
        }, OUT_MS);
    }

    /** Step 3: the loader. To 50% the card information shows; from 50% to 100% the SHA-256 is made. */
    private void convert(final String hash, final Bitmap made) {
        loader.animate().cancel();
        loader.setProgress(0f);
        loader.setAlpha(1f);
        loading = ValueAnimator.ofFloat(0f, 1f);
        loading.setDuration(2 * HALF_MS);
        loading.setInterpolator(new LinearInterpolator());
        loading.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            private boolean switched, done;

            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                float at = (Float) a.getAnimatedValue();
                loader.setProgress(at);
                if (!switched && at >= 0.5f) {
                    switched = true;
                    fadeOutValues();
                    hashText.animate().alpha(1f).setDuration(VALUE_IN_MS).setStartDelay(OUT_MS);
                }
                if (switched) hashText.setProgress((at - 0.5f) * 2f);
                if (!done && a.getAnimatedFraction() >= 1f) {
                    done = true;
                    loader.post(new Runnable() {
                        @Override
                        public void run() {
                            code = made;
                            login = hash;
                            busy = false;
                            hideHash();
                            if (!startWaitingUpdate()) reveal();
                        }
                    });
                }
            }
        });
        loading.start();
    }

    /** Fades the 3 values out and forgets them. */
    private void fadeOutValues() {
        for (final TextView value : values) {
            value.animate().alpha(0f).setDuration(OUT_MS).setStartDelay(0).withEndAction(new Runnable() {
                @Override
                public void run() {
                    value.setText("");
                }
            });
        }
    }

    /** Fades the SHA-256 out, forgets it, and brings the title back. */
    private void hideHash() {
        hashText.animate().alpha(0f).setDuration(OUT_MS).setStartDelay(0).withEndAction(new Runnable() {
            @Override
            public void run() {
                hashText.setHash("");
            }
        });
        title.animate().alpha(1f).setDuration(FADE_MS).setStartDelay(OUT_MS);
    }

    /** Step 4: the loader is at 100%, so fade the QR code in, then the text that says to tap it. */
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
        tapHint.animate().cancel();
        tapHint.setAlpha(0f);
        tapHint.animate().alpha(1f).setDuration(FADE_MS).setStartDelay(FADE_MS);
        loader.animate().alpha(0f).setDuration(400);
    }

    /** Step 5: the QR code was tapped, so hand the login to sozin-x.com and close this window. */
    private void openWebsite() {
        if (login == null || busy || updating || scanner != null) return;
        Intent page = new Intent(Intent.ACTION_VIEW, Uri.parse(LOGIN_PAGE + login));
        page.addCategory(Intent.CATEGORY_BROWSABLE);
        page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(page);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No web browser was found on this device.", Toast.LENGTH_LONG).show();
            return;
        }
        finishAndRemoveTask();
    }

    /** Starts an update that was found during a scan. */
    private boolean startWaitingUpdate() {
        UpdateFeed.Info info = waiting;
        waiting = null;
        if (info == null || !visible) return false;
        startUpdate(info);
        return true;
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
                        } else if (busy || scanner != null) {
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
        tapHint.animate().cancel();
        tapHint.animate().alpha(0f).setDuration(250).setStartDelay(0);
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
