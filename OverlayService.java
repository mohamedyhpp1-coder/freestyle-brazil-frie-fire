package com.freestyle.brazilff;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.AudioManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.media.MediaScannerConnection;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Side handle (Game Turbo style) kept alive as a foreground service.
 * Panel: screenshot, screen recording, three setting presets and the floating tools.
 */
public class OverlayService extends Service {
    static boolean xh = false, info = false, heat = false, bubble = false;
    static int xhDp = 30;
    /** "off", "ultra", "balanced" or "saver" */
    static String mode = "off";
    static boolean handleRight = false;
    static int handleY = 0;
    static OverlayService inst;

    private static final int RED = 0xFFE11D48, GREEN = 0xFF2BF08A, AMBER = 0xFFF5A524, SAVER = 0xFF22C55E;

    private WindowManager wm;
    private Handler h;
    private View xhView, keepView, dimView;
    private TextView infoView;
    private HandleView bubbleView;
    private ScrollView panel;
    private TextView statusTv, recTv;
    private WindowManager.LayoutParams bubbleLp;
    private WindowManager.LayoutParams infoLp;
    private long start;
    private long lastAlert = 0;
    private long lastOutside = 0;
    private boolean dragging = false;
    private boolean dndByMode = false, heatByMode = false;
    private int hw, hh;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            update();
            h.postDelayed(this, 1000);
        }
    };

    /** returns {temperature C, level %, charging 0/1} */
    static float[] battery(Context c) {
        Intent i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) return new float[]{0f, 0f, 0f};
        int t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
        int lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0);
        int sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
        boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
        return new float[]{t / 10f, sc > 0 ? lv * 100f / sc : lv, ch ? 1f : 0f};
    }

    /** Hide (or show again) the handle and the dim layer so they do not appear in a screenshot. */
    static void hideUi(final boolean hide) {
        final OverlayService s = inst;
        if (s == null) return;
        s.h.post(new Runnable() {
            @Override
            public void run() {
                int v = hide ? View.INVISIBLE : View.VISIBLE;
                if (s.bubbleView != null) s.bubbleView.setVisibility(v);
                if (s.dimView != null) s.dimView.setVisibility(v);
            }
        });
    }

    /** Redraw the handle and the status line after recording starts or stops. */
    static void refreshUi() {
        final OverlayService s = inst;
        if (s == null) return;
        s.h.post(new Runnable() {
            @Override
            public void run() {
                if (s.bubbleView != null) s.bubbleView.invalidate();
                s.update();
                s.maybeStop();
            }
        });
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        h = new Handler(Looper.getMainLooper());
        start = SystemClock.elapsedRealtime();
        hw = dp(20);
        hh = dp(64);
        startFg();
        h.post(tick);
    }

    private void startFg() {
        String ch = "overlay";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(ch, "Freestyle Brazil FF", NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(c);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        b.setContentTitle("Freestyle Brazil FF")
                .setContentText("الأدوات العائمة شغالة")
                .setSmallIcon(android.R.drawable.ic_menu_info_details);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        apply();
        if (intent != null) {
            String m = intent.getStringExtra("mode");
            if (m != null) setMode(m);
        }
        maybeStop();
        return START_NOT_STICKY;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private int[] screen() {
        DisplayMetrics m = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(m);
        return new int[]{m.widthPixels, m.heightPixels};
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int overlayType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private WindowManager.LayoutParams lp(int gravity, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(), flags, PixelFormat.TRANSLUCENT);
        p.gravity = gravity;
        return p;
    }

    private void apply() {
        try {
            if (xhView != null) {
                wm.removeView(xhView);
                xhView = null;
            }
            if (xh) {
                xhView = new Crosshair(this, dp(xhDp));
                wm.addView(xhView, lp(Gravity.CENTER, false));
            }
            if (info && infoView == null) {
                infoView = new TextView(this);
                infoView.setTextSize(12f);
                infoView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                infoView.setTextColor(GREEN);
                infoView.setPadding(dp(12), dp(6), dp(12), dp(6));
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(0xCC090B0F);
                bg.setCornerRadius(dp(20));
                bg.setStroke(dp(1), 0x662BF08A);
                infoView.setBackground(bg);
                infoView.setText("00:00");
                infoLp = lp(Gravity.TOP | Gravity.CENTER_HORIZONTAL, true);
                infoLp.y = dp(60);
                infoView.setOnTouchListener(new View.OnTouchListener() {
                    int sx, sy;
                    float tx, ty;

                    @Override
                    public boolean onTouch(View v, MotionEvent e) {
                        switch (e.getAction()) {
                            case MotionEvent.ACTION_DOWN:
                                sx = infoLp.x;
                                sy = infoLp.y;
                                tx = e.getRawX();
                                ty = e.getRawY();
                                return true;
                            case MotionEvent.ACTION_MOVE:
                                infoLp.x = sx + (int) (e.getRawX() - tx);
                                infoLp.y = sy + (int) (e.getRawY() - ty);
                                wm.updateViewLayout(v, infoLp);
                                return true;
                            default:
                                return false;
                        }
                    }
                });
                wm.addView(infoView, infoLp);
                start = SystemClock.elapsedRealtime();
            } else if (!info && infoView != null) {
                wm.removeView(infoView);
                infoView = null;
            }
            if (bubble && bubbleView == null) {
                addHandle();
            } else if (!bubble && bubbleView != null) {
                closePanel();
                wm.removeView(bubbleView);
                bubbleView = null;
            }
        } catch (Exception ignored) {
        }
    }

    private void addHandle() {
        int[] s = screen();
        bubbleView = new HandleView(this, hw, hh);
        bubbleLp = lp(Gravity.TOP | Gravity.START, true);
        bubbleLp.x = handleRight ? s[0] - hw : 0;
        bubbleLp.y = handleY > 0 ? Math.min(handleY, s[1] - hh) : dp(140);
        bubbleView.setOnTouchListener(new View.OnTouchListener() {
            int sx, sy;
            float tx, ty;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getAction()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = bubbleLp.x;
                        sy = bubbleLp.y;
                        tx = e.getRawX();
                        ty = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = (int) (e.getRawX() - tx), dy = (int) (e.getRawY() - ty);
                        if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true;
                        if (moved) {
                            dragging = true;
                            closePanel();
                            int[] sc = screen();
                            bubbleLp.x = Math.max(0, Math.min(sc[0] - hw, sx + dx));
                            bubbleLp.y = Math.max(0, Math.min(sc[1] - hh, sy + dy));
                            wm.updateViewLayout(v, bubbleLp);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (moved) {
                            int[] sc = screen();
                            handleRight = bubbleLp.x + hw / 2 > sc[0] / 2;
                            bubbleLp.x = handleRight ? sc[0] - hw : 0;
                            handleY = bubbleLp.y;
                            wm.updateViewLayout(v, bubbleLp);
                            dragging = false;
                        } else if (e.getAction() == MotionEvent.ACTION_UP) {
                            if (panel != null) closePanel();
                            else if (SystemClock.uptimeMillis() - lastOutside > 600) openPanel();
                        }
                        return true;
                    }
                    default:
                        return false;
                }
            }
        });
        wm.addView(bubbleView, bubbleLp);
    }

    private void bringHandleFront() {
        if (bubbleView == null) return;
        try {
            wm.removeView(bubbleView);
            wm.addView(bubbleView, bubbleLp);
        } catch (Exception ignored) {
        }
    }

    private void maybeStop() {
        if (!xh && !info && !heat && !bubble && "off".equals(mode) && !CaptureService.recording) stopSelf();
    }

    private void closePanel() {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Exception ignored) {}
            panel = null;
            statusTv = null;
            recTv = null;
        }
    }

    private void reopen() {
        apply();
        closePanel();
        if (bubble) openPanel();
        maybeStop();
    }

    // ---------- setting presets ----------

    private void startActivitySafe(Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void setKeepAwake(boolean on) {
        try {
            if (on && keepView == null) {
                keepView = new View(this);
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1, overlayType(),
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON, PixelFormat.TRANSLUCENT);
                p.gravity = Gravity.TOP | Gravity.START;
                wm.addView(keepView, p);
            } else if (!on && keepView != null) {
                wm.removeView(keepView);
                keepView = null;
            }
        } catch (Exception ignored) {
        }
    }

    private void setDim(boolean on) {
        try {
            if (on && dimView == null) {
                dimView = new View(this);
                dimView.setBackgroundColor(0x66000000);
                WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType(),
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT);
                wm.addView(dimView, p);
                bringHandleFront();
            } else if (!on && dimView != null) {
                wm.removeView(dimView);
                dimView = null;
            }
        } catch (Exception ignored) {
        }
    }

    /** Presets only prepare device settings. They do not change how fast the game runs. */
    private void setMode(String m) {
        mode = m;
        boolean wantDnd = "ultra".equals(m) || "balanced".equals(m);
        boolean wantHeat = "ultra".equals(m);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (wantDnd) {
            if (nm.isNotificationPolicyAccessGranted()) {
                if (nm.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                    dndByMode = true;
                }
            } else {
                toast("فعّل إذن عدم الإزعاج للتطبيق وارجع");
                startActivitySafe(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
            }
        } else if (dndByMode) {
            if (nm.isNotificationPolicyAccessGranted()) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
            dndByMode = false;
        }
        if (wantHeat) {
            if (!heat) {
                heat = true;
                heatByMode = true;
            }
        } else if (heatByMode) {
            heat = false;
            heatByMode = false;
        }
        setKeepAwake(wantDnd);
        setDim("saver".equals(m));
        if ("ultra".equals(m)) maxVolume();
        if ("saver".equals(m)) startActivitySafe(new Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS));
        if (bubbleView != null) bubbleView.invalidate();
        if ("ultra".equals(m)) toast("الوضع الفائق شغال");
        else if ("balanced".equals(m)) toast("الوضع المتوازن شغال");
        else if ("saver".equals(m)) toast("الوضع الموفر شغال");
        else toast("رجعت الإعدادات للعادي");
    }

    private void maxVolume() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI);
        } catch (Exception ignored) {
        }
    }

    // ---------- capture ----------

    private void startCapture(String action) {
        closePanel();
        if ("shot".equals(action) && CaptureService.recording) {
            toast("اللقطة مش متاحة أثناء التسجيل، أوقف التسجيل الأول");
            return;
        }
        if (CaptureService.active) {
            Intent i = new Intent(this, CaptureService.class);
            i.putExtra("action", action);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        } else if (!"stoprec".equals(action)) {
            Intent i = new Intent(this, CaptureActivity.class);
            i.putExtra("action", action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                startActivity(i);
            } catch (Exception e) {
                toast("تعذر طلب إذن تسجيل الشاشة");
            }
        }
    }

    // ---------- panel ----------

    private TextView tile(String label, boolean active, int accent, final Runnable action) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12f);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(active ? accent : 0xFFF3F5F9);
        t.setPadding(dp(6), dp(12), dp(6), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(active ? ((accent & 0x00FFFFFF) | 0x26000000) : 0xFF141922);
        bg.setCornerRadius(dp(12));
        bg.setStroke(dp(1), active ? accent : 0xFF262E3D);
        t.setBackground(bg);
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return t;
    }

    private void row(LinearLayout box, List<View> views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View v : views) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            p.setMargins(dp(3), dp(3), dp(3), dp(3));
            r.addView(v, p);
        }
        box.addView(r, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private TextView label(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private void pickMode(String key) {
        String next = key.equals(mode) ? "off" : key;
        setMode(next);
        reopen();
    }

    private void openPanel() {
        if (panel != null || bubbleView == null) return;
        int[] s = screen();
        int sw = s[0], sh = s[1];
        boolean land = sw > sh;
        int cols = land ? 4 : 3;
        int pw = Math.min(sw - hw - dp(20), land ? dp(440) : dp(320));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        box.setPadding(dp(8), dp(8), dp(8), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2090B0F);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0x66FF3D63);
        box.setBackground(bg);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(dp(6), dp(2), dp(6), dp(4));
        TextView title = label("Freestyle Brazil FF", 13f, 0xFFFFFFFF, true);
        statusTv = label("", 11f, 0xFF9AA3B5, false);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(statusTv, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(head, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // capture row
        List<View> cap = new ArrayList<View>();
        cap.add(tile("لقطة شاشة", false, GREEN, new Runnable() { public void run() { startCapture("shot"); } }));
        recTv = tile(CaptureService.recording ? "إيقاف التسجيل" : "تسجيل الشاشة", CaptureService.recording, RED, new Runnable() {
            public void run() { startCapture(CaptureService.recording ? "stoprec" : "rec"); }
        });
        cap.add(recTv);
        row(box, cap);

        // modes
        TextView mh = label("الأوضاع", 11f, 0xFF9AA3B5, false);
        mh.setPadding(dp(6), dp(8), dp(6), dp(2));
        box.addView(mh);
        List<View> modes = new ArrayList<View>();
        modes.add(tile("الفائق", "ultra".equals(mode), RED, new Runnable() { public void run() { pickMode("ultra"); } }));
        modes.add(tile("المتوازن", "balanced".equals(mode), AMBER, new Runnable() { public void run() { pickMode("balanced"); } }));
        modes.add(tile("الموفر", "saver".equals(mode), SAVER, new Runnable() { public void run() { pickMode("saver"); } }));
        row(box, modes);

        // tools
        TextView th = label("الأدوات", 11f, 0xFF9AA3B5, false);
        th.setPadding(dp(6), dp(6), dp(6), dp(2));
        box.addView(th);
        final NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        final boolean dndOn = nm.isNotificationPolicyAccessGranted()
                && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
        List<View> tools = new ArrayList<View>();
        tools.add(tile("كروس هير", xh, GREEN, new Runnable() { public void run() { xh = !xh; reopen(); } }));
        tools.add(tile("الوقت والحرارة", info, GREEN, new Runnable() { public void run() { info = !info; reopen(); } }));
        tools.add(tile("عدم الإزعاج", dndOn, GREEN, new Runnable() {
            public void run() {
                if (!nm.isNotificationPolicyAccessGranted()) {
                    toast("فعّل إذن عدم الإزعاج للتطبيق وارجع");
                    startActivitySafe(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS));
                } else {
                    nm.setInterruptionFilter(dndOn ? NotificationManager.INTERRUPTION_FILTER_ALL : NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                    dndByMode = false;
                }
                reopen();
            }
        }));
        tools.add(tile("رفع الصوت", false, GREEN, new Runnable() { public void run() { maxVolume(); closePanel(); } }));
        tools.add(tile("تنبيه الحرارة", heat, GREEN, new Runnable() { public void run() { heat = !heat; heatByMode = false; reopen(); } }));
        tools.add(tile("تشغيل اللعبة", false, GREEN, new Runnable() {
            public void run() {
                closePanel();
                String[] pk = {"com.dts.freefireth", "com.dts.freefiremax"};
                for (String p : pk) {
                    Intent li = getPackageManager().getLaunchIntentForPackage(p);
                    if (li != null) {
                        startActivitySafe(li);
                        return;
                    }
                }
                toast("فري فاير مش متثبت على الجهاز");
            }
        }));
        tools.add(tile("فتح التطبيق", false, GREEN, new Runnable() {
            public void run() {
                closePanel();
                Intent i = new Intent(OverlayService.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                startActivitySafe(i);
            }
        }));
        tools.add(tile("إخفاء المقبض", false, GREEN, new Runnable() { public void run() { bubble = false; reopen(); } }));
        for (int i = 0; i < tools.size(); i += cols) {
            List<View> r = new ArrayList<View>();
            for (int j = i; j < i + cols; j++) r.add(j < tools.size() ? tools.get(j) : new View(this));
            row(box, r);
        }

        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(box);
        sv.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    lastOutside = SystemClock.uptimeMillis();
                    closePanel();
                }
                return false;
            }
        });
        panel = sv;
        updateStatus();

        WindowManager.LayoutParams p = lp(Gravity.TOP | Gravity.START, true);
        p.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        p.width = pw;
        sv.measure(View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int ph = sv.getMeasuredHeight();
        int maxH = sh - dp(16);
        int eff = Math.min(ph, maxH);
        p.height = ph > maxH ? maxH : WindowManager.LayoutParams.WRAP_CONTENT;
        p.x = handleRight ? bubbleLp.x - pw - dp(6) : bubbleLp.x + hw + dp(6);
        p.x = Math.max(dp(4), p.x);
        p.y = Math.max(dp(8), Math.min(bubbleLp.y + hh / 2 - eff / 2, sh - eff - dp(8)));
        try {
            wm.addView(panel, p);
        } catch (Exception e) {
            panel = null;
        }
    }

    private void updateStatus() {
        if (statusTv == null) return;
        float[] b = battery(this);
        statusTv.setText(String.format(Locale.US, "%.1f°C  ·  %d%%", b[0], (int) b[1]));
        statusTv.setTextColor(b[0] >= 42f ? 0xFFFF6B81 : 0xFF9AA3B5);
        if (recTv != null && CaptureService.recording) {
            long sec = (SystemClock.elapsedRealtime() - CaptureService.recStart) / 1000;
            recTv.setText(String.format(Locale.US, "إيقاف  %02d:%02d", sec / 60, sec % 60));
        }
    }

    private void update() {
        float[] b = battery(this);
        if (infoView != null) {
            long s = (SystemClock.elapsedRealtime() - start) / 1000;
            infoView.setText(String.format(Locale.US, "%02d:%02d  %.1f°C  %d%%", s / 60, s % 60, b[0], (int) b[1]));
            infoView.setTextColor(b[0] >= 42f ? 0xFFFF6B81 : GREEN);
        }
        updateStatus();
        if (bubbleView != null && bubbleLp != null && !dragging) {
            try {
                int[] sc = screen();
                int tx = handleRight ? sc[0] - hw : 0;
                int ty = Math.max(0, Math.min(bubbleLp.y, sc[1] - hh));
                if (tx != bubbleLp.x || ty != bubbleLp.y) {
                    bubbleLp.x = tx;
                    bubbleLp.y = ty;
                    wm.updateViewLayout(bubbleView, bubbleLp);
                }
            } catch (Exception ignored) {
            }
        }
        if (heat && b[0] >= 42f && System.currentTimeMillis() - lastAlert > 120000L) {
            lastAlert = System.currentTimeMillis();
            try {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE));
                else v.vibrate(400);
            } catch (Exception ignored) {
            }
            toast(String.format(Locale.US, "الجهاز سخن: %.1f°C", b[0]));
        }
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(tick);
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (dndByMode && nm.isNotificationPolicyAccessGranted()) nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
            if (heatByMode) heat = false;
        } catch (Exception ignored) {
        }
        dndByMode = false;
        heatByMode = false;
        mode = "off";
        try {
            if (xhView != null) wm.removeView(xhView);
            if (infoView != null) wm.removeView(infoView);
            if (panel != null) wm.removeView(panel);
            if (bubbleView != null) wm.removeView(bubbleView);
            if (keepView != null) wm.removeView(keepView);
            if (dimView != null) wm.removeView(dimView);
        } catch (Exception ignored) {
        }
        xhView = null;
        infoView = null;
        panel = null;
        bubbleView = null;
        keepView = null;
        dimView = null;
        inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ---------- views ----------

    static class Crosshair extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int sz;

        Crosshair(Context c, int sz) {
            super(c);
            this.sz = sz;
            p.setColor(GREEN);
            p.setStrokeWidth(Math.max(2f, sz / 12f));
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(sz, sz);
        }

        @Override
        protected void onDraw(Canvas c) {
            float m = sz / 2f, g = sz * 0.16f;
            c.drawLine(m, 0, m, m - g, p);
            c.drawLine(m, m + g, m, sz, p);
            c.drawLine(0, m, m - g, m, p);
            c.drawLine(m + g, m, sz, m, p);
            c.drawCircle(m, m, sz / 14f, p);
        }
    }

    /** Slim pill docked on a screen edge. A dot at the bottom shows the active mode, a white dot at the top shows recording. */
    static class HandleView extends View {
        private final Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bolt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();
        private final int w, h;

        HandleView(Context c, int w, int h) {
            super(c);
            this.w = w;
            this.h = h;
            bolt.setColor(0xFFFFFFFF);
            setAlpha(0.88f);
        }

        @Override
        protected void onMeasure(int a, int b) {
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas c) {
            boolean rec = CaptureService.recording;
            body.setColor(rec ? 0xFFB91C1C : RED);
            rect.set(0, 0, w, h);
            c.drawRoundRect(rect, w / 2f, w / 2f, body);

            float box = w * 0.62f, k = box / 24f;
            float ox = (w - 24 * k) / 2f, oy = (h - 24 * k) / 2f;
            path.reset();
            path.moveTo(ox + 13 * k, oy + 2 * k);
            path.lineTo(ox + 3 * k, oy + 14 * k);
            path.lineTo(ox + 12 * k, oy + 14 * k);
            path.lineTo(ox + 11 * k, oy + 22 * k);
            path.lineTo(ox + 21 * k, oy + 10 * k);
            path.lineTo(ox + 12 * k, oy + 10 * k);
            path.lineTo(ox + 13 * k, oy + 2 * k);
            path.close();
            c.drawPath(path, bolt);

            int mc = 0;
            if ("ultra".equals(mode)) mc = 0xFFFFFFFF;
            else if ("balanced".equals(mode)) mc = AMBER;
            else if ("saver".equals(mode)) mc = SAVER;
            if (mc != 0) {
                dot.setColor(mc);
                c.drawCircle(w / 2f, h - w * 0.55f, w * 0.17f, dot);
            }
            if (rec) {
                dot.setColor(0xFFFFFFFF);
                c.drawCircle(w / 2f, w * 0.55f, w * 0.17f, dot);
            }
        }
    }

    // ---------- screen capture (screenshot + recording) ----------

    /** Transparent activity that asks for the system screen-capture consent, then starts the capture service. */
    public static class CaptureActivity extends Activity {
        @Override
        protected void onCreate(Bundle b) {
            super.onCreate(b);
            try {
                MediaProjectionManager m = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                startActivityForResult(m.createScreenCaptureIntent(), 77);
            } catch (Exception e) {
                OverlayService.hideUi(false);
                finish();
            }
        }

        @Override
        protected void onActivityResult(int req, int res, Intent data) {
            super.onActivityResult(req, res, data);
            if (req == 77 && res == RESULT_OK && data != null) {
                Intent i = new Intent(this, CaptureService.class);
                i.putExtra("code", res);
                i.putExtra("data", data);
                i.putExtra("action", getIntent().getStringExtra("action"));
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
            } else {
                Toast.makeText(this, "تم إلغاء إذن تسجيل الشاشة", Toast.LENGTH_SHORT).show();
                OverlayService.hideUi(false);
            }
            finish();
        }
    }

    /**
     * Holds one MediaProjection session. A single virtual display is created once (Android 14 allows only one)
     * and its surface is swapped between an ImageReader (screenshot) and a MediaRecorder (recording).
     * The session closes after 5 idle minutes.
     */
    public static class CaptureService extends Service {
        static boolean active = false, recording = false;
        static long recStart = 0;

        private MediaProjection mp;
        private VirtualDisplay vd;
        private MediaRecorder rec;
        private ParcelFileDescriptor recPfd;
        private Uri recUri;
        private File recFile;
        private Handler h;
        private final Runnable idleStop = new Runnable() {
            @Override
            public void run() {
                if (!recording) teardown();
            }
        };

        @Override
        public void onCreate() {
            super.onCreate();
            h = new Handler(Looper.getMainLooper());
        }

        @Override
        public IBinder onBind(Intent intent) {
            return null;
        }

        private int[] real() {
            WindowManager w = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            DisplayMetrics m = new DisplayMetrics();
            w.getDefaultDisplay().getRealMetrics(m);
            return new int[]{m.widthPixels, m.heightPixels, m.densityDpi};
        }

        private void toast(final String s) {
            h.post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(CaptureService.this, s, Toast.LENGTH_SHORT).show();
                }
            });
        }

        private Notification notif(boolean isRec) {
            String ch = "capture";
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel c = new NotificationChannel(ch, "تسجيل الشاشة", NotificationManager.IMPORTANCE_LOW);
                ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(c);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
            b.setContentTitle("Freestyle Brazil FF")
                    .setContentText(isRec ? "جاري تسجيل الشاشة" : "التقاط الشاشة جاهز")
                    .setSmallIcon(android.R.drawable.ic_menu_camera);
            if (isRec) {
                Intent stop = new Intent(this, CaptureService.class);
                stop.putExtra("action", "stoprec");
                int fl = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
                PendingIntent pi = Build.VERSION.SDK_INT >= 26
                        ? PendingIntent.getForegroundService(this, 5, stop, fl)
                        : PendingIntent.getService(this, 5, stop, fl);
                b.addAction(android.R.drawable.ic_media_pause, "إيقاف التسجيل", pi);
            }
            return b.build();
        }

        private boolean startFg() {
            try {
                Notification n = notif(recording);
                if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
                else startForeground(2, n);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @Override
        public int onStartCommand(Intent intent, int flags, int startId) {
            if (intent == null || !startFg()) {
                OverlayService.hideUi(false);
                teardown();
                return START_NOT_STICKY;
            }
            String action = intent.getStringExtra("action");
            Intent data = intent.getParcelableExtra("data");
            if (data != null && mp == null) {
                try {
                    MediaProjectionManager m = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
                    mp = m.getMediaProjection(intent.getIntExtra("code", 0), data);
                    mp.registerCallback(new MediaProjection.Callback() {
                        @Override
                        public void onStop() {
                            h.post(new Runnable() {
                                @Override
                                public void run() {
                                    teardown();
                                }
                            });
                        }
                    }, h);
                    int[] s = real();
                    vd = mp.createVirtualDisplay("fbff", s[0], s[1], s[2],
                            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, h);
                    active = true;
                } catch (Exception e) {
                    toast("تعذر بدء التقاط الشاشة");
                    OverlayService.hideUi(false);
                    teardown();
                    return START_NOT_STICKY;
                }
            }
            if (mp == null || vd == null) {
                OverlayService.hideUi(false);
                teardown();
                return START_NOT_STICKY;
            }
            if ("shot".equals(action)) shot();
            else if ("rec".equals(action)) startRec();
            else if ("stoprec".equals(action)) stopRec();
            scheduleIdle();
            return START_NOT_STICKY;
        }

        private void scheduleIdle() {
            h.removeCallbacks(idleStop);
            if (!recording) h.postDelayed(idleStop, 300000L);
        }

        // ----- screenshot -----

        private void shot() {
            if (recording) {
                OverlayService.hideUi(false);
                return;
            }
            OverlayService.hideUi(true);
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    doShot();
                }
            }, 450);
        }

        private void doShot() {
            if (vd == null) {
                OverlayService.hideUi(false);
                return;
            }
            final int[] s = real();
            final ImageReader r = ImageReader.newInstance(s[0], s[1], PixelFormat.RGBA_8888, 2);
            final boolean[] done = {false};
            r.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
                @Override
                public void onImageAvailable(ImageReader rd) {
                    if (done[0]) return;
                    Image im = null;
                    try {
                        im = rd.acquireLatestImage();
                        if (im == null) return;
                        done[0] = true;
                        Image.Plane pl = im.getPlanes()[0];
                        ByteBuffer buf = pl.getBuffer();
                        int ps = pl.getPixelStride(), rs = pl.getRowStride();
                        Bitmap full = Bitmap.createBitmap(rs / ps, s[1], Bitmap.Config.ARGB_8888);
                        full.copyPixelsFromBuffer(buf);
                        final Bitmap bm = Bitmap.createBitmap(full, 0, 0, s[0], s[1]);
                        if (full != bm) full.recycle();
                        im.close();
                        im = null;
                        finishShot(r);
                        save(bm);
                    } catch (Exception e) {
                        done[0] = true;
                        finishShot(r);
                        toast("تعذر التقاط الشاشة");
                    } finally {
                        if (im != null) im.close();
                    }
                }
            }, h);
            try {
                vd.resize(s[0], s[1], s[2]);
                vd.setSurface(r.getSurface());
            } catch (Exception e) {
                done[0] = true;
                finishShot(r);
                toast("تعذر التقاط الشاشة");
                return;
            }
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!done[0]) {
                        done[0] = true;
                        finishShot(r);
                        toast("تعذر التقاط الشاشة");
                    }
                }
            }, 3000);
        }

        private void finishShot(ImageReader r) {
            try { r.setOnImageAvailableListener(null, null); } catch (Exception ignored) {}
            try { if (vd != null && !recording) vd.setSurface(null); } catch (Exception ignored) {}
            try { r.close(); } catch (Exception ignored) {}
            OverlayService.hideUi(false);
        }

        private void save(final Bitmap bm) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String name = "FreestyleBrazilFF_" + System.currentTimeMillis() + ".jpg";
                        OutputStream os;
                        boolean gallery = Build.VERSION.SDK_INT >= 29;
                        if (gallery) {
                            ContentValues cv = new ContentValues();
                            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FreestyleBrazilFF");
                            Uri u = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                            os = getContentResolver().openOutputStream(u);
                        } else {
                            File dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES);
                            if (dir == null) dir = getFilesDir();
                            os = new java.io.FileOutputStream(new File(dir, name));
                        }
                        bm.compress(Bitmap.CompressFormat.JPEG, 95, os);
                        os.close();
                        bm.recycle();
                        toast(gallery ? "تم حفظ اللقطة في المعرض" : "تم حفظ اللقطة في مجلد التطبيق");
                    } catch (Exception e) {
                        toast("تعذر حفظ اللقطة");
                    }
                }
            }).start();
        }

        // ----- recording -----

        private void startRec() {
            if (recording) return;
            int[] s = real();
            float sc = Math.min(1f, 1280f / Math.max(s[0], s[1]));
            int rw = Math.max(16, (Math.round(s[0] * sc) / 16) * 16);
            int rh = Math.max(16, (Math.round(s[1] * sc) / 16) * 16);
            try {
                String name = "FreestyleBrazilFF_" + System.currentTimeMillis() + ".mp4";
                rec = new MediaRecorder();
                rec.setVideoSource(MediaRecorder.VideoSource.SURFACE);
                rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                    cv.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
                    cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/FreestyleBrazilFF");
                    cv.put(MediaStore.Video.Media.IS_PENDING, 1);
                    recUri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                    recPfd = getContentResolver().openFileDescriptor(recUri, "w");
                    rec.setOutputFile(recPfd.getFileDescriptor());
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES);
                    if (dir == null) dir = getFilesDir();
                    recFile = new File(dir, name);
                    rec.setOutputFile(recFile.getAbsolutePath());
                }
                rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264);
                rec.setVideoSize(rw, rh);
                rec.setVideoFrameRate(30);
                rec.setVideoEncodingBitRate(6000000);
                rec.prepare();
                vd.resize(rw, rh, s[2]);
                vd.setSurface(rec.getSurface());
                rec.start();
                recording = true;
                recStart = SystemClock.elapsedRealtime();
                h.removeCallbacks(idleStop);
                try {
                    ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(2, notif(true));
                } catch (Exception ignored) {
                }
                OverlayService.refreshUi();
                toast("بدأ تسجيل الشاشة");
            } catch (Exception e) {
                releaseRecorder(false);
                recording = false;
                OverlayService.refreshUi();
                toast("تعذر بدء التسجيل");
            }
        }

        private void releaseRecorder(boolean keep) {
            try { if (rec != null) { rec.reset(); rec.release(); } } catch (Exception ignored) {}
            rec = null;
            try { if (vd != null) vd.setSurface(null); } catch (Exception ignored) {}
            try { if (recPfd != null) recPfd.close(); } catch (Exception ignored) {}
            recPfd = null;
            if (Build.VERSION.SDK_INT >= 29 && recUri != null) {
                try {
                    if (keep) {
                        ContentValues cv = new ContentValues();
                        cv.put(MediaStore.Video.Media.IS_PENDING, 0);
                        getContentResolver().update(recUri, cv, null, null);
                    } else {
                        getContentResolver().delete(recUri, null, null);
                    }
                } catch (Exception ignored) {
                }
            } else if (recFile != null) {
                if (keep) MediaScannerConnection.scanFile(this, new String[]{recFile.getAbsolutePath()}, null, null);
                else recFile.delete();
            }
            recUri = null;
            recFile = null;
        }

        private void stopRec() {
            if (!recording) return;
            boolean ok = true;
            try {
                rec.stop();
            } catch (RuntimeException e) {
                ok = false;
            }
            releaseRecorder(ok);
            recording = false;
            try {
                ((NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE)).notify(2, notif(false));
            } catch (Exception ignored) {
            }
            OverlayService.refreshUi();
            toast(ok ? "تم حفظ الفيديو في المعرض" : "التسجيل قصير جداً ولم يتم حفظه");
            scheduleIdle();
        }

        private void teardown() {
            h.removeCallbacks(idleStop);
            if (recording) stopRec();
            try { if (vd != null) vd.release(); } catch (Exception ignored) {}
            vd = null;
            try { if (mp != null) mp.stop(); } catch (Exception ignored) {}
            mp = null;
            active = false;
            recording = false;
            OverlayService.hideUi(false);
            OverlayService.refreshUi();
            stopForeground(true);
            stopSelf();
        }

        @Override
        public void onDestroy() {
            active = false;
            super.onDestroy();
        }
    }
}
