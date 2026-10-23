package com.gathin.tvhome;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * minimal_home's YouTube Music widget at the top right, always there: the song that plays (or "YouTube Music"
 * when nothing does), with the app's white logo. OK opens YouTube Music where it is; the remote's play/pause goes
 * to it while it is selected. The song needs Notification access (NowPlayingListener); without it the widget
 * still opens the app.
 */
final class MusicWidget extends LinearLayout {

    static final String PACKAGE = "com.google.android.youtube.tvmusic";

    interface Host {
        void onMusicWidgetDown();
        void onMusicWidgetUp();
    }

    private final Activity activity;
    private final Host host;
    private final TextView title, state;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ComponentName listener;
    private MediaSessionManager sessions;
    private MediaController music;
    private final List<MediaController> watched = new ArrayList<>();
    private final MediaController.Callback onChange = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) { refresh(); }
        @Override public void onMetadataChanged(MediaMetadata m) { refresh(); }
        @Override public void onSessionDestroyed() { refresh(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener onSessions = this::watch;

    MusicWidget(Activity activity, Host host) {
        super(activity);
        this.activity = activity;
        this.host = host;
        listener = new ComponentName(activity, NowPlayingListener.class);
        float d = getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x73000000);
        bg.setCornerRadius(20 * d);
        bg.setStroke(Math.max(1, Math.round(d / 2)), 0x1FFFFFFF);
        setBackground(bg);
        setPadding(Math.round(12 * d), Math.round(7 * d), Math.round(14 * d), Math.round(7 * d));
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);

        ImageView logo = new ImageView(activity);
        logo.setImageResource(R.drawable.logo_youtube_music);
        addView(logo, new LayoutParams(Math.round(18 * d), Math.round(18 * d)));
        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(VERTICAL);
        LayoutParams tlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(Math.round(9 * d));
        addView(text, tlp);
        state = label(10, 0x99FFFFFF, R.font.outfit_medium);
        state.setAllCaps(true);
        state.setLetterSpacing(0.14f);
        text.addView(state);
        title = label(13, 0xFFFFFFFF, R.font.outfit_regular);
        title.setMaxWidth(Math.round(230 * d));
        text.addView(title);

        setOnFocusChangeListener((v, focused) -> {
            float s = focused ? 1.08f : 1f;
            animate().scaleX(s).scaleY(s).setDuration(focused ? 200 : 160)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            bg.setStroke(Math.max(1, Math.round(d / 2)), focused ? 0x80FFFFFF : 0x1FFFFFFF);
        });
        setPivotX(0);
        show(null);
    }

    private TextView label(float sp, int color, int font) {
        TextView t = new TextView(activity);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(getResources().getFont(font));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    void start() {
        try {
            sessions = activity.getSystemService(MediaSessionManager.class);
            sessions.addOnActiveSessionsChangedListener(onSessions, listener, handler);
            watch(sessions.getActiveSessions(listener));
        } catch (SecurityException notAllowed) {
            sessions = null;
            show(null);
        }
    }

    void stop() {
        if (sessions != null) {
            sessions.removeOnActiveSessionsChangedListener(onSessions);
            sessions = null;
        }
        for (MediaController c : watched) c.unregisterCallback(onChange);
        watched.clear();
    }

    private void watch(List<MediaController> controllers) {
        for (MediaController c : watched) c.unregisterCallback(onChange);
        watched.clear();
        if (controllers != null) {
            for (MediaController c : controllers) {
                if (!PACKAGE.equals(c.getPackageName())) continue;
                c.registerCallback(onChange, handler);
                watched.add(c);
            }
        }
        refresh();
    }

    private void refresh() {
        MediaController pick = null;
        for (MediaController c : watched) {
            if (c.getMetadata() != null && c.getPlaybackState() != null) { pick = c; break; }
        }
        show(pick);
    }

    private void show(MediaController c) {
        music = c;
        MediaMetadata m = c != null ? c.getMetadata() : null;
        String song = m != null ? m.getString(MediaMetadata.METADATA_KEY_TITLE) : null;
        if (TextUtils.isEmpty(song)) {
            state.setVisibility(GONE);
            title.setText(R.string.music_widget_idle);
            return;
        }
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        boolean playing = c.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
        state.setVisibility(VISIBLE);
        state.setText(playing ? R.string.np_playing : R.string.np_paused);
        title.setText(TextUtils.isEmpty(artist) ? song : song + "  ·  " + artist);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!down) open();
            return true;
        }
        if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && music != null) {
            music.dispatchMediaButtonEvent(event);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) host.onMusicWidgetDown(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP) { if (down) host.onMusicWidgetUp(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
        return super.dispatchKeyEvent(event);
    }

    private void open() {
        try {
            if (music != null && music.getSessionActivity() != null) {
                music.getSessionActivity().send();
                return;
            }
        } catch (Exception ignored) {
        }
        PackageManager pm = activity.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(PACKAGE);
        if (i == null) i = pm.getLaunchIntentForPackage(PACKAGE);
        if (i != null) activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
}
