package com.murdhi.glasstv;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Glass TV launcher: a full-screen WebView that shows assets/index.html,
 * plus a small "Android" bridge so the page can list and open apps.
 */
public class MainActivity extends Activity {

    private WebView web;
    private final Map<String, String> iconCache = new HashMap<>();

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            iconCache.clear();
            js("window.onAppsChanged && window.onAppsChanged()");
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);

        WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0B1A20);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
        web.requestFocus();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(pkgReceiver, f);
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) { web.requestFocus(); js("window.onResumeTV && window.onResumeTV()"); }
    }

    @Override protected void onDestroy() {
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) {}
        super.onDestroy();
    }

    // Pressing HOME while we are already home: just tell the page.
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        js("window.onHomePressed && window.onHomePressed()");
    }

    // A launcher must never close on Back. The page decides what Back does.
    @Override public void onBackPressed() {
        js("window.onBack && window.onBack()");
    }

    // Some TV WebViews don't turn the remote's OK button into Enter. Do it ourselves.
    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_BUTTON_A) {
            KeyEvent enter = new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(),
                    KeyEvent.KEYCODE_ENTER, e.getRepeatCount(), e.getMetaState());
            return web.dispatchKeyEvent(enter);
        }
        if (k == KeyEvent.KEYCODE_MENU && e.getAction() == KeyEvent.ACTION_UP) {
            js("window.onMenu && window.onMenu()");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void js(final String code) {
        if (web == null) return;
        web.post(() -> web.evaluateJavascript(code, null));
    }

    private String drawableToBase64(Drawable d, int w, int h) {
        try {
            Bitmap bmp;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                bmp = Bitmap.createScaledBitmap(((BitmapDrawable) d).getBitmap(), w, h, true);
            } else {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, w, h);
                d.draw(c);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private void open(Intent i) {
        runOnUiThread(() -> {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                js("window.toast && window.toast('Could not open that')");
            }
        });
    }

    public class Bridge {

        /** JSON list of every app you can open: [{pkg,label,banner,icon,tv}] */
        @JavascriptInterface
        public String getApps() {
            PackageManager pm = getPackageManager();
            JSONArray arr = new JSONArray();
            Set<String> seen = new HashSet<>();
            String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
            for (String cat : cats) {
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(cat);
                List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                for (ResolveInfo r : list) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || seen.contains(pkg)) continue;
                    seen.add(pkg);
                    try {
                        JSONObject o = new JSONObject();
                        o.put("pkg", pkg);
                        o.put("label", r.loadLabel(pm).toString());
                        o.put("tv", cat.equals(Intent.CATEGORY_LEANBACK_LAUNCHER));
                        String bKey = pkg + "#b", iKey = pkg + "#i";
                        if (!iconCache.containsKey(bKey)) {
                            Drawable banner = r.activityInfo.loadBanner(pm);
                            if (banner == null) {
                                ApplicationInfo ai = r.activityInfo.applicationInfo;
                                banner = ai.loadBanner(pm);
                            }
                            iconCache.put(bKey, banner != null ? drawableToBase64(banner, 320, 180) : "");
                            iconCache.put(iKey, drawableToBase64(r.loadIcon(pm), 128, 128));
                        }
                        o.put("banner", iconCache.get(bKey));
                        o.put("icon", iconCache.get(iKey));
                        arr.put(o);
                    } catch (Exception ignored) {}
                }
            }
            return arr.toString();
        }

        @JavascriptInterface
        public void launch(String pkg) {
            PackageManager pm = getPackageManager();
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = pm.getLaunchIntentForPackage(pkg);
            if (i != null) open(i);
            else js("window.toast && window.toast('That app cannot be opened')");
        }

        @JavascriptInterface public void openTvSettings() { open(new Intent(Settings.ACTION_SETTINGS)); }
        @JavascriptInterface public void openWifiSettings() { open(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
        @JavascriptInterface public void openAppInfo(String pkg) {
            open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
        }
        @JavascriptInterface public void openUrl(String url) {
            open(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        }
        @JavascriptInterface public String deviceInfo() {
            return Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE;
        }
        @JavascriptInterface public void reload() {
            runOnUiThread(() -> web.reload());
        }
    }
}
