package com.sozinx.login;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Reads version.json and downloads the new APK. No Android code in here, so it can be tested on a computer. */
final class UpdateFeed {
    private static final int MAX_INFO_BYTES = 64 * 1024;
    private static final long MAX_APK_BYTES = 200L * 1024 * 1024;

    interface Progress {
        void at(float fraction);
    }

    static final class Info {
        final int versionCode;
        final String url;
        final String sha256;
        final long size;

        Info(int versionCode, String url, String sha256, long size) {
            this.versionCode = versionCode;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
        }
    }

    private UpdateFeed() {}

    static Info read(String address) throws Exception {
        HttpURLConnection connection = open(address);
        try {
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_INFO_BYTES) throw new IOException("version.json is too big");
            }
            JSONObject json = new JSONObject(out.toString("UTF-8"));
            return new Info(json.getInt("versionCode"), json.getString("url"),
                    json.getString("sha256"), json.getLong("size"));
        } finally {
            connection.disconnect();
        }
    }

    /** Saves the APK only if it matches the size and SHA-256 in version.json. */
    static void download(Info info, File target, Progress progress) throws Exception {
        if (info.size <= 0 || info.size > MAX_APK_BYTES) throw new IOException("Bad update size");
        File part = new File(target.getPath() + ".part");
        HttpURLConnection connection = open(info.url);
        try {
            InputStream in = connection.getInputStream();
            OutputStream out = new FileOutputStream(part);
            try {
                byte[] buffer = new byte[16384];
                long total = 0;
                for (int n; (n = in.read(buffer)) > 0; ) {
                    total += n;
                    if (total > info.size) throw new IOException("Update is bigger than expected");
                    out.write(buffer, 0, n);
                    progress.at((float) total / info.size);
                }
            } finally {
                out.close();
            }
            if (!matches(part, info)) throw new IOException("Update does not match version.json");
            target.delete();
            if (!part.renameTo(target)) throw new IOException("Could not save the update");
        } finally {
            connection.disconnect();
            part.delete();
        }
    }

    static boolean matches(File file, Info info) throws Exception {
        if (!file.isFile() || file.length() != info.size) return false;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        } finally {
            in.close();
        }
        return DeviceCode.hex(digest.digest()).equalsIgnoreCase(info.sha256);
    }

    private static HttpURLConnection open(String address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        int code = connection.getResponseCode();
        if (code != 200) {
            connection.disconnect();
            throw new IOException("Server answered " + code);
        }
        return connection;
    }
}
