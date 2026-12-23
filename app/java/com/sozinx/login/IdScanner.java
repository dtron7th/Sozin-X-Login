package com.sozinx.login;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * The small camera window. It runs the PDF417 scanner from sozin-x.com out of the app's own files
 * (assets/scanner). Every request is answered from those files, so the page can't reach the internet.
 */
final class IdScanner extends WebView {
    interface Listener {
        void onScanned(String dn, String dob, String name);

        void onClosed();
    }

    // An address reserved by Android for pages inside apps. Cameras only work on https pages.
    private static final String HOME = "https://appassets.androidplatform.net";

    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;
    private boolean loaded;
    private boolean wanted;
    private boolean closed;

    /** Loads the scanner. The camera stays off until open() is called. */
    IdScanner(Context context) {
        super(context);
        setBackgroundColor(Color.BLACK);
        setOverScrollMode(OVER_SCROLL_NEVER);
        setVerticalScrollBarEnabled(false);
        setHorizontalScrollBarEnabled(false);
        WebSettings settings = getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setTextZoom(100);
        addJavascriptInterface(new Bridge(), "SozinApp");
        setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return serve(request.getUrl().toString());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return true;
            }
        });
        setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                for (String wanted : request.getResources()) {
                    if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(wanted)) {
                        request.grant(new String[] {wanted});
                        return;
                    }
                }
                request.deny();
            }
        });
        loadUrl(HOME + "/scanner/scanner.html");
    }

    /** Turns the camera on and starts scanning. */
    void open(Listener target) {
        listener = target;
        wanted = true;
        startIfReady();
    }

    private void startIfReady() {
        if (loaded && wanted && !closed) evaluateJavascript("window.SozinScan()", null);
    }

    /** Turns the camera off. */
    void close() {
        closed = true;
        listener = null;
        stopLoading();
        destroy();
    }

    private WebResourceResponse serve(String url) {
        if (url.startsWith(HOME + "/")) {
            String path = url.substring(HOME.length() + 1);
            String type = path.endsWith(".html") ? "text/html"
                    : path.endsWith(".js") ? "application/javascript"
                    : path.endsWith(".ttf") ? "font/ttf" : null;
            if (type != null) {
                try {
                    InputStream file = getContext().getAssets().open(path);
                    return new WebResourceResponse(type, "utf-8", file);
                } catch (IOException ignored) {
                    // Not one of the app's files.
                }
            }
        }
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }

    private final class Bridge {
        @JavascriptInterface
        public void loaded() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    loaded = true;
                    startIfReady();
                }
            });
        }

        @JavascriptInterface
        public void scanned(final String dn, final String dob, final String name) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (listener != null) listener.onScanned(dn, dob, name);
                }
            });
        }

        @JavascriptInterface
        public void closed() {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (listener != null) listener.onClosed();
                }
            });
        }
    }
}
