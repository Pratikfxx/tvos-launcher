package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * minimal_home's cricket alerts (cricket_alerts): over whatever is on screen, a short banner when a followed match
 * (cricket_follow) starts, a wicket falls, a break starts or play resumes, and when it ends. An alarm checks ESPN's
 * score panel every 3 minutes while such a match is on (every 30 at stumps, every 15 before one starts) and stops
 * once none is; Home arms it again whenever it comes back. The banner is the Home screen helper's overlay when that
 * is on, else a plain toast.
 */
public final class CricketAlerts extends BroadcastReceiver {

    private static final String SCORES = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel?lang=en&region=in";
    private static final String ACTION = "com.gathin.tvhome.CRICKET_CHECK";
    private static final long LIVE_MS = 3 * 60_000L, BREAK_MS = 30 * 60_000L, SOON_MS = 15 * 60_000L;
    private static final Pattern SCORE = Pattern.compile("^(\\d+)(?:/(\\d+))?");

    /** Home came back: check soon (the receiver keeps itself going while a followed match is on). */
    static void arm(Context ctx, long inMs) {
        AlarmManager alarms = ctx.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        // A window, not a plain set(): Android may hold an inexact alarm for minutes, and a wicket banner that late
        // is stale. At most 30 seconds late, and still no exact-alarm permission needed.
        alarms.setWindow(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + inMs, 30_000L, pending(ctx));
    }

    private static PendingIntent pending(Context ctx) {
        Intent i = new Intent(ctx, CricketAlerts.class).setAction(ACTION);
        return PendingIntent.getBroadcast(ctx, 7, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        new Thread(() -> {
            try {
                check(app);
            } finally {
                result.finish();
            }
        }, "cricket-alerts").start();
    }

    private static void check(Context ctx) {
        Config cfg = Config.load(ctx);
        if (!cfg.cricketAlerts || cfg.cricketFollow.isEmpty()) return;
        String body = get(SCORES);
        if (body == null) {
            arm(ctx, LIVE_MS);   // try again; a match may still be on
            return;
        }
        SharedPreferences seen = ctx.getSharedPreferences("cricket_alerts", Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = seen.edit();
        long next = 0;
        List<String[]> banners = new ArrayList<>();
        try {
            JSONArray scores = new JSONObject(body).getJSONArray("scores");
            for (int i = 0; i < scores.length(); i++) {
                JSONObject block = scores.getJSONObject(i);
                JSONArray leagues = block.optJSONArray("leagues");
                String league = leagues != null && leagues.length() > 0 ? leagues.getJSONObject(0).optString("name") : "";
                JSONArray events = block.optJSONArray("events");
                for (int k = 0; events != null && k < events.length(); k++) {
                    JSONObject e = events.getJSONObject(k);
                    JSONObject status = e.getJSONObject("status");
                    String state = status.getJSONObject("type").optString("state");
                    String pause = Sports.breakName(status.getJSONObject("type").optString("description"));
                    JSONArray teams = e.getJSONArray("competitions").getJSONObject(0).getJSONArray("competitors");
                    List<String> abbrs = new ArrayList<>(), scoreText = new ArrayList<>();
                    StringBuilder wickets = new StringBuilder();
                    for (int t = 0; t < teams.length(); t++) {
                        JSONObject team = teams.getJSONObject(t);
                        String abbr = team.getJSONObject("team").optString("abbreviation");
                        String score = team.optString("score").trim();
                        abbrs.add(abbr);
                        scoreText.add(score.isEmpty() ? abbr : abbr + " " + short_(score));
                        Matcher m = SCORE.matcher(score);
                        wickets.append(m.find() ? (m.group(2) != null ? m.group(2) : "10") : "-").append(',');
                    }
                    if (!follows(abbrs, league, cfg.cricketFollow)) continue;
                    String id = e.optString("id");
                    String now = state + "|" + (pause == null ? "" : pause) + "|" + wickets;
                    String was = seen.getString(id, null);
                    String line = String.join("  ·  ", scoreText);
                    if (was != null && !was.equals(now)) {
                        String[] old = was.split("\\|", -1);
                        if ("pre".equals(old[0]) && "in".equals(state)) {
                            banners.add(new String[]{"Match started", String.join(" v ", abbrs)});
                        } else if ("in".equals(old[0]) && "post".equals(state)) {
                            banners.add(new String[]{"Result", status.optString("summary", line)});
                        } else if ("in".equals(state)) {
                            if (old.length > 2 && moreWickets(old[2], wickets.toString())) {
                                banners.add(new String[]{"Wicket!", line});
                            } else if (pause != null && old[1].isEmpty()) {
                                banners.add(new String[]{pause, line});
                            } else if (pause == null && old.length > 1 && !old[1].isEmpty()) {
                                banners.add(new String[]{"Play resumes", line});
                            }
                        }
                    }
                    edit.putString(id, now);
                    if ("in".equals(state)) next = next == 0 ? (pause != null ? BREAK_MS : LIVE_MS) : Math.min(next, pause != null ? BREAK_MS : LIVE_MS);
                    else if ("pre".equals(state)) next = next == 0 ? SOON_MS : Math.min(next, SOON_MS);
                }
            }
        } catch (Exception ignored) {
        }
        edit.apply();
        if (next > 0) arm(ctx, next);
        if (banners.isEmpty()) return;
        new Handler(Looper.getMainLooper()).post(() -> {
            for (String[] b : banners) show(ctx, b[0], b[1]);
        });
    }

    /** The helper's banner over any app, or a toast when the helper is off. */
    private static void show(Context ctx, String title, String text) {
        if (!SleepService.banner(title, text)) Toast.makeText(ctx, title + "   " + text, Toast.LENGTH_LONG).show();
    }

    /** "113/4 (18.2 ov)" from ESPN's "113/4 (18.2/20 ov, target 181)". */
    private static String short_(String score) {
        return score.replaceAll("\\((\\d+(?:\\.\\d)?)(?:/\\d+)?\\s*ov.*\\)", "($1 ov)").replaceAll("\\s+", " ").trim();
    }

    private static boolean moreWickets(String before, String now) {
        String[] a = before.split(","), b = now.split(",");
        for (int i = 0; i < Math.min(a.length, b.length); i++) {
            try {
                if (!a[i].equals("-") && !b[i].equals("-") && Integer.parseInt(b[i]) > Integer.parseInt(a[i])) return true;
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    private static boolean follows(List<String> abbrs, String league, List<String> follow) {
        String l = league.toLowerCase(Locale.ROOT);
        for (String f : follow) {
            String want = f.trim();
            if (want.isEmpty()) continue;
            if (want.length() > 3 && l.contains(want.toLowerCase(Locale.ROOT))) return true;
            for (String a : abbrs) {
                if (a.equalsIgnoreCase(want) || a.toUpperCase(Locale.ROOT).startsWith(want.toUpperCase(Locale.ROOT) + "-")) return true;
            }
        }
        return false;
    }

    private static String get(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                for (int n; (n = in.read(chunk)) > 0; ) buf.write(chunk, 0, n);
                return buf.toString("UTF-8");
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
