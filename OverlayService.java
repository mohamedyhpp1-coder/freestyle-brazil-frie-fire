package com.freestyle.brazilff;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.media.AudioManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Canvas;
import android.graphics.Path;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/** Floating crosshair + time/temperature chip + heat alert, kept alive as a foreground service. */
public class OverlayService extends Service {
    static boolean xh = false, info = false, heat = false, bubble = false;
    static int xhDp = 30;

    private WindowManager wm;
    private Handler h;
    private View xhView;
    private TextView infoView;
    private View bubbleView;
    private LinearLayout panel;
    private WindowManager.LayoutParams bubbleLp;
    private WindowManager.LayoutParams infoLp;
    private long start;
    private long lastAlert = 0;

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

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        h = new Handler(Looper.getMainLooper());
        start = SystemClock.elapsedRealtime();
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
        return START_NOT_STICKY;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private WindowManager.LayoutParams lp(int gravity, boolean touchable) {
        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                type, flags, PixelFormat.TRANSLUCENT);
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
                infoView.setTextColor(0xFF2BF08A);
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
                bubbleView = new BubbleView(this, dp(48));
                bubbleLp = lp(Gravity.TOP | Gravity.START, true);
                bubbleLp.x = dp(8);
                bubbleLp.y = dp(160);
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
                            case MotionEvent.ACTION_MOVE:
                                int dx = (int) (e.getRawX() - tx), dy = (int) (e.getRawY() - ty);
                                if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) moved = true;
                                if (moved) {
                                    closePanel();
                                    bubbleLp.x = Math.max(0, sx + dx);
                                    bubbleLp.y = Math.max(0, sy + dy);
                                    wm.updateViewLayout(v, bubbleLp);
                                }
                                return true;
                            case MotionEvent.ACTION_UP:
                                if (!moved) {
                                    if (panel != null) closePanel(); else openPanel();
                                }
                                return true;
                            default:
                                return false;
                        }
                    }
                });
                wm.addView(bubbleView, bubbleLp);
            } else if (!bubble && bubbleView != null) {
                closePanel();
                wm.removeView(bubbleView);
                bubbleView = null;
            }
        } catch (Exception ignored) {
        }
    }

    private void maybeStop() {
        if (!xh && !info && !heat && !bubble) stopSelf();
    }

    private void closePanel() {
        if (panel != null) {
            try { wm.removeView(panel); } catch (Exception ignored) {}
            panel = null;
        }
    }

    private void item(LinearLayout box, String label, boolean active, final Runnable action) {
        TextView t = new TextView(this);
        t.setText(active ? label + "  ●" : label);
        t.setTextSize(14f);
        t.setTextColor(active ? 0xFF2BF08A : 0xFFF3F5F9);
        t.setTextDirection(View.TEXT_DIRECTION_RTL);
        t.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        box.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void reopen() {
        apply();
        closePanel();
        if (bubble) openPanel();
        maybeStop();
    }

    private void openPanel() {
        if (panel != null || bubbleView == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF2090B0F);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), 0x66FF3D63);
        box.setBackground(bg);

        item(box, "كروس هير عائم", xh, new Runnable() { public void run() { xh = !xh; reopen(); } });
        item(box, "شريط الوقت والحرارة", info, new Runnable() { public void run() { info = !info; reopen(); } });
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        final boolean dndOn = nm.isNotificationPolicyAccessGranted()
                && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
        item(box, "عدم الإزعاج", dndOn, new Runnable() {
            public void run() {
                NotificationManager m = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (!m.isNotificationPolicyAccessGranted()) {
                    Toast.makeText(OverlayService.this, "فعّل إذن عدم الإزعاج من داخل التطبيق الأول", Toast.LENGTH_LONG).show();
                } else {
                    m.setInterruptionFilter(dndOn ? NotificationManager.INTERRUPTION_FILTER_ALL : NotificationManager.INTERRUPTION_FILTER_PRIORITY);
                }
                reopen();
            }
        });
        item(box, "رفع الصوت للآخر", false, new Runnable() {
            public void run() {
                try {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC), AudioManager.FLAG_SHOW_UI);
                } catch (Exception ignored) {}
                closePanel();
            }
        });
        item(box, "فتح التطبيق", false, new Runnable() {
            public void run() {
                closePanel();
                Intent i = new Intent(OverlayService.this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                try { startActivity(i); } catch (Exception ignored) {}
            }
        });
        item(box, "إخفاء الأيقونة", false, new Runnable() {
            public void run() { bubble = false; reopen(); }
        });

        panel = box;
        int pw = dp(190);
        WindowManager.LayoutParams p = lp(Gravity.TOP | Gravity.START, true);
        p.width = pw;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int px = bubbleLp.x + dp(56);
        if (px + pw > sw) px = bubbleLp.x - pw - dp(8);
        p.x = Math.max(0, px);
        p.y = bubbleLp.y;
        try { wm.addView(panel, p); } catch (Exception e) { panel = null; }
    }

    private void update() {
        float[] b = battery(this);
        if (infoView != null) {
            long s = (SystemClock.elapsedRealtime() - start) / 1000;
            infoView.setText(String.format(Locale.US, "%02d:%02d  %.1f°C  %d%%", s / 60, s % 60, b[0], (int) b[1]));
            infoView.setTextColor(b[0] >= 42f ? 0xFFFF6B81 : 0xFF2BF08A);
        }
        if (heat && b[0] >= 42f && System.currentTimeMillis() - lastAlert > 120000L) {
            lastAlert = System.currentTimeMillis();
            try {
                Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE));
                else v.vibrate(400);
            } catch (Exception ignored) {
            }
            Toast.makeText(this, String.format(Locale.US, "الجهاز سخن: %.1f°C", b[0]), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onDestroy() {
        h.removeCallbacks(tick);
        try {
            if (xhView != null) wm.removeView(xhView);
            if (infoView != null) wm.removeView(infoView);
            if (panel != null) wm.removeView(panel);
            if (bubbleView != null) wm.removeView(bubbleView);
        } catch (Exception ignored) {
        }
        xhView = null;
        infoView = null;
        panel = null;
        bubbleView = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    static class Crosshair extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int sz;

        Crosshair(Context c, int sz) {
            super(c);
            this.sz = sz;
            p.setColor(0xFF2BF08A);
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

    static class BubbleView extends View {
        private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bolt = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int sz;

        BubbleView(Context c, int sz) {
            super(c);
            this.sz = sz;
            circle.setColor(0xFFE11D48);
            circle.setShadowLayer(sz / 10f, 0, sz / 20f, 0x99000000);
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
            bolt.setColor(0xFFFFFFFF);
            float k = sz * 0.52f / 24f, ox = sz * 0.24f, oy = sz * 0.24f;
            path.moveTo(ox + 13 * k, oy + 2 * k);
            path.lineTo(ox + 3 * k, oy + 14 * k);
            path.lineTo(ox + 12 * k, oy + 14 * k);
            path.lineTo(ox + 11 * k, oy + 22 * k);
            path.lineTo(ox + 21 * k, oy + 10 * k);
            path.lineTo(ox + 12 * k, oy + 10 * k);
            path.lineTo(ox + 13 * k, oy + 2 * k);
            path.close();
            setAlpha(0.92f);
        }

        @Override
        protected void onMeasure(int w, int h) {
            setMeasuredDimension(sz, sz);
        }

        @Override
        protected void onDraw(Canvas c) {
            c.drawCircle(sz / 2f, sz / 2f, sz / 2f - sz / 10f, circle);
            c.drawPath(path, bolt);
        }
    }
}
