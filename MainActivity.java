package com.freestyle.brazilff;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicReference;

public class MainActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        w.setStatusBarColor(Color.parseColor("#33091A"));
        w.setNavigationBarColor(Color.parseColor("#090B0F"));

        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#090B0F"));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.addJavascriptInterface(new Bridge(), "Native");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("file".equals(u.getScheme())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) {}
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient());

        if (savedInstanceState != null) {
            web.restoreState(savedInstanceState);
        } else {
            web.loadUrl("file:///android_asset/index.html");
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }

    void syncService() {
        Intent i = new Intent(this, OverlayService.class);
        if (OverlayService.xh || OverlayService.info || OverlayService.heat || OverlayService.bubble
                || !"off".equals(OverlayService.mode) || OverlayService.CaptureService.recording) {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        } else {
            stopService(i);
        }
    }

    void saveShot() {
        try {
            Bitmap bm = Bitmap.createBitmap(Math.max(1, web.getWidth()), Math.max(1, web.getHeight()), Bitmap.Config.ARGB_8888);
            web.draw(new Canvas(bm));
            String name = "FreestyleBrazilFF_" + System.currentTimeMillis() + ".png";
            OutputStream os;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FreestyleBrazilFF");
                Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                os = getContentResolver().openOutputStream(u);
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                os = new FileOutputStream(new File(dir, name));
            }
            bm.compress(Bitmap.CompressFormat.PNG, 100, os);
            os.close();
            Toast.makeText(this, Build.VERSION.SDK_INT >= 29 ? "تم حفظ اللقطة في المعرض" : "تم حفظ اللقطة في مجلد التطبيق", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this, "تعذر حفظ اللقطة", Toast.LENGTH_SHORT).show();
        }
    }

    /** Functions the page can call as window.Native.xxx() */
    class Bridge {
        @JavascriptInterface
        public String info() {
            try {
                JSONObject o = new JSONObject();
                float[] b = OverlayService.battery(MainActivity.this);
                o.put("temp", (double) b[0]);
                o.put("level", (int) b[1]);
                o.put("charging", b[2] > 0);
                ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                o.put("ramTotal", mi.totalMem / 1048576L);
                o.put("ramAvail", mi.availMem / 1048576L);
                int rssi = -127;
                try {
                    WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    WifiInfo wi = wm.getConnectionInfo();
                    if (wi != null && wi.getNetworkId() != -1) rssi = wi.getRssi();
                } catch (Exception ignored) {}
                o.put("rssi", rssi);
                o.put("sdk", Build.VERSION.SDK_INT);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void vibrate(int ms) {
            try {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
                else v.vibrate(ms);
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public String setDnd(boolean on) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (!nm.isNotificationPolicyAccessGranted()) {
                runOnUiThread(() -> {
                    try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); } catch (Exception ignored) {}
                });
                return "perm";
            }
            nm.setInterruptionFilter(on ? NotificationManager.INTERRUPTION_FILTER_PRIORITY : NotificationManager.INTERRUPTION_FILTER_ALL);
            return "ok";
        }

        @JavascriptInterface
        public void keepOn(boolean on) {
            runOnUiThread(() -> {
                if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            });
        }

        @JavascriptInterface
        public String maxVolume() {
            try {
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI);
                return "ok";
            } catch (Exception e) {
                return "fail";
            }
        }

        @JavascriptInterface
        public String launchGame() {
            PackageManager pm = getPackageManager();
            String[] pkgs = {"com.dts.freefireth", "com.dts.freefiremax"};
            for (String p : pkgs) {
                final Intent i = pm.getLaunchIntentForPackage(p);
                if (i != null) {
                    runOnUiThread(() -> startActivity(i));
                    return "ok";
                }
            }
            return "missing";
        }

        @JavascriptInterface
        public void share(String text) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType("text/plain");
                    i.putExtra(Intent.EXTRA_TEXT, text);
                    startActivity(Intent.createChooser(i, "مشاركة"));
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public String screenshot() {
            runOnUiThread(() -> saveShot());
            return "started";
        }

        @JavascriptInterface
        public String overlay(String kind, boolean on, int dp) {
            if (on && !Settings.canDrawOverlays(MainActivity.this)) {
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) {}
                });
                return "perm";
            }
            if ("xh".equals(kind)) {
                OverlayService.xh = on;
                if (dp > 0) OverlayService.xhDp = dp;
            } else if ("info".equals(kind)) {
                OverlayService.info = on;
            }
            runOnUiThread(() -> syncService());
            return "ok";
        }

        /** "blocked" when ad servers do not resolve although normal sites do; "offline" or "ok" otherwise. */
        @JavascriptInterface
        public String adsBlocked() {
            final AtomicReference<String> res = new AtomicReference<>("ok");
            Thread t = new Thread(() -> {
                try {
                    InetAddress.getByName("www.google.com");
                } catch (Exception e) {
                    res.set("offline");
                    return;
                }
                String[] hosts = {"pagead2.googlesyndication.com", "googleads.g.doubleclick.net"};
                for (String h : hosts) {
                    try {
                        InetAddress a = InetAddress.getByName(h);
                        if (a.isAnyLocalAddress() || a.isLoopbackAddress()) {
                            res.set("blocked");
                            return;
                        }
                    } catch (java.net.UnknownHostException e) {
                        res.set("blocked");
                        return;
                    } catch (Exception ignored) {
                    }
                }
            });
            t.start();
            try { t.join(4000); } catch (InterruptedException ignored) {}
            return res.get();
        }

        @JavascriptInterface
        public String bubble(boolean on) {
            if (on && !Settings.canDrawOverlays(MainActivity.this)) {
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) {}
                });
                return "perm";
            }
            OverlayService.bubble = on;
            runOnUiThread(() -> syncService());
            return "ok";
        }

        /** m is "off", "ultra", "balanced" or "saver". These only prepare device settings. */
        @JavascriptInterface
        public String setMode(String m) {
            if (!"off".equals(m) && !Settings.canDrawOverlays(MainActivity.this)) {
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                    } catch (Exception ignored) {}
                });
                return "perm";
            }
            if ("off".equals(m) && OverlayService.inst == null) return "ok";
            final Intent i = new Intent(MainActivity.this, OverlayService.class);
            i.putExtra("mode", m);
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            });
            return "ok";
        }

        @JavascriptInterface
        public String overlayState() {
            try {
                JSONObject o = new JSONObject();
                o.put("xh", OverlayService.xh);
                o.put("info", OverlayService.info);
                o.put("heat", OverlayService.heat);
                o.put("bubble", OverlayService.bubble);
                o.put("mode", OverlayService.mode);
                o.put("rec", OverlayService.CaptureService.recording);
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                o.put("dnd", nm.isNotificationPolicyAccessGranted()
                        && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL);
                return o.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void heatAlert(boolean on) {
            OverlayService.heat = on;
            runOnUiThread(() -> syncService());
        }
    }
}
