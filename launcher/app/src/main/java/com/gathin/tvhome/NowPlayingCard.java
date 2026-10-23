package com.gathin.tvhome;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * minimal_home's now-playing card above the dock: what plays (or just paused) on the TV, from its media session.
 * Album art or the video's thumbnail, the title, the artist or channel, a thin progress bar and the app's white logo.
 * OK opens the app; the remote's play/pause works while Home shows. Media sessions are shared only with an enabled
 * notification listener (NowPlayingListener), so without Notification access the card simply never shows.
 */
final class NowPlayingCard extends FrameLayout {

    interface Host {
        /** Down from the card: back to the dock. */
        void onCardDown();
        /** The card appeared or went away (focus may need a new home). */
        void onCardShown(boolean shown);
        /** True while the grid or the deck covers the dock's page: the card stays faded out. */
        boolean cardsCovered();
    }

    private final Activity activity;
    private final Host host;
    private final Map<String, String> logos;
    private final float density;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ComponentName listener;
    private final ImageView art, appLogo;
    private final TextView title, subtitle, state;
    private final View progress, track;
    private final int artW, artH, barW;

    private MediaSessionManager sessions;
    private final List<MediaController> watched = new ArrayList<>();
    private MediaController shown;
    private boolean started;

    private final MediaController.Callback onChange = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState s) { refresh(); }
        @Override public void onMetadataChanged(MediaMetadata m) { refresh(); }
        @Override public void onSessionDestroyed() { refresh(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener onSessions = this::watch;
    private final Runnable tickProgress = new Runnable() {
        @Override public void run() {
            updateProgress();
            if (started) handler.postDelayed(this, 1000);
        }
    };

    NowPlayingCard(Activity activity, Host host, Map<String, String> logos) {
        super(activity);
        this.activity = activity;
        this.host = host;
        this.logos = logos;
        density = getResources().getDisplayMetrics().density;
        listener = new ComponentName(activity, NowPlayingListener.class);
        artW = dp(128);
        artH = dp(72);
        barW = dp(214);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x8C0A0A0C);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(1) / 2), 0x1FFFFFFF);
        setBackground(bg);
        setPadding(dp(12), dp(12), dp(16), dp(12));
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        setClipToPadding(false);
        setVisibility(GONE);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        art = new ImageView(activity);
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable artBg = new GradientDrawable();
        artBg.setColor(0xFF1A1A1E);
        artBg.setCornerRadius(dp(10));
        art.setBackground(artBg);
        art.setClipToOutline(true);
        row.addView(art, new LinearLayout.LayoutParams(artW, artH));

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(barW, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMarginStart(dp(14));
        row.addView(text, tlp);

        LinearLayout top = new LinearLayout(activity);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        text.addView(top);
        appLogo = new ImageView(activity);
        appLogo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        appLogo.setAlpha(0.85f);
        top.addView(appLogo, new LinearLayout.LayoutParams(dp(16), dp(12)));
        state = label(11, 0x99FFFFFF, R.font.outfit_medium);
        state.setLetterSpacing(0.16f);
        state.setAllCaps(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(dp(6));
        top.addView(state, slp);

        title = label(16, 0xFFFFFFFF, R.font.outfit_regular);
        LinearLayout.LayoutParams ttl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttl.topMargin = dp(6);
        text.addView(title, ttl);
        subtitle = label(13, 0xB3FFFFFF, R.font.outfit_regular);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stl.topMargin = dp(3);
        text.addView(subtitle, stl);

        FrameLayout bar = new FrameLayout(activity);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(barW, dp(3));
        blp.topMargin = dp(9);
        text.addView(bar, blp);
        track = new View(activity);
        track.setBackground(round(0x33FFFFFF));
        bar.addView(track, new LayoutParams(barW, dp(3)));
        progress = new View(activity);
        progress.setBackground(round(0xE6FFFFFF));
        progress.setPivotX(0);
        progress.setScaleX(0f);
        bar.addView(progress, new LayoutParams(barW, dp(3)));

        setOnFocusChangeListener((v, focused) -> {
            float s = focused ? 1.05f : 1f;
            animate().scaleX(s).scaleY(s).setDuration(focused ? 200 : 160)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            ((GradientDrawable) getBackground()).setStroke(Math.max(1, dp(1) / 2), focused ? 0x66FFFFFF : 0x1FFFFFFF);
        });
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

    private GradientDrawable round(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(2));
        return d;
    }

    // ---- sessions ----------------------------------------------------------------------------------

    void start() {
        started = true;
        try {
            sessions = activity.getSystemService(MediaSessionManager.class);
            sessions.addOnActiveSessionsChangedListener(onSessions, listener, handler);
            watch(sessions.getActiveSessions(listener));
        } catch (SecurityException notAllowed) {
            sessions = null;
            show(null);
        }
        handler.removeCallbacks(tickProgress);
        handler.post(tickProgress);
    }

    void stop() {
        started = false;
        handler.removeCallbacks(tickProgress);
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
                if (activity.getPackageName().equals(c.getPackageName())) continue;
                if (MusicWidget.PACKAGE.equals(c.getPackageName())) continue;   // the top-right widget shows it
                c.registerCallback(onChange, handler);
                watched.add(c);
            }
        }
        refresh();
    }

    /** The session to show: one that plays, else one paused with something to show, else none. */
    private void refresh() {
        MediaController pick = null;
        for (MediaController c : watched) {
            PlaybackState s = c.getPlaybackState();
            if (s == null || c.getMetadata() == null || TextUtils.isEmpty(c.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE))) continue;
            if (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING) { pick = c; break; }
            if (pick == null && s.getState() == PlaybackState.STATE_PAUSED) pick = c;
        }
        show(pick);
    }

    private void show(MediaController c) {
        shown = c;
        if (c == null) {
            if (getVisibility() == VISIBLE) {
                boolean hadFocus = hasFocus();
                animate().alpha(0f).setDuration(220).withEndAction(() -> {
                    setVisibility(GONE);
                    host.onCardShown(false);
                }).start();
                if (hadFocus) host.onCardDown();
            }
            return;
        }
        MediaMetadata m = c.getMetadata();
        title.setText(m.getString(MediaMetadata.METADATA_KEY_TITLE));
        String who = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(who)) who = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        if (TextUtils.isEmpty(who)) who = m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        subtitle.setText(who == null ? "" : who);
        subtitle.setVisibility(TextUtils.isEmpty(who) ? GONE : VISIBLE);
        Bitmap picture = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (picture == null) picture = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (picture == null) picture = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        bindArt(picture, c.getPackageName());
        PlaybackState s = c.getPlaybackState();
        boolean playing = s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
        boolean video = isVideoApp(c.getPackageName());
        state.setText(playing ? (video ? R.string.np_watching : R.string.np_playing)
                : (video ? R.string.np_continue_watching : R.string.np_paused));
        bindLogo(c.getPackageName());
        updateProgress();
        if (getVisibility() != VISIBLE) {
            setAlpha(0f);
            setVisibility(VISIBLE);
            animate().alpha(host.cardsCovered() ? 0f : 1f).setDuration(300).start();
            host.onCardShown(true);
        }
    }

    /** Square album art sits in a square; a video thumbnail fills the 16:9 frame. */
    private void bindArt(Bitmap picture, String pkg) {
        boolean square = picture != null && Math.abs(picture.getWidth() - picture.getHeight()) < picture.getWidth() / 8;
        ViewGroup.LayoutParams lp = art.getLayoutParams();
        int w = square ? artH : artW;
        if (lp.width != w) {
            lp.width = w;
            art.setLayoutParams(lp);
        }
        if (picture != null) {
            art.setImageBitmap(picture);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.setPadding(0, 0, 0, 0);
        } else {
            art.setImageResource(R.drawable.ic_now_playing);
            art.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int pad = dp(20);
            art.setPadding(pad, pad, pad, pad);
        }
    }

    private void bindLogo(String pkg) {
        Drawable logo = null;
        String spec = logos.get(pkg);
        if (spec != null) {
            int colon = spec.indexOf(':');
            String name = colon < 0 ? spec : spec.substring(0, colon);
            int id = getResources().getIdentifier(name, "drawable", activity.getPackageName());
            if (id != 0) logo = activity.getDrawable(id);
        }
        if (logo == null) {
            try {
                logo = activity.getPackageManager().getApplicationIcon(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        appLogo.setImageDrawable(logo);
        appLogo.setVisibility(logo == null ? GONE : VISIBLE);
    }

    private static boolean isVideoApp(String pkg) {
        return pkg.equals("com.google.android.youtube.tv") || pkg.equals("com.netflix.ninja")
                || pkg.equals("com.amazon.amazonvideo.livingroom") || pkg.equals("in.startv.hotstar")
                || pkg.equals("com.apple.atve.androidtv.appletv") || pkg.equals("com.crunchyroll.crunchyroid");
    }

    private void updateProgress() {
        MediaController c = shown;
        if (c == null || c.getMetadata() == null) return;
        long duration = c.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION);
        PlaybackState s = c.getPlaybackState();
        if (duration <= 0 || s == null || s.getPosition() < 0) {
            track.setVisibility(INVISIBLE);
            progress.setVisibility(INVISIBLE);
            return;
        }
        long position = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING) {
            position += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        }
        track.setVisibility(VISIBLE);
        progress.setVisibility(VISIBLE);
        progress.setScaleX(Math.max(0f, Math.min(1f, position / (float) duration)));
    }

    // ---- keys --------------------------------------------------------------------------------------

    /** The remote's media keys while Home shows: they go to the card's session, focused or not. */
    boolean mediaKey(KeyEvent event) {
        if (shown == null || getVisibility() != VISIBLE) return false;
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE && code != KeyEvent.KEYCODE_MEDIA_PLAY
                && code != KeyEvent.KEYCODE_MEDIA_PAUSE && code != KeyEvent.KEYCODE_MEDIA_NEXT
                && code != KeyEvent.KEYCODE_MEDIA_PREVIOUS) return false;
        shown.dispatchMediaButtonEvent(event);
        return true;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!down) openApp();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (down) host.onCardDown();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void openApp() {
        MediaController c = shown;
        if (c == null) return;
        try {
            if (c.getSessionActivity() != null) {
                c.getSessionActivity().send();
                return;
            }
        } catch (Exception ignored) {
        }
        PackageManager pm = activity.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(c.getPackageName());
        if (i == null) i = pm.getLaunchIntentForPackage(c.getPackageName());
        if (i != null) activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    // ---- preview -----------------------------------------------------------------------------------

    /** Previews only (mood_preview): shows a made-up track so the card can be looked at on an emulator. */
    void showSample(Bitmap picture, String sampleTitle, String sampleArtist, String pkg, boolean video) {
        title.setText(sampleTitle);
        subtitle.setText(sampleArtist);
        bindArt(picture, pkg);
        bindLogo(pkg);
        state.setText(video ? R.string.np_continue_watching : R.string.np_playing);
        track.setVisibility(VISIBLE);
        progress.setVisibility(VISIBLE);
        progress.setScaleX(0.42f);
        setVisibility(VISIBLE);
        setAlpha(host.cardsCovered() ? 0f : 1f);
        host.onCardShown(true);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
