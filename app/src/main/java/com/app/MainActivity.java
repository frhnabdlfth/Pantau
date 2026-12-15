package com.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {

    private static final String LOCAL_URL = "file:///android_asset/pantau.html";
    private static final int REQ_POST_NOTIFICATIONS = 2001;

    private WebView webView;
    private WebBridge bridge;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings s = webView.getSettings();

        // JavaScript hanya digunakan untuk konten lokal.
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);

        // Asset di file:///android_asset tidak butuh akses file umum.
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setSupportMultipleWindows(false);
        s.setMediaPlaybackRequiresUserGesture(true);

        bridge = new WebBridge(this, webView);

        // Hanya satu nama bridge (sebelumnya didaftarkan 3 nama).
        webView.addJavascriptInterface(bridge, "PantauBridge");

        webView.setWebViewClient(new WebViewClient() {

            // Blokir semua navigasi selain ke halaman lokal, supaya halaman luar
            // tidak pernah bisa memanggil PantauBridge.
            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view,
                    WebResourceRequest request
            ) {
                return !isLocalUrl(request.getUrl().toString());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(
                    WebView view,
                    String url
            ) {
                return !isLocalUrl(url);
            }
        });

        webView.loadUrl(LOCAL_URL);

        requestNotificationPermission();
    }

    private static boolean isLocalUrl(String url) {
        return url != null && url.startsWith("file:///android_asset/");
    }

    // Android 13+: tanpa izin ini notifikasi foreground service tidak tampil.
    private void requestNotificationPermission() {

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }

        if (ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED) {
            return;
        }

        ActivityCompat.requestPermissions(
            this,
            new String[]{Manifest.permission.POST_NOTIFICATIONS},
            REQ_POST_NOTIFICATIONS
        );
    }

    @Override
    protected void onDestroy() {

        if (webView != null) {
            webView.removeJavascriptInterface("PantauBridge");

            webView.destroy();
        }

        super.onDestroy();
    }
}
