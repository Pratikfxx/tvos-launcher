package com.gathin.tvhome;

import android.app.Activity;
import android.content.ComponentName;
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
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * minimal_home's quiet lines under the clock: the song playing on the TV, and a live cricket score for the teams
 * and competitions in cricket_follow. Both only ask while Home is on screen (start/stop), and each line is gone
 * whenever it has nothing to say.
 */
final class StatusLines {

    private static final String SCORES = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel?lang=en&region=in";
    private static final long LIVE_EVERY_MS = 3 * 60_000L, IDLE_EVERY_MS = 20 * 60_000L, RETRY_MS = 5 * 60_000L;
    private static final Pattern SCORE = Pattern.compile("^(\\S+)\\s*\\(([\\d.]+)(?:/\\d+)?\\s*ov.*$");

    private final Activity activity;
    private final List<String> follow;
    private final boolean nowPlayingOn;
    private final TextView cricket, music;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private long cricketAskedAt, cricketEvery = IDLE_EVERY_MS;
    private boolean started;
    /** Match day: the live match goes to the card above the dock instead of the line; null keeps the line. */
    private final java.util.function.Consumer<MatchCard.Match> matchSink;

    private MediaSessionManager sessions;
    private final ComponentName listener;
    private final List<MediaController> watched = new ArrayList<>();
    private final MediaController.Callback onChange = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { showMusic(); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { showMusic(); }
    };
    private final MediaSessionManager.OnActiveSessionsChangedListener onSessions = this::watch;

    StatusLines(Activity activity, LinearLayout into, List<String> follow, boolean nowPlaying,
                java.util.function.Consumer<MatchCard.Match> matchSink) {
        this.activity = activity;
        this.matchSink = matchSink;
        this.follow = follow;
        this.nowPlayingOn = nowPlaying;
        listener = new ComponentName(activity, NowPlayingListener.class);
        music = line(into, R.drawable.ic_now_playing);
        cricket = line(into, R.drawable.ic_cricket);
    }

    private TextView line(LinearLayout into, int icon) {
        float density = activity.getResources().getDisplayMetrics().density;
        TextView t = new TextView(activity);
        t.setTextColor(0xD9FFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        t.setTypeface(activity.getResources().getFont(R.font.outfit_regular));
        t.setLetterSpacing(0.02f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setMaxWidth(Math.round(520 * density));
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
        t.setCompoundDrawablePadding(Math.round(8 * density));
        t.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Math.round(8 * density);
        into.addView(t, lp);
        return t;
    }

    /** Home is on screen: listen for music, and ask for the score if it is due. */
    void start() {
        started = true;
        if (nowPlayingOn) {
            try {
                sessions = activity.getSystemService(MediaSessionManager.class);
                sessions.addOnActiveSessionsChangedListener(onSessions, listener, handler);
                watch(sessions.getActiveSessions(listener));
            } catch (SecurityException notAllowed) {
                // Notification access is off: no now-playing line.
                sessions = null;
                music.setVisibility(View.GONE);
            }
        }
        tick();
    }

    /** Home is gone: stop listening; the next start() picks up from here. */
    void stop() {
        started = false;
        if (sessions != null) {
            sessions.removeOnActiveSessionsChangedListener(onSessions);
            sessions = null;
        }
        for (MediaController c : watched) c.unregisterCallback(onChange);
        watched.clear();
    }

    /** Once a minute while Home shows (MainActivity's minute tick), and on start. */
    void tick() {
        if (!started || follow.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        if (cricketAskedAt != 0 && now - cricketAskedAt < cricketEvery) return;
        cricketAskedAt = now;
        new Thread(this::fetchCricket, "cricket").start();
    }

    // ---- now playing -------------------------------------------------------------------------------

    private void watch(List<MediaController> controllers) {
        for (MediaController c : watched) c.unregisterCallback(onChange);
        watched.clear();
        if (controllers != null) {
            for (MediaController c : controllers) {
                c.registerCallback(onChange, handler);
                watched.add(c);
            }
        }
        showMusic();
    }

    private void showMusic() {
        String text = null;
        for (MediaController c : watched) {
            PlaybackState state = c.getPlaybackState();
            MediaMetadata meta = c.getMetadata();
            if (state == null || state.getState() != PlaybackState.STATE_PLAYING || meta == null) continue;
            String title = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if (TextUtils.isEmpty(artist)) artist = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
            if (TextUtils.isEmpty(title)) continue;
            text = TextUtils.isEmpty(artist) ? title : title + "  ·  " + artist;
            break;
        }
        setLine(music, text);
    }

    // ---- cricket -----------------------------------------------------------------------------------

    private void fetchCricket() {
        String line = null;
        MatchCard.Match match = null;
        boolean ok = true;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(SCORES).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            StringBuilder body = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                for (String s; (s = r.readLine()) != null; ) body.append(s);
            }
            JSONObject root = new JSONObject(body.toString());
            line = liveLine(root);
            if (matchSink != null) match = liveMatch(root);
        } catch (Exception e) {
            ok = false;
        } finally {
            if (c != null) c.disconnect();
        }
        boolean failed = !ok;
        String text = line;
        MatchCard.Match live = match;
        handler.post(() -> {
            if (failed) {
                // Try again sooner, and keep whatever was showing.
                cricketAskedAt = SystemClock.elapsedRealtime() - cricketEvery + RETRY_MS;
                return;
            }
            cricketEvery = text != null ? LIVE_EVERY_MS : IDLE_EVERY_MS;
            if (matchSink != null) {
                matchSink.accept(live);
                setLine(cricket, null);
            } else {
                setLine(cricket, text);
            }
        });
    }

    /** The first live match that involves something in cricket_follow, as "IND 145/3 (18.2 ov)  ·  AUS 168", or null. */
    private String liveLine(JSONObject root) throws Exception {
        JSONArray scores = root.getJSONArray("scores");
        for (int i = 0; i < scores.length(); i++) {
            JSONObject block = scores.getJSONObject(i);
            JSONArray leagues = block.optJSONArray("leagues");
            String league = leagues != null && leagues.length() > 0 ? leagues.getJSONObject(0).optString("name") : "";
            JSONArray events = block.optJSONArray("events");
            if (events == null) continue;
            for (int k = 0; k < events.length(); k++) {
                JSONObject e = events.getJSONObject(k);
                if (!"in".equals(e.getJSONObject("status").getJSONObject("type").optString("state"))) continue;
                JSONArray teams = e.getJSONArray("competitions").getJSONObject(0).getJSONArray("competitors");
                List<String> abbrs = new ArrayList<>();
                List<String> parts = new ArrayList<>();
                for (int t = 0; t < teams.length(); t++) {
                    JSONObject team = teams.getJSONObject(t);
                    String abbr = team.getJSONObject("team").optString("abbreviation");
                    abbrs.add(abbr);
                    String score = team.optString("score").trim();
                    Matcher m = SCORE.matcher(score);
                    if (m.matches()) score = m.group(1) + " (" + m.group(2) + " ov)";
                    parts.add(score.isEmpty() ? abbr : abbr + " " + score);
                }
                if (follows(abbrs, league)) return TextUtils.join("  ·  ", parts);
            }
        }
        return null;
    }

    /** The same live match as liveLine, with what the match-day card shows. */
    private MatchCard.Match liveMatch(JSONObject root) throws Exception {
        JSONArray scores = root.getJSONArray("scores");
        for (int i = 0; i < scores.length(); i++) {
            JSONObject block = scores.getJSONObject(i);
            JSONArray leagues = block.optJSONArray("leagues");
            String league = leagues != null && leagues.length() > 0 ? leagues.getJSONObject(0).optString("name") : "";
            JSONArray events = block.optJSONArray("events");
            if (events == null) continue;
            for (int k = 0; k < events.length(); k++) {
                JSONObject e = events.getJSONObject(k);
                JSONObject status = e.getJSONObject("status");
                if (!"in".equals(status.getJSONObject("type").optString("state"))) continue;
                JSONObject comp = e.getJSONArray("competitions").getJSONObject(0);
                JSONArray teams = comp.getJSONArray("competitors");
                List<String> abbrs = new ArrayList<>();
                List<MatchCard.Team> out = new ArrayList<>();
                for (int t = 0; t < teams.length(); t++) {
                    JSONObject team = teams.getJSONObject(t);
                    JSONObject info = team.getJSONObject("team");
                    String abbr = info.optString("abbreviation");
                    abbrs.add(abbr);
                    String score = team.optString("score").trim();
                    Matcher m = SCORE.matcher(score);
                    if (m.matches()) score = m.group(1) + "  (" + m.group(2) + " ov)";
                    boolean batting = false;
                    JSONArray lines = team.optJSONArray("linescores");
                    if (lines != null && lines.length() > 0) batting = lines.getJSONObject(lines.length() - 1).optBoolean("isBatting");
                    out.add(new MatchCard.Team(abbr, info.optString("displayName"), score, batting));
                }
                if (!follows(abbrs, league)) continue;
                JSONObject cls = comp.optJSONObject("class");
                String kind = cls != null ? cls.optString("eventType") : "";
                String session = status.optString("session").replaceAll("\\s+", " ").trim();
                String pause = Sports.breakName(status.getJSONObject("type").optString("description"));
                StringBuilder kicker = new StringBuilder(pause != null ? pause : activity.getString(R.string.match_live));
                if (!kind.isEmpty()) kicker.append("  \u00B7  ").append(kind);
                if (!session.isEmpty()) kicker.append("  \u00B7  ").append(session);
                else if (!league.isEmpty()) kicker.append("  \u00B7  ").append(league);
                MatchCard.Match match = new MatchCard.Match(kicker.toString(), status.optString("summary"), out);
                if (pause != null) match.paused = session.isEmpty() ? pause : pause + "  \u00B7  " + session;
                return match;
            }
        }
        return null;
    }

    private boolean follows(List<String> abbrs, String league) {
        String l = league.toLowerCase(Locale.ROOT);
        for (String f : follow) {
            String want = f.trim();
            if (want.isEmpty()) continue;
            if (l.contains(want.toLowerCase(Locale.ROOT)) && want.length() > 3) return true;
            for (String a : abbrs) if (a.equalsIgnoreCase(want) || a.toUpperCase(Locale.ROOT).startsWith(want.toUpperCase(Locale.ROOT) + "-")) return true;
        }
        return false;
    }

    private void setLine(TextView line, String text) {
        if (text == null) {
            if (line.getVisibility() == View.VISIBLE) {
                line.animate().alpha(0f).setDuration(200).withEndAction(() -> line.setVisibility(View.GONE)).start();
            }
            return;
        }
        boolean was = line.getVisibility() == View.VISIBLE;
        line.setText(text);
        if (!was) {
            line.setAlpha(0f);
            line.setVisibility(View.VISIBLE);
            line.animate().alpha(1f).setDuration(300).start();
        }
    }
}
