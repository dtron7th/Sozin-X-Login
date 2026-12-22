package com.sozinx.login;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Hands a downloaded update to Android. Android itself refuses it unless it has the same signing key. */
public final class Installer extends BroadcastReceiver {
    private static final String PREFS = "update";
    private static final String ASK = "needs_tap";

    /** Android 12 and newer let an app update itself with no prompt. */
    static boolean canBeSilent(Context context) {
        return Build.VERSION.SDK_INT >= 31
                && !context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ASK, false);
    }

    /** Whether the user has allowed this app to install updates. Android asks for this once. */
    static boolean isAllowed(Context context) {
        if (Build.VERSION.SDK_INT < 26) return true;
        try {
            return (Boolean) PackageManager.class.getMethod("canRequestPackageInstalls")
                    .invoke(context.getPackageManager());
        } catch (Exception e) {
            return false;
        }
    }

    static Intent permissionScreen(Context context) {
        return new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES",
                Uri.parse("package:" + context.getPackageName()));
    }

    static void install(Context context, File apk) throws IOException {
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        params.setSize(apk.length());
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                // USER_ACTION_NOT_REQUIRED = 2
                PackageInstaller.SessionParams.class.getMethod("setRequireUserAction", int.class).invoke(params, 2);
            } catch (Exception ignored) {
                // Android will show its install prompt instead.
            }
        }
        int id = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(id);
        boolean committed = false;
        try {
            InputStream in = new FileInputStream(apk);
            try {
                OutputStream out = session.openWrite("update.apk", 0, apk.length());
                try {
                    byte[] buffer = new byte[65536];
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                    session.fsync(out);
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) flags |= 0x02000000; // FLAG_MUTABLE: Android adds the result
            PendingIntent result = PendingIntent.getBroadcast(context, id,
                    new Intent(context, Installer.class), flags);
            session.commit(result.getIntentSender());
            committed = true;
        } finally {
            if (!committed) session.abandon();
            session.close();
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) return;
        // This device wants a tap, so from now on install while the window is open.
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ASK, true).apply();
        Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
        if (confirm == null) return;
        try {
            context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException ignored) {
            // Not allowed from the background: the next launch asks instead.
        }
    }
}
