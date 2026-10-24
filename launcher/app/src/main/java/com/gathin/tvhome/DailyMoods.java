package com.gathin.tvhome;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * The mood deck's ever-changing curations: once a day, and only while Home is on screen, "Trending in India" and
 * five more moods from a rotating list of themes (genres, Made in India, K-drama, critics' darlings, this year's
 * releases...) filled with what is popular in India on the installed apps right now (JustWatch's public catalogue).
 * Each day draws its own ten from the top forty, so the same theme comes back with different titles. Kept in the
 * launcher's files like FreshPicks; a failure keeps yesterday's moods.
 */
final class DailyMoods {

    static final String PREFIX = "daily-";
    private static final int PER_MOOD = 10, ROTATING = 5;
    /** 5: six moods a day, keyed by title; an older set is fetched again once. */
    static final int DATA = 5;

    /**
     * name, colour, a line under the name, and the JustWatch filter (genres, productionCountries, imdbScore,
     * releaseYear, objectTypes, excludeGenres; "skip" leaves out the most popular so the mood digs deeper).
     * The first is every day's; the rest take turns, five a day.
     */
    private static final String[][] THEMES = {
            {"Trending in India", "#FF5A5F", "What everyone is watching right now", "{}"},
            {"Edge of your seat", "#FF4D4D", "Thrillers that won't let go", "{\"genres\":[\"trl\",\"act\"]}"},
            {"Laugh it off", "#FFC83D", "Comedies for a light night", "{\"genres\":[\"cmy\"]}"},
            {"Mind benders", "#7C6CFF", "Sci-fi and mysteries to think about", "{\"genres\":[\"scf\",\"mys\"]}"},
            {"Feel-good night", "#FF8FB1", "Warm, easy and kind", "{\"genres\":[\"rma\",\"fml\"],\"excludeGenres\":[\"hrr\",\"crm\"]}"},
            {"Anime night", "#FF7A2F", "Big fights, bigger feelings", "{\"genres\":[\"ani\"]}"},
            {"True stories", "#4DD2FF", "Documentaries and real lives", "{\"genres\":[\"doc\",\"hst\"]}"},
            {"Crime time", "#B0B0B0", "Cops, cons and killers", "{\"genres\":[\"crm\"]}"},
            {"Spooky", "#59D98E", "Lights off, sound up", "{\"genres\":[\"hrr\"]}"},
            {"Big adventures", "#3DA5FF", "Worlds to get lost in", "{\"genres\":[\"fnt\",\"act\"]}"},
            {"Bingeable series", "#E0A060", "One more episode", "{\"genres\":[\"drm\"],\"objectTypes\":[\"SHOW\"]}"},
            {"Made in India", "#FF9933", "The best of home", "{\"productionCountries\":[\"IN\"]}"},
            {"Desi comedy", "#F7C948", "Laughs from home", "{\"productionCountries\":[\"IN\"],\"genres\":[\"cmy\"]}"},
            {"K-drama corner", "#FF6FAE", "Seoul to your sofa", "{\"productionCountries\":[\"KR\"]}"},
            {"Critics' darlings", "#E8C46B", "IMDb 8 and up", "{\"imdbScore\":{\"min\":8}}"},
            {"Hot off the press", "#5EE0C2", "Released this year and last", "{\"releaseYear\":{\"min\":%YEAR%}}"},
            {"Movie night", "#9AA7FF", "Films rated 7 and up", "{\"objectTypes\":[\"MOVIE\"],\"imdbScore\":{\"min\":7}}"},
            {"Family time", "#7FD67F", "Everyone on the sofa", "{\"genres\":[\"fml\",\"ani\"],\"excludeGenres\":[\"hrr\",\"crm\",\"war\"]}"},
            {"Hidden gems", "#C08BFF", "Rated well, talked about less", "{\"imdbScore\":{\"min\":7.5},\"skip\":15}"},
    };

    private static final String QUERY = "query P($f:TitleFilter){ popularTitles(country:IN, first:40, filter:$f){ edges{ node{ ... on MovieOrShow {"
            + " objectType content(country:IN, language:\"en\"){ title posterUrl backdrops{backdropUrl} scoring{ imdbScore }"
            + " originalReleaseYear runtime shortDescription genres{shortName} ageCertification }"
            + " offers(country:IN, platform:WEB){ monetizationType package{ shortName } standardWebURL } } } } } }";

    private static volatile boolean running;

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "daily");
    }

    /** Starts today's refresh in the background when it has not run today; onDone runs after a successful one. */
    static void refreshIfDue(Context ctx, boolean anyApp, Runnable onDone) {
        if (running) return;
        String today = LocalDate.now().toString();
        android.content.SharedPreferences prefs = ctx.getSharedPreferences("daily", Context.MODE_PRIVATE);
        if (today.equals(prefs.getString("date", "")) && prefs.getInt("data", 0) >= DATA) return;
        running = true;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                if (refresh(app, LocalDate.now(), anyApp)) {
                    app.getSharedPreferences("daily", Context.MODE_PRIVATE).edit().putString("date", today).putInt("data", DATA).apply();
                    if (onDone != null) onDone.run();
                }
            } catch (Exception ignored) {
            } finally {
                running = false;
            }
        }, "daily-moods").start();
    }

    private static boolean refresh(Context ctx, LocalDate today, boolean anyApp) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        JSONArray wanted = new JSONArray();
        for (Map.Entry<String, String> e : FreshPicks.APPS.entrySet()) {
            try {
                if (!anyApp) pm.getApplicationInfo(e.getValue(), 0);
                wanted.put(e.getKey());
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if (wanted.length() == 0) return false;
        Random r = new Random(today.toEpochDay());
        int turns = THEMES.length - 1;
        int first = (int) (today.toEpochDay() * ROTATING % turns);
        File staging = new File(ctx.getFilesDir(), "daily-new");
        FreshPicks.deleteAll(staging);
        if (!staging.mkdirs()) return false;
        JSONArray moods = new JSONArray();
        JSONObject titles = new JSONObject();
        Set<String> used = new HashSet<>();
        int n = 0;
        for (int t = 0; t <= ROTATING; t++) {
            String[] theme = t == 0 ? THEMES[0] : THEMES[1 + (first + t - 1) % turns];
            JSONObject filter = new JSONObject(theme[3].replace("%YEAR%", String.valueOf(today.getYear() - 1)));
            int skip = filter.optInt("skip", 0);
            filter.remove("skip");
            filter.put("packages", wanted);
            if (!filter.has("objectTypes")) filter.put("objectTypes", new JSONArray().put("MOVIE").put("SHOW"));
            JSONArray edges;
            try {
                edges = new JSONObject(FreshPicks.post(new JSONObject().put("query", QUERY)
                        .put("variables", new JSONObject().put("f", filter)).toString()))
                        .getJSONObject("data").getJSONObject("popularTitles").getJSONArray("edges");
            } catch (Exception e) {
                continue;   // one theme failing leaves the others
            }
            List<Integer> order = new ArrayList<>();
            for (int i = Math.min(skip, Math.max(0, edges.length() - PER_MOOD)); i < edges.length(); i++) order.add(i);
            Collections.shuffle(order, r);
            JSONArray keys = new JSONArray();
            for (int i : order) {
                if (keys.length() >= PER_MOOD) break;
                JSONObject node = edges.getJSONObject(i).getJSONObject("node");
                JSONObject content = node.optJSONObject("content");
                if (content == null || content.optString("posterUrl").isEmpty()) continue;
                JSONArray backs = content.optJSONArray("backdrops");
                if (backs == null || backs.length() == 0) continue;
                String title = content.optString("title");
                if (title.isEmpty() || !used.add(title)) continue;
                String[] watch = FreshPicks.pickOffer(node.getJSONArray("offers"));
                if (watch == null) continue;
                String key = FreshPicks.keyFor(PREFIX, title);
                try {
                    Bitmap poster = FreshPicks.fetchBitmap(FreshPicks.IMAGES + content.getString("posterUrl")
                            .replace("{profile}", "s332").replace("{format}", "jpg"), 1);
                    Bitmap scene = FreshPicks.fetchBitmap(FreshPicks.IMAGES + backs.getJSONObject(0).getString("backdropUrl")
                            .replace("{profile}", "s1440").replace("{format}", "jpg"), 1);
                    if (poster == null || scene == null) continue;
                    FreshPicks.save(Bitmap.createScaledBitmap(poster, 400, 600, true), new File(staging, key + "-poster.jpg"));
                    FreshPicks.save(FreshPicks.darkMono(scene), new File(staging, key + "-backdrop.jpg"));
                    FreshPicks.save(FreshPicks.colour(scene), new File(staging, key + "-scene.jpg"));
                } catch (Exception e) {
                    continue;
                }
                titles.put(key, FreshPicks.details(node, title).put("package", watch[0]).put("link", watch[1]));
                keys.put(key);
                n++;
            }
            if (keys.length() >= 3) moods.put(new JSONObject().put("name", theme[0]).put("color", theme[1]).put("line", theme[2]).put("titles", keys));
        }
        if (moods.length() == 0) {
            FreshPicks.deleteAll(staging);
            return false;
        }
        try (OutputStream out = new FileOutputStream(new File(staging, "daily.json"))) {
            out.write(new JSONObject().put("moods", moods).put("titles", titles).toString().getBytes(StandardCharsets.UTF_8));
        }
        File dir = dir(ctx);
        FreshPicks.deleteAll(dir);
        return staging.renameTo(dir);
    }

    /** Today's moods as {name, color, titles: [{key, title, package, link}]}, empty when there are none. */
    private static List<JSONObject> cached;

    /** NightlyCleanup: let the parsed moods go; the next caller reads the file again. */
    static synchronized void dropCache() {
        cached = null;
        cachedStamp = "";
    }
    private static String cachedStamp = "";

    /** Read once and kept until the file changes (see FreshPicks.load); callers only read what it returns. */
    static synchronized List<JSONObject> load(Context ctx) {
        File f = new File(dir(ctx), "daily.json");
        String stamp = f.isFile() ? f.lastModified() + ":" + f.length() : "";
        if (cached == null || !stamp.equals(cachedStamp)) {
            cached = read(f);
            cachedStamp = stamp;
        }
        return cached;
    }

    private static List<JSONObject> read(File f) {
        List<JSONObject> out = new ArrayList<>();
        if (!f.isFile()) return out;
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            for (int k; (k = in.read(chunk)) > 0; ) buf.write(chunk, 0, k);
            JSONObject json = new JSONObject(buf.toString("UTF-8"));
            JSONObject titles = json.getJSONObject("titles");
            JSONArray moods = json.getJSONArray("moods");
            for (int i = 0; i < moods.length(); i++) {
                JSONObject m = moods.getJSONObject(i);
                JSONArray keys = m.getJSONArray("titles");
                JSONArray full = new JSONArray();
                for (int k = 0; k < keys.length(); k++) {
                    String key = keys.getString(k);
                    full.put(new JSONObject(titles.getJSONObject(key).toString()).put("key", key));
                }
                out.add(new JSONObject().put("name", m.getString("name")).put("color", m.getString("color"))
                        .put("line", m.optString("line")).put("titles", full));
            }
        } catch (Exception ignored) {
        }
        return out;
    }
}
