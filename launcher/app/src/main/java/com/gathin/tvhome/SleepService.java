package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * The sleep timer's way to switch the TV off: Android lets an accessibility service put the device to sleep
 * (GLOBAL_ACTION_LOCK_SCREEN), and nothing else in a launcher can. It reads no events, keys or screen content.
 * The owner turns it on once in Settings > Accessibility; without it the timer cannot switch the TV off.
 */
public class SleepService extends AccessibilityService {

    private static SleepService running;

    /** Listen mode: a black screen over YouTube while it keeps playing (hold Down there for a second). */
    private ListenMode listen;

    @Override
    protected void onServiceConnected() {
        running = this;
        listen = new ListenMode(this);
    }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        running = null;
        if (listen != null) listen.hide();
        return super.onUnbind(intent);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (listen != null && event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) listen.frontApp(event.getPackageName());
    }

    // ---- continue past a profile picker ------------------------------------------------------------

    /** The show the mood deck just opened, and when; null when none is pending. */
    private static String pendingPkg, pendingLink;
    private static long pendingAt;
    private static final long PICK_WINDOW_MS = 25_000L, AFTER_PICK_MS = 2_500L;
    private final Handler handler = new Handler(Looper.getMainLooper());

    /**
     * The deck opened this show. If the app puts "Who's watching?" in front of it, the first OK within a few
     * seconds is the profile being picked; the show is sent again just after it, once, so it opens past the picker.
     */
    static void opened(String pkg, String link) {
        pendingPkg = pkg;
        pendingLink = link;
        pendingAt = SystemClock.elapsedRealtime();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (listen != null && listen.onKey(event)) return true;
        if (pendingLink == null || event.getAction() != KeyEvent.ACTION_UP) return false;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME) {
            pendingLink = null;
            return false;
        }
        if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
        if (SystemClock.elapsedRealtime() - pendingAt > PICK_WINDOW_MS) {
            pendingLink = null;
            return false;
        }
        String pkg = pendingPkg, link = pendingLink;
        pendingLink = null;
        handler.postDelayed(() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        }, AFTER_PICK_MS);
        return false;   // the key still does what it does
    }

    @Override public void onInterrupt() { }

    /** Puts the TV to sleep now; false when the service is not turned on. */
    static boolean sleepNow() {
        SleepService s = running;
        return s != null && s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    /**
     * A banner at the top right over any app for a few seconds (CricketAlerts): an accessibility overlay that takes
     * no focus and no keys. False when the helper is off, so the caller falls back to a toast.
     */
    static boolean banner(String title, String text) {
        SleepService s = running;
        if (s == null) return false;
        float d = s.getResources().getDisplayMetrics().density;
        android.widget.LinearLayout card = new android.widget.LinearLayout(s);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        card.setPadding(Math.round(18 * d), Math.round(12 * d), Math.round(22 * d), Math.round(12 * d));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xE6101012);
        bg.setCornerRadius(16 * d);
        bg.setStroke(Math.max(1, Math.round(d)), 0x33FFFFFF);
        card.setBackground(bg);
        android.widget.TextView t1 = new android.widget.TextView(s);
        t1.setText(title);
        t1.setTextColor(0xFFFF5A5A);
        t1.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
        t1.setAllCaps(true);
        t1.setLetterSpacing(0.14f);
        t1.setTypeface(s.getResources().getFont(R.font.outfit_medium));
        card.addView(t1);
        android.widget.TextView t2 = new android.widget.TextView(s);
        t2.setText(text);
        t2.setTextColor(0xFFFFFFFF);
        t2.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17);
        t2.setTypeface(s.getResources().getFont(R.font.outfit_regular));
        card.addView(t2);
        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.WRAP_CONTENT, android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.END;
        lp.x = Math.round(32 * d);
        lp.y = Math.round(28 * d);
        android.view.WindowManager wm = s.getSystemService(android.view.WindowManager.class);
        try {
            wm.addView(card, lp);
        } catch (Exception e) {
            return false;
        }
        card.setAlpha(0f);
        card.animate().alpha(1f).setDuration(250).start();
        card.postDelayed(() -> card.animate().alpha(0f).setDuration(300).withEndAction(() -> {
            try {
                wm.removeView(card);
            } catch (Exception ignored) {
            }
        }).start(), 7000);
        return true;
    }

    static boolean isOn() {
        return running != null;
    }
}
