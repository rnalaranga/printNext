package com.rr.secureprint.ricoh;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * Full-screen Kiosk WebView for Ricoh Smart Operation Panel (IM 2004 / MP 2004 / IM C2000).
 * Exposes window.RicohBridge to printNext's ewb-app.js so Copy/Scan launches native Ricoh apps
 * and automatically returns to the printNext Kiosk after inactivity.
 */
public class MainActivity extends Activity {

    private static final String PREFS_NAME = "printnext_ricoh_prefs";
    private static final String KEY_SERVER_URL = "server_url";
    private static final String KEY_PRINTER_CODE = "printer_code";
    private static final String DEFAULT_SERVER_URL = "http://192.168.1.100:8080";
    private static final long WALKUP_RETURN_DELAY_MS = 90_000L;

    // Candidate Ricoh Smart Operation Panel package names across SOP Gen 2 / 2.5 / 3
    private static final String[] RICOH_COPY_PACKAGES = {
            "jp.co.ricoh.isg.app.copy",
            "jp.co.ricoh.app.copy",
            "jp.co.ricoh.isg.copy",
            "com.ricoh.sop.copy"
    };
    private static final String[] RICOH_SCAN_PACKAGES = {
            "jp.co.ricoh.isg.app.scanner",
            "jp.co.ricoh.isg.app.scan",
            "jp.co.ricoh.app.scanner",
            "com.ricoh.sop.scanner"
    };

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int configTapCount = 0;
    private long lastConfigTapMs = 0L;

    private final Runnable returnToKioskRunnable = new Runnable() {
        @Override
        public void run() {
            bringKioskToFront();
        }
    };

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        enableImmersiveMode();

        FrameLayout root = new FrameLayout(this);
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Toast.makeText(MainActivity.this, "Cannot reach printNext server: " + description, Toast.LENGTH_SHORT).show();
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new RicohBridge(), "RicohBridge");

        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // Hidden 5-tap admin trigger in top-left corner to change Server URL / Printer Code
        View adminHotspot = new View(this);
        FrameLayout.LayoutParams hotspotParams = new FrameLayout.LayoutParams(80, 80, Gravity.TOP | Gravity.START);
        adminHotspot.setOnClickListener(v -> handleAdminHotspotTap());
        root.addView(adminHotspot, hotspotParams);

        setContentView(root);

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!prefs.contains(KEY_SERVER_URL)) {
            showConfigDialog();
        } else {
            loadKioskUrl();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        enableImmersiveMode();
        mainHandler.removeCallbacks(returnToKioskRunnable);
    }

    @Override
    public void onBackPressed() {
        // Disabled in Kiosk mode so walk-up users cannot exit to Android launcher
    }

    private void enableImmersiveMode() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        );
    }

    private void handleAdminHotspotTap() {
        long now = System.currentTimeMillis();
        if (now - lastConfigTapMs > 2000L) {
            configTapCount = 0;
        }
        lastConfigTapMs = now;
        configTapCount++;
        if (configTapCount >= 5) {
            configTapCount = 0;
            showConfigDialog();
        }
    }

    private void showConfigDialog() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String currentUrl = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL);
        String currentCode = prefs.getString(KEY_PRINTER_CODE, "");

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(36, 24, 36, 12);

        final EditText urlInput = new EditText(this);
        urlInput.setHint("Server URL (e.g. http://192.168.1.100:8080)");
        urlInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setText(currentUrl);
        layout.addView(urlInput);

        final EditText codeInput = new EditText(this);
        codeInput.setHint("Printer Code (optional, e.g. PCT0005)");
        codeInput.setText(currentCode);
        layout.addView(codeInput);

        new AlertDialog.Builder(this)
                .setTitle("printNext Ricoh SOP Setup")
                .setView(layout)
                .setCancelable(false)
                .setPositiveButton("Save & Connect", (dialog, which) -> {
                    String url = urlInput.getText().toString().trim();
                    if (url.isEmpty()) url = DEFAULT_SERVER_URL;
                    if (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                    String code = codeInput.getText().toString().trim().toUpperCase();

                    prefs.edit()
                            .putString(KEY_SERVER_URL, url)
                            .putString(KEY_PRINTER_CODE, code)
                            .apply();
                    loadKioskUrl();
                })
                .setNegativeButton("Reload", (dialog, which) -> loadKioskUrl())
                .show();
    }

    private void loadKioskUrl() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String baseUrl = prefs.getString(KEY_SERVER_URL, DEFAULT_SERVER_URL);
        String code = prefs.getString(KEY_PRINTER_CODE, "");
        String fullUrl = code.isEmpty() ? (baseUrl + "/") : (baseUrl + "/?printer=" + code);
        webView.loadUrl(fullUrl);
    }

    private void bringKioskToFront() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(intent);
        if (webView != null) {
            webView.post(() -> webView.evaluateJavascript("if (window.logoutStation) window.logoutStation();", null));
        }
    }

    private boolean launchFirstAvailablePackage(String[] candidates) {
        PackageManager pm = getPackageManager();
        for (String pkg : candidates) {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
                return true;
            }
        }
        return false;
    }

    public class RicohBridge {

        @JavascriptInterface
        public String getDeviceInfo() {
            return "RICOH_SOP";
        }

        @JavascriptInterface
        public void openNativeApp(final String mode) {
            mainHandler.post(() -> {
                String m = mode != null ? mode.trim().toUpperCase() : "COPY";
                boolean launched = "SCAN".equals(m)
                        ? launchFirstAvailablePackage(RICOH_SCAN_PACKAGES)
                        : launchFirstAvailablePackage(RICOH_COPY_PACKAGES);

                if (!launched) {
                    Toast.makeText(MainActivity.this, "Native Ricoh " + m + " app package not found on panel.", Toast.LENGTH_SHORT).show();
                    return;
                }

                // Auto-return to printNext Kiosk after inactivity
                mainHandler.removeCallbacks(returnToKioskRunnable);
                mainHandler.postDelayed(returnToKioskRunnable, WALKUP_RETURN_DELAY_MS);
            });
        }

        @JavascriptInterface
        public void lockPanel() {
            mainHandler.post(() -> {
                mainHandler.removeCallbacks(returnToKioskRunnable);
                bringKioskToFront();
            });
        }
    }
}
