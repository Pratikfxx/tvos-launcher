package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discover's Sports page data: cricket from ESPN's public score panel (the teams in cricket_follow first, then other
 * live games) and the next Formula 1 weekend with the top of the drivers' table from the Jolpica (Ergast) API.
 * Fetched only while the page shows, on a background thread, and cached for a few minutes.
 */
final class Sports {

    private static final String CRICKET = "https://site.web.api.espn.com/apis/site/v2/sports/cricket/scorepanel?lang=en&region=in";
    private static final String F1_NEXT = "https://api.jolpi.ca/ergast/f1/current/next.json";
    private static final String F1_TABLE = "https://api.jolpi.ca/ergast/f1/current/driverStandings.json";
    private static final long CRICKET_MS = 3 * 60_000L, F1_MS = 6 * 60 * 60_000L;
    private static final Pattern SCORE = Pattern.compile("^(\\S+)\\s*\\(([\\d.]+)(?:/\\d+)?\\s*ov.*$");

    static final class Team {
        final String abbr, name, score;

        Team(String abbr, String name, String score) {
            this.abbr = abbr;
            this.name = name;
            this.score = score;
        }
    }

    static final class Match {
        final String league, state, summary;
        final List<Team> teams;
        final boolean followed;

        /** ESPN's status line ("Stumps", "Tea", "Live"); a break keeps state "in" but nobody is playing. */
        String status = "";

        Match(String league, String state, String summary, List<Team> teams, boolean followed) {
            this.league = league;
            this.state = state;
            this.summary = summary;
            this.teams = teams;
            this.followed = followed;
        }

        /** Play is on now: in progress and not at a break (stumps, lunch, tea, rain...). */
        boolean live() {
            return "in".equals(state) && breakName(status) == null;
        }
    }

    static final class Session {
        final String name;
        final Instant start;

        Session(String name, Instant start) {
            this.name = name;
            this.start = start;
        }
    }

    static final class Race {
        final String name, place;
        final List<Session> sessions;
        final List<String> table;

        Race(String name, String place, List<Session> sessions, List<String> table) {
            this.name = name;
            this.place = place;
            this.sessions = sessions;
            this.table = table;
        }
    }

    private static List<Match> matches;
    private static Race race;
    private static long matchesAt, raceAt;

    static List<Match> cachedMatches() {
        return matches;
    }

    static Race cachedRace() {
        return race;
    }

    /** True when either part is stale; the caller then runs refresh() off the main thread. */
    static boolean due(long now) {
        return matches == null || now - matchesAt > CRICKET_MS || race == null || now - raceAt > F1_MS;
    }

    static void refresh(long now, List<String> follow) {
        if (matches == null || now - matchesAt > CRICKET_MS) {
            List<Match> m = cricket(get(CRICKET), follow);
            if (m != null) {
                matches = m;
                matchesAt = now;
            }
        }
        if (race == null || now - raceAt > F1_MS) {
            Race r = f1(get(F1_NEXT), get(F1_TABLE));
            if (r != null) {
                race = r;
                raceAt = now;
            }
        }
    }

    /**
     * A break in a game ESPN still calls in progress ("Stumps", "Lunch", "Tea", "Drinks", "Innings break", rain or
     * bad light, a delay): its own words, or null when play is on.
     */
    static String breakName(String description) {
        if (description == null) return null;
        String d = description.toLowerCase(java.util.Locale.ROOT);
        for (String b : new String[]{"stumps", "lunch", "tea", "dinner", "drinks", "innings break", "rain", "bad light",
                "delay", "interrupt", "wet outfield", "break"}) {
            if (d.contains(b)) return description.trim();
        }
        return null;
    }

    /** Followed games first (live before the rest), then other live games; at most eight. */
    static List<Match> cricket(String json, List<String> follow) {
        if (json == null) return null;
        try {
            List<Match> mine = new ArrayList<>(), live = new ArrayList<>();
            JSONArray scores = new JSONObject(json).getJSONArray("scores");
            for (int i = 0; i < scores.length(); i++) {
                JSONObject block = scores.getJSONObject(i);
                JSONArray leagues = block.optJSONArray("leagues");
                String league = leagues != null && leagues.length() > 0 ? leagues.getJSONObject(0).optString("name") : "";
                JSONArray events = block.optJSONArray("events");
                if (events == null) continue;
                for (int k = 0; k < events.length(); k++) {
                    JSONObject e = events.getJSONObject(k);
                    JSONObject status = e.getJSONObject("status");
                    String state = status.getJSONObject("type").optString("state");
                    JSONArray comp = e.getJSONArray("competitions").getJSONObject(0).getJSONArray("competitors");
                    List<Team> teams = new ArrayList<>();
                    List<String> abbrs = new ArrayList<>();
                    for (int t = 0; t < comp.length(); t++) {
                        JSONObject c = comp.getJSONObject(t);
                        JSONObject info = c.getJSONObject("team");
                        String abbr = info.optString("abbreviation");
                        String score = c.optString("score").trim();
                        Matcher m = SCORE.matcher(score);
                        if (m.matches()) score = m.group(1) + "  (" + m.group(2) + " ov)";
                        abbrs.add(abbr);
                        teams.add(new Team(abbr, info.optString("displayName", abbr), score));
                    }
                    boolean followed = follows(abbrs, league, follow);
                    Match match = new Match(league, state, status.optString("summary"), teams, followed);
                    match.status = status.getJSONObject("type").optString("description");
                    if ("in".equals(state) && breakName(match.status) != null && !status.optString("session").isEmpty()) {
                        match.status = match.status + "  \u00B7  " + status.optString("session").trim();
                    }
                    if (followed) mine.add(match);
                    else if ("in".equals(state) && teams.size() == 2 && !teams.get(0).score.isEmpty()) live.add(match);
                }
            }
            List<Match> out = new ArrayList<>();
            for (Match m : mine) if (m.live()) out.add(m);
            for (Match m : mine) if (!m.live()) out.add(m);
            out.addAll(live);
            return out.size() > 8 ? new ArrayList<>(out.subList(0, 8)) : out;
        } catch (Exception e) {
            return null;
        }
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

    static Race f1(String next, String table) {
        if (next == null) return null;
        try {
            JSONArray races = new JSONObject(next).getJSONObject("MRData").getJSONObject("RaceTable").getJSONArray("Races");
            if (races.length() == 0) return null;
            JSONObject r = races.getJSONObject(0);
            List<Session> sessions = new ArrayList<>();
            String[][] parts = {{"FirstPractice", "Practice 1"}, {"SecondPractice", "Practice 2"}, {"ThirdPractice", "Practice 3"},
                    {"SprintQualifying", "Sprint qualifying"}, {"Sprint", "Sprint"}, {"Qualifying", "Qualifying"}};
            for (String[] p : parts) {
                JSONObject s = r.optJSONObject(p[0]);
                if (s != null && s.has("time")) sessions.add(new Session(p[1], Instant.parse(s.getString("date") + "T" + s.getString("time"))));
            }
            if (r.has("time")) sessions.add(new Session("Race", Instant.parse(r.getString("date") + "T" + r.getString("time"))));
            sessions.sort((a, b) -> a.start.compareTo(b.start));
            JSONObject loc = r.getJSONObject("Circuit").getJSONObject("Location");
            List<String> top = new ArrayList<>();
            if (table != null) {
                JSONArray lists = new JSONObject(table).getJSONObject("MRData").getJSONObject("StandingsTable").getJSONArray("StandingsLists");
                if (lists.length() > 0) {
                    JSONArray ds = lists.getJSONObject(0).getJSONArray("DriverStandings");
                    for (int i = 0; i < Math.min(5, ds.length()); i++) {
                        JSONObject d = ds.getJSONObject(i);
                        top.add(d.optString("position") + "  " + d.getJSONObject("Driver").optString("familyName") + "  " + d.optString("points"));
                    }
                }
            }
            return new Race(r.optString("raceName"), loc.optString("locality") + ", " + loc.optString("country"), sessions, top);
        } catch (Exception e) {
            return null;
        }
    }

    private static String get(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android TV)");
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                for (int k; (k = in.read(chunk)) > 0; ) buf.write(chunk, 0, k);
                return buf.toString("UTF-8");
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
