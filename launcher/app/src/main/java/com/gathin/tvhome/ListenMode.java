package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.graphics.PixelFormat;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Listen mode, for YouTube and YouTube Music on a TV app that has no background play: hold Down for a second while
 * one of them plays and the Home screen helper lays a black screen over it. The app stays in front and keeps
 * playing underneath; only a dim clock and the track show, moving a little each minute. Volume and media keys work
 * as usual, any other button brings the picture back, and so does leaving the app.
 */
final class ListenMode {

    static final String[] APPS = {"com.google.android.youtube.tv", "com.google.android.youtube.tvmusic", "org.smarttube.stable"};
    private static final long HOLD_MS = 900;

    private final AccessibilityService service;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private FrameLayout cover;
    private LinearLayout block;
    private TextView clock, track;
    private String front = "";
    /** Key whose release must be swallowed too after it woke the picture. */
    private int eatUp = KeyEvent.KEYCODE_UNKNOWN;

    ListenMode(AccessibilityService service) {
        this.service = service;
    }

    /** The app in front changed (window events): listen mode ends when its app is left. */
    void frontApp(CharSequence pkg) {
        if (pkg == null) return;
        String p = pkg.toString();
        if (p.equals(service.getPackageName()) && cover != null) return;   // our own overlay
        if (p.equals("com.android.systemui")) return;
        front = p;
        if (cover != null && !isListenApp(p)) hide();
    }

    private static boolean isListenApp(String pkg) {
        for (String a : APPS) if (a.equals(pkg)) return true;
        return false;
    }

    /** True when the key was used here and must not reach the app. */
    boolean onKey(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (cover != null) {
            if (passesThrough(code)) return false;
            if (down) {
                hide();
                eatUp = code;
            }
            return true;
        }
        if (eatUp == code && !down) {
            eatUp = KeyEvent.KEYCODE_UNKNOWN;
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN && !down && isListenApp(front)
                && event.getEventTime() - event.getDownTime() >= HOLD_MS) {
            show();
        }
        return false;
    }

    private static boolean passesThrough(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_POWER:
                return true;
            default:
                return false;
        }
    }

    private void show() {
        if (cover != null) return;
        float d = service.getResources().getDisplayMetrics().density;
        cover = new FrameLayout(service);
        cover.setBackgroundColor(0xFF000000);
        block = new LinearLayout(service);
        block.setOrientation(LinearLayout.VERTICAL);
        clock = new TextView(service);
        clock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 54);
        clock.setTextColor(0x8CFFFFFF);
        clock.setTypeface(service.getResources().getFont(R.font.outfit_light));
        block.addView(clock);
        track = new TextView(service);
        track.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        track.setTextColor(0x73FFFFFF);
        track.setTypeface(service.getResources().getFont(R.font.outfit_regular));
        track.setSingleLine(true);
        track.setMaxWidth(Math.round(520 * d));
        track.setEllipsize(android.text.TextUtils.TruncateAt.END);
        block.addView(track);
        TextView hint = new TextView(service);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setTextColor(0x4DFFFFFF);
        hint.setTypeface(service.getResources().getFont(R.font.outfit_medium));
        hint.setText(R.string.listen_hint);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hl.topMargin = Math.round(14 * d);
        block.addView(hint, hl);
        cover.addView(block, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START));
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_FULLSCREEN,
                PixelFormat.OPAQUE);
        try {
            service.getSystemService(WindowManager.class).addView(cover, lp);
        } catch (Exception e) {
            cover = null;
            return;
        }
        cover.setAlpha(0f);
        cover.animate().alpha(1f).setDuration(500).start();
        // The hint goes after a while; the clock and the track stay, dim.
        handler.postDelayed(() -> { if (cover != null) hint.animate().alpha(0f).setDuration(1200).start(); }, 8000);
        tick();
    }

    /** Once a minute: the time, the track, and a new place for both so nothing sits still on the panel. */
    private void tick() {
        if (cover == null) return;
        clock.setText(LocalTime.now().format(DateTimeFormatter.ofPattern("h:mm", Locale.getDefault())));
        track.setText(nowPlaying());
        cover.post(() -> {
            if (cover == null) return;
            int w = Math.max(1, cover.getWidth() - block.getWidth()), h = Math.max(1, cover.getHeight() - block.getHeight());
            block.setTranslationX(w * (0.15f + random.nextFloat() * 0.7f));
            block.setTranslationY(h * (0.2f + random.nextFloat() * 0.6f));
        });
        long now = System.currentTimeMillis();
        handler.postDelayed(this::tick, 60_000 - now % 60_000 + 50);
    }

    /** "Title · Artist" of what plays, when Notification access lets the helper see media sessions. */
    private String nowPlaying() {
        try {
            MediaSessionManager m = service.getSystemService(MediaSessionManager.class);
            List<MediaController> list = m.getActiveSessions(new ComponentName(service, NowPlayingListener.class));
            for (MediaController c : list) {
                if (!isListenApp(c.getPackageName())) continue;
                MediaMetadata md = c.getMetadata();
                if (md == null) continue;
                String title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
                String artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
                if (title == null) continue;
                return artist == null || artist.isEmpty() ? title : title + "  ·  " + artist;
            }
        } catch (Exception ignored) {
        }
        return service.getString(R.string.listen_playing);
    }

    void hide() {
        handler.removeCallbacksAndMessages(null);
        if (cover == null) return;
        View v = cover;
        cover = null;
        try {
            service.getSystemService(WindowManager.class).removeView(v);
        } catch (Exception ignored) {
        }
    }
}
