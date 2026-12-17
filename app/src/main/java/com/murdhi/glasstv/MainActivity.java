package com.murdhi.glasstv;

import android.Manifest;
import android.app.Activity;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Glass TV launcher: a full-screen WebView that shows assets/index.html,
 * plus a small "Android" bridge so the page can list and open apps.
 */
public class MainActivity extends Activity {

    private WebView web;
    // ---- Jarvis on the TV: ears, voice, player
    private SpeechRecognizer recognizer;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private MediaPlayer player;
    private AudioManager audio;
    private final Map<String, String> iconCache = new HashMap<>();
    private volatile String lastError = "";
    private volatile int lastTv = -1, lastPhone = -1;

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
        // lay the page out at 1920x1080 and scale it to the TV, whatever the TV's pixel density is
        s.setUseWideViewPort(false);
        s.setLoadWithOverviewMode(false);

        s.setTextZoom(100);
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

        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        TextToSpeech.OnInitListener init = st -> {
            ttsReady = st == TextToSpeech.SUCCESS;
            if (ttsReady) tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { js("window.onSpeakDone && onSpeakDone()"); }
                @Override public void onError(String id) { js("window.onSpeakDone && onSpeakDone()"); }
            });
        };
        tts = new TextToSpeech(this, init, "com.google.android.tts");

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgReceiver, f, Context.RECEIVER_EXPORTED);
        else registerReceiver(pkgReceiver, f);
    }

    @Override public void onWindowFocusChanged(boolean has) {
        super.onWindowFocusChanged(has);
        if (has && web != null) { web.requestFocus(); js("window.onResumeTV && window.onResumeTV()"); }
    }

    @Override protected void onResume() {
        super.onResume();
        if (web != null) { web.requestFocus(); js("window.onResumeTV && window.onResumeTV()"); }
    }

    @Override protected void onPause() {
        super.onPause();
        stopListening();
        js("window.onPauseTV && window.onPauseTV()");
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        js("window.onMicPermission && onMicPermission(" + ok + ")");
    }

    private static String q(String s) { return JSONObject.quote(s == null ? "" : s); }

    // ---- Jarvis remote: poll the PC for TV commands, even while another app is on screen
    private volatile String remoteBase = "", remotePin = "";
    private Thread remoteThread;

    private void startRemote() {
        if (remoteThread != null || remoteBase.isEmpty() || remotePin.isEmpty()) return;
        remoteThread = new Thread(() -> {
            while (true) {
                try {
                    java.net.HttpURLConnection h = (java.net.HttpURLConnection) new java.net.URL(remoteBase + "/tv/next").openConnection();
                    h.setConnectTimeout(3000);
                    h.setReadTimeout(4000);
                    h.setRequestProperty("X-Pin", remotePin);
                    if (h.getResponseCode() == 200) {
                        StringBuilder b = new StringBuilder();
                        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(h.getInputStream(), "UTF-8"))) {
                            String l; while ((l = r.readLine()) != null) b.append(l);
                        }
                        org.json.JSONArray cmds = new org.json.JSONObject(b.toString()).optJSONArray("commands");
                        for (int i = 0; cmds != null && i < cmds.length(); i++) runRemote(cmds.getJSONObject(i));
                    }
                    h.disconnect();
                } catch (Exception ignored) {}
                try { Thread.sleep(2500); } catch (InterruptedException e) { return; }
            }
        }, "jarvis-tv-remote");
        remoteThread.setDaemon(true);
        remoteThread.start();
    }

    private void runRemote(org.json.JSONObject c) {
        String a = c.optString("action"), v = c.optString("value");
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        try {
            switch (a) {
                case "volume_up": for (int i = 0; i < 3; i++) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); break;
                case "volume_down": for (int i = 0; i < 3; i++) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); break;
                case "mute": am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); break;
                case "play_pause": mediaKey(am, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); break;
                case "youtube_search": {
                    Intent i = new Intent(Intent.ACTION_SEARCH).setPackage("com.google.android.youtube.tv").putExtra("query", v)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(i); }
                    catch (Exception e) {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query="
                                + Uri.encode(v))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    break;
                }
                case "open_app": {
                    String pkg = findPackage(v);
                    if (pkg != null) {
                        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                        if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
                        if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                    break;
                }
                case "banner": {   // "Dad is home 👋": shows over any app (YouTube etc.)
                    final String msg = v;
                    runOnUiThread(() -> {
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
                        if (web != null) web.evaluateJavascript("window.onTvCommand&&onTvCommand(" +
                                org.json.JSONObject.quote(c.toString()) + ")", null);
                    });
                    break;
                }
                default:   // home, back: bring Glass TV forward and let the page handle it
                    startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
                    js("window.onTvCommand && onTvCommand(" + org.json.JSONObject.quote(c.toString()) + ")");
            }
        } catch (Exception ignored) {}
    }

    private String findPackage(String name) {
        String q = name.toLowerCase(Locale.ROOT).trim();
        if (q.isEmpty()) return null;
        android.content.pm.PackageManager pm = getPackageManager();
        String best = null;
        int bestScore = 0;
        for (String cat : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (android.content.pm.ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                String label = String.valueOf(r.loadLabel(pm)).toLowerCase(Locale.ROOT);
                int score = label.equals(q) ? 3 : label.startsWith(q) ? 2 : (label.contains(q) || q.contains(label)) ? 1 : 0;
                if (score > bestScore) { bestScore = score; best = r.activityInfo.packageName; }
            }
        }
        return best;
    }

    private static void mediaKey(AudioManager am, int code) {
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code));
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code));
    }

    private boolean recFallback = false;
    private String lastLang = "en-US";
    private volatile boolean recording = false;

    /** Records until you stop talking, then the Jarvis bridge (Groq Whisper) turns it into text. */
    private void recordToJarvis(final String lang) {
        if (recording) return;
        recording = true;
        new Thread(() -> {
            final int sr = 16000;
            android.media.AudioRecord ar = null;
            ByteArrayOutputStream pcm = new ByteArrayOutputStream();
            try {
                int min = android.media.AudioRecord.getMinBufferSize(sr, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT);
                ar = new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                        android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, Math.max(min, sr));
                ar.startRecording();
                js("window.onSpeechReady && onSpeechReady()");
                short[] buf = new short[320];
                double noise = 300; int heardMs = 0, quietMs = 0, total = 0;
                while (recording && total < 12000) {
                    int n = ar.read(buf, 0, buf.length);
                    if (n <= 0) continue;
                    double sum = 0;
                    byte[] b = new byte[n * 2];
                    for (int i = 0; i < n; i++) { sum += (double) buf[i] * buf[i]; b[2*i] = (byte) buf[i]; b[2*i+1] = (byte) (buf[i] >> 8); }
                    pcm.write(b, 0, b.length);
                    double rms = Math.sqrt(sum / n);
                    total += 20;
                    js("window.onLevel && onLevel(" + Math.min(10, rms / 300) + ")");
                    if (total < 300) { noise = Math.max(noise, rms); continue; }
                    if (rms > Math.max(noise * 2.5, 500)) { heardMs += 20; quietMs = 0; } else quietMs += 20;
                    if (heardMs > 300 && quietMs > 1200) break;
                    if (heardMs == 0 && total > 6000) break;
                }
            } catch (Exception e) {
                js("window.onSpeechError && onSpeechError('no-mic')");
                recording = false; return;
            } finally { if (ar != null) try { ar.stop(); ar.release(); } catch (Exception ignored) {} }
            recording = false;
            byte[] data = pcm.toByteArray();
            ByteArrayOutputStream wav = new ByteArrayOutputStream();
            try {
                java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                h.put("RIFF".getBytes()).putInt(36 + data.length).put("WAVEfmt ".getBytes()).putInt(16).putShort((short) 1).putShort((short) 1)
                 .putInt(sr).putInt(sr * 2).putShort((short) 2).putShort((short) 16).put("data".getBytes()).putInt(data.length);
                wav.write(h.array()); wav.write(data);
                JSONObject body = new JSONObject().put("audio", Base64.encodeToString(wav.toByteArray(), Base64.NO_WRAP))
                        .put("lang", lang).put("session", "glasstv").put("only_text", true);
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(remoteBase + "/hear").openConnection();
                c.setRequestMethod("POST"); c.setDoOutput(true); c.setConnectTimeout(5000); c.setReadTimeout(30000);
                c.setRequestProperty("Content-Type", "application/json"); c.setRequestProperty("X-Pin", remotePin);
                c.getOutputStream().write(body.toString().getBytes("UTF-8"));
                java.io.InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] tmp = new byte[4096]; int k;
                while ((k = in.read(tmp)) > 0) out.write(tmp, 0, k);
                String heard = new JSONObject(out.toString("UTF-8")).optString("heard", "");
                if (heard.isEmpty()) js("window.onSpeechError && onSpeechError('no-match')");
                else js("window.onSpeechResult && onSpeechResult(" + q(heard) + ")");
            } catch (Exception e) {
                js("window.onSpeechError && onSpeechError('network')");
            }
        }).start();
    }

    private void stopListening() {
        recording = false;
        if (recognizer != null) try { recognizer.cancel(); } catch (Exception ignored) {}
    }

    private void startListening(String lang) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
            js("window.onSpeechError && onSpeechError('no-permission')");
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this) || recFallback || !remoteBase.isEmpty()) {
            if (!remoteBase.isEmpty()) { recordToJarvis(lang); return; }
            js("window.onSpeechError && onSpeechError('no-recognizer')");
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle p) { js("window.onSpeechReady && onSpeechReady()"); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float db) { js("window.onLevel && onLevel(" + db + ")"); }
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int e) {
                    String n = e == SpeechRecognizer.ERROR_NO_MATCH ? "no-match" : e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? "silence"
                            : (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) ? "network"
                            : e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ? "busy" : e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ? "no-permission"
                            : e == SpeechRecognizer.ERROR_CLIENT ? "client" : "error-" + e;
                    if ((n.equals("client") || n.equals("network") || n.startsWith("error-")) && !remoteBase.isEmpty()) {
                        recFallback = true; recordToJarvis(lastLang); return;   // TV's recognizer is broken: use Jarvis
                    }
                    js("window.onSpeechError && onSpeechError(" + q(n) + ")");
                }
                @Override public void onResults(Bundle r) {
                    ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    js("window.onSpeechResult && onSpeechResult(" + q(l != null && !l.isEmpty() ? l.get(0) : "") + ")");
                }
                @Override public void onPartialResults(Bundle r) {
                    ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (l != null && !l.isEmpty()) js("window.onSpeechPartial && onSpeechPartial(" + q(l.get(0)) + ")");
                }
                @Override public void onEvent(int t, Bundle p) {}
            });
        }
        lastLang = lang;
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1400);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        try { recognizer.cancel(); recognizer.startListening(i); }
        catch (Exception e) { js("window.onSpeechError && onSpeechError('start-failed')"); }
    }

    private Voice pickVoice(String lang) {
        if (tts == null || tts.getVoices() == null) return null;
        boolean ar = lang.startsWith("ar");
        String[] prefs = ar ? new String[]{"ar-xa-x-ard", "ar-xa-x-arc", "ar"} : new String[]{"en-gb-x-rjs", "en-gb-x-gbd", "en-gb-x-gbb", "en-gb"};
        Voice best = null; int bestScore = -1;
        for (Voice v : tts.getVoices()) {
            String n = v.getName().toLowerCase(Locale.ROOT), loc = v.getLocale().toLanguageTag().toLowerCase(Locale.ROOT);
            if (ar ? !loc.startsWith("ar") : !loc.startsWith("en")) continue;
            if (v.getFeatures() != null && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
            int score = 0;
            for (int k = 0; k < prefs.length; k++) if (n.startsWith(prefs[k]) || loc.startsWith(prefs[k])) { score = 100 - k * 10; break; }
            if (n.contains("network")) score += 3;
            if (score > bestScore) { bestScore = score; best = v; }
        }
        return best;
    }

    private void stopPlayer() {
        if (player != null) { try { player.stop(); } catch (Exception ignored) {} try { player.release(); } catch (Exception ignored) {} player = null; }
    }

    private void playUrl(String url) {
        stopPlayer();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(url);
            mp.setOnPreparedListener(MediaPlayer::start);
            mp.setOnCompletionListener(m -> { stopPlayer(); js("window.onSpeakDone && onSpeakDone()"); });
            mp.setOnErrorListener((m, w, e) -> { stopPlayer(); js("window.onPlayError && onPlayError()"); return true; });
            player = mp;
            mp.prepareAsync();
        } catch (Exception e) { stopPlayer(); js("window.onPlayError && onPlayError()"); }
    }

    @Override protected void onDestroy() {
        stopPlayer();
        if (recognizer != null) recognizer.destroy();
        if (tts != null) tts.shutdown();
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
        if (web != null && !web.hasFocus()) web.requestFocus();   // keys must always reach Glass TV
        if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_BUTTON_A) {
            KeyEvent enter = new KeyEvent(e.getDownTime(), e.getEventTime(), e.getAction(),
                    KeyEvent.KEYCODE_ENTER, e.getRepeatCount(), e.getMetaState());
            return web.dispatchKeyEvent(enter);
        }
        if ((k == KeyEvent.KEYCODE_SEARCH || k == KeyEvent.KEYCODE_VOICE_ASSIST || k == KeyEvent.KEYCODE_ASSIST
                || k == KeyEvent.KEYCODE_PROG_RED) ) {
            if (e.getAction() == KeyEvent.ACTION_UP) js("window.onJarvisKey && window.onJarvisKey()");
            return true;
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
            bmp.compress(Bitmap.CompressFormat.WEBP, 90, out);
            return "data:image/webp;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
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

        /** Light JSON list of every app you can open: [{pkg,label,tv}] (pictures come from getIcon) */
        @JavascriptInterface
        public String getApps() {
            JSONArray arr = new JSONArray();
            try {
                PackageManager pm = getPackageManager();
                Set<String> seen = new HashSet<>();
                String[] cats = {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER};
                for (String cat : cats) {
                    Intent q = new Intent(Intent.ACTION_MAIN).addCategory(cat);
                    List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                    if (cat.equals(Intent.CATEGORY_LEANBACK_LAUNCHER)) lastTv = list.size(); else lastPhone = list.size();
                    for (ResolveInfo r : list) {
                        String pkg = r.activityInfo.packageName;
                        if (pkg.equals(getPackageName()) || seen.contains(pkg)) continue;
                        seen.add(pkg);
                        JSONObject o = new JSONObject();
                        o.put("pkg", pkg);
                        o.put("label", String.valueOf(r.loadLabel(pm)));
                        o.put("tv", cat.equals(Intent.CATEGORY_LEANBACK_LAUNCHER));
                        arr.put(o);
                    }
                }
                lastError = "";
            } catch (Throwable t) {
                lastError = t.toString();
            }
            return arr.toString();
        }

        /** One app's picture as a data: URL. Banner (wide TV picture) if it has one, else its icon. */
        @JavascriptInterface
        public String getIcon(String pkg) {
            if (iconCache.containsKey(pkg)) return iconCache.get(pkg);
            String out = "";
            try {
                PackageManager pm = getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                Drawable banner = null;
                Intent li = pm.getLeanbackLaunchIntentForPackage(pkg);
                if (li != null) {
                    try { banner = pm.getActivityBanner(li); } catch (Throwable ignored) {}
                }
                if (banner == null) banner = ai.loadBanner(pm);
                if (banner != null) out = "B" + drawableToBase64(banner, 320, 180);
                else out = "I" + drawableToBase64(pm.getApplicationIcon(ai), 128, 128);
            } catch (Throwable t) {
                out = "";
            }
            iconCache.put(pkg, out);
            return out;
        }

        @JavascriptInterface
        public String diag() {
            return "Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + "), TV apps found: "
                    + lastTv + ", other apps: " + lastPhone + (lastError.isEmpty() ? "" : ", error: " + lastError);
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
        @JavascriptInterface public void openHomeSettings() {
            String[] acts = {Settings.ACTION_HOME_SETTINGS, "android.settings.MANAGE_DEFAULT_APPS_SETTINGS", Settings.ACTION_SETTINGS};
            for (String a : acts) {
                try { startActivity(new Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return; } catch (Exception ignored) {}
            }
        }
        @JavascriptInterface public void saveState(String json) {
            getSharedPreferences("glasstv", MODE_PRIVATE).edit().putString("state", json).apply();
        }
        @JavascriptInterface public String loadState() {
            return getSharedPreferences("glasstv", MODE_PRIVATE).getString("state", "");
        }
        @JavascriptInterface public void setJarvis(String base, String pin) {
            remoteBase = base == null ? "" : base.replaceAll("/$", "");
            remotePin = pin == null ? "" : pin;
            startRemote();
        }
        /** Jarvis remote control: volume and media keys. */
        @JavascriptInterface public void tvKey(String action) {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            switch (action) {
                case "volume_up": for (int i = 0; i < 3; i++) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI); break;
                case "volume_down": for (int i = 0; i < 3; i++) am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI); break;
                case "mute": am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI); break;
                case "play_pause": mediaKey(am, android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); break;
                default: break;
            }
        }
        @JavascriptInterface public String deviceInfo() {
            return Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE;
        }
        // ---- Jarvis
        @JavascriptInterface public void listen(String lang) { runOnUiThread(() -> startListening(lang)); }
        @JavascriptInterface public void stopListen() { runOnUiThread(MainActivity.this::stopListening); }
        @JavascriptInterface public boolean speak(String text, String lang) {
            if (!ttsReady) return false;
            Voice v = pickVoice(lang);
            if (v != null) tts.setVoice(v); else tts.setLanguage(lang.startsWith("ar") ? new Locale("ar") : Locale.UK);
            tts.setPitch(lang.startsWith("ar") ? 0.95f : 0.92f);
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "j" + System.currentTimeMillis());
            return true;
        }
        @JavascriptInterface public void stopSpeaking() { if (tts != null) tts.stop(); runOnUiThread(MainActivity.this::stopPlayer); }
        @JavascriptInterface public void play(String url) { runOnUiThread(() -> playUrl(url)); }
        @JavascriptInterface public boolean hasMic() { return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }
        @JavascriptInterface public void askMic() { runOnUiThread(() -> requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7)); }
        @JavascriptInterface public void quietBeeps(boolean on) {
            runOnUiThread(() -> {
                try {
                    int dir = on ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE;
                    audio.adjustStreamVolume(AudioManager.STREAM_NOTIFICATION, dir, 0);
                    audio.adjustStreamVolume(AudioManager.STREAM_SYSTEM, dir, 0);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface public void reload() {
            runOnUiThread(() -> web.reload());
        }
    }
}
