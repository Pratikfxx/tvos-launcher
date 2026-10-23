package com.gathin.tvhome;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * minimal_home's weekly fresh picks for the mood deck: once a week (on Sunday, or when the last batch is a week
 * old) and only while Home is on screen, the past week's new arrivals in India on the installed streaming apps,
 * from JustWatch's public catalogue. The eight most popular keep a poster and a darkened black-and-white scene in
 * the launcher's files and lead the deck as "Fresh this week". A failure keeps last week's picks.
 */
final class FreshPicks {

    static final String PREFIX = "fresh-";
    private static final String API = "https://apis.justwatch.com/graphql";
    private static final String IMAGES = "https://images.justwatch.com";
    private static final int KEEP = 8;
    /** JustWatch package to the TV app that plays it, in order of preference. */
    private static final Map<String, String> APPS = new LinkedHashMap<>();
    static {
        APPS.put("nfx", "com.netflix.ninja");
        APPS.put("prv", "com.amazon.amazonvideo.livingroom");
        APPS.put("jhs", "in.startv.hotstar");
        APPS.put("cru", "com.crunchyroll.crunchyroid");
        APPS.put("atp", "com.apple.atve.androidtv.appletv");
    }
    private static final String QUERY = "query N($d:Date!,$p:[String!]){ newTitles(country:IN, date:$d, first:15,"
            + " filter:{packages:$p, objectTypes:[MOVIE,SHOW]}, pageType:NEW){ edges{ node{ ... on MovieOrShow {"
            + " content(country:IN, language:\"en\"){ title posterUrl backdrops{backdropUrl} scoring{ tmdbPopularity } }"
            + " offers(country:IN, platform:WEB){ monetizationType package{ shortName } standardWebURL } } } } } }";

    private static volatile boolean running;

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "fresh");
    }

    /** Starts a refresh in the background when one is due; onDone runs on that thread after a successful one. */
    static void refreshIfDue(Context ctx, boolean anyApp, Runnable onDone) {
        if (running) return;
        LocalDate today = LocalDate.now();
        String last = ctx.getSharedPreferences("fresh", Context.MODE_PRIVATE).getString("date", "");
        boolean due = last.isEmpty();
        if (!due) {
            LocalDate then = LocalDate.parse(last);
            due = !then.plusDays(7).isAfter(today) || (today.getDayOfWeek() == DayOfWeek.SUNDAY && !then.equals(today));
        }
        if (!due) return;
        running = true;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                if (refresh(app, today, anyApp)) {
                    app.getSharedPreferences("fresh", Context.MODE_PRIVATE).edit().putString("date", today.toString()).apply();
                    if (onDone != null) onDone.run();
                }
            } catch (Exception ignored) {
                // Keep last week's picks; try again next time Home comes back.
            } finally {
                running = false;
            }
        }, "fresh-picks").start();
    }

    /** anyApp: previews only, every app counts as installed. */
    private static boolean refresh(Context ctx, LocalDate today, boolean anyApp) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        JSONArray wanted = new JSONArray();
        for (Map.Entry<String, String> e : APPS.entrySet()) {
            try {
                if (!anyApp) pm.getApplicationInfo(e.getValue(), 0);
                wanted.put(e.getKey());
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }
        if (wanted.length() == 0) return false;
        // The past week, one day at a time, best first.
        Map<String, JSONObject> byTitle = new HashMap<>();
        Map<String, Double> popularity = new HashMap<>();
        for (int d = 0; d < 7; d++) {
            JSONObject vars = new JSONObject().put("d", today.minusDays(d).toString()).put("p", wanted);
            JSONObject body = new JSONObject().put("query", QUERY).put("variables", vars);
            JSONArray edges = new JSONObject(post(body.toString())).getJSONObject("data")
                    .getJSONObject("newTitles").getJSONArray("edges");
            for (int i = 0; i < edges.length(); i++) {
                JSONObject node = edges.getJSONObject(i).getJSONObject("node");
                JSONObject content = node.optJSONObject("content");
                if (content == null || content.optString("posterUrl").isEmpty()) continue;
                JSONArray backs = content.optJSONArray("backdrops");
                if (backs == null || backs.length() == 0) continue;
                String title = content.optString("title");
                if (title.isEmpty() || byTitle.containsKey(title)) continue;
                JSONObject scoring = content.optJSONObject("scoring");
                byTitle.put(title, node);
                popularity.put(title, scoring != null ? scoring.optDouble("tmdbPopularity", 0) : 0);
            }
        }
        List<String> titles = new ArrayList<>(byTitle.keySet());
        titles.sort((a, b) -> Double.compare(popularity.get(b), popularity.get(a)));

        File dir = dir(ctx);
        File staging = new File(ctx.getFilesDir(), "fresh-new");
        deleteAll(staging);
        if (!staging.mkdirs()) return false;
        JSONObject outTitles = new JSONObject();
        JSONArray keys = new JSONArray();
        for (String title : titles) {
            if (keys.length() >= KEEP) break;
            JSONObject node = byTitle.get(title);
            String[] watch = pickOffer(node.getJSONArray("offers"));
            if (watch == null) continue;
            JSONObject content = node.getJSONObject("content");
            String key = PREFIX + keys.length();
            try {
                Bitmap poster = fetchBitmap(IMAGES + content.getString("posterUrl").replace("{profile}", "s332").replace("{format}", "jpg"), 1);
                Bitmap scene = fetchBitmap(IMAGES + content.getJSONArray("backdrops").getJSONObject(0).getString("backdropUrl")
                        .replace("{profile}", "s1440").replace("{format}", "jpg"), 1);
                if (poster == null || scene == null) continue;
                save(Bitmap.createScaledBitmap(poster, 400, 600, true), new File(staging, key + "-poster.jpg"));
                save(darkMono(scene), new File(staging, key + "-backdrop.jpg"));
            } catch (Exception e) {
                continue;
            }
            outTitles.put(key, new JSONObject().put("title", title).put("package", watch[0]).put("link", watch[1]));
            keys.put(key);
        }
        if (keys.length() < 3) {
            deleteAll(staging);
            return false;
        }
        JSONObject json = new JSONObject().put("titles", outTitles).put("keys", keys);
        try (OutputStream out = new FileOutputStream(new File(staging, "fresh.json"))) {
            out.write(json.toString().getBytes(StandardCharsets.UTF_8));
        }
        deleteAll(dir);
        return staging.renameTo(dir);
    }

    /** The first offer, in app preference order, that streams it (subscription or with ads): {package, link}. */
    private static String[] pickOffer(JSONArray offers) throws Exception {
        for (Map.Entry<String, String> app : APPS.entrySet()) {
            for (int i = 0; i < offers.length(); i++) {
                JSONObject o = offers.getJSONObject(i);
                String type = o.optString("monetizationType");
                if (!type.equals("FLATRATE") && !type.equals("ADS") && !type.equals("FREE")) continue;
                if (app.getKey().equals(o.getJSONObject("package").optString("shortName"))) {
                    return new String[]{app.getValue(), o.optString("standardWebURL")};
                }
            }
        }
        return null;
    }

    /** The scene behind the deck: black and white, darkened, 1280x720. */
    private static Bitmap darkMono(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        ColorMatrix m = new ColorMatrix();
        m.setSaturation(0f);
        ColorMatrix dim = new ColorMatrix();
        dim.setScale(0.55f, 0.55f, 0.55f, 1f);
        m.postConcat(dim);
        Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new ColorMatrixColorFilter(m));
        float scale = Math.max(1280f / src.getWidth(), 720f / src.getHeight());
        float w = src.getWidth() * scale, h = src.getHeight() * scale;
        c.translate((1280 - w) / 2f, (720 - h) / 2f);
        c.scale(scale, scale);
        c.drawBitmap(src, 0, 0, p);
        return out;
    }

    private static void save(Bitmap b, File f) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.JPEG, 88, out);
        }
    }

    private static Bitmap fetchBitmap(String url, int sample) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        try (InputStream in = c.getInputStream()) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            return BitmapFactory.decodeStream(in, null, o);
        } finally {
            c.disconnect();
        }
    }

    private static String post(String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(API).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = c.getOutputStream()) {
            out.write(body.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream in = c.getInputStream(); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            for (int n; (n = in.read(chunk)) > 0; ) buf.write(chunk, 0, n);
            return buf.toString("UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static void deleteAll(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteAll(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---- for the deck ------------------------------------------------------------------------------

    /** This week's picks as {key -> {title, package, link}} in order, empty when there are none. */
    static LinkedHashMap<String, JSONObject> load(Context ctx) {
        LinkedHashMap<String, JSONObject> out = new LinkedHashMap<>();
        File f = new File(dir(ctx), "fresh.json");
        if (!f.isFile()) return out;
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream buf = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            for (int n; (n = in.read(chunk)) > 0; ) buf.write(chunk, 0, n);
            JSONObject json = new JSONObject(buf.toString("UTF-8"));
            JSONObject titles = json.getJSONObject("titles");
            JSONArray keys = json.getJSONArray("keys");
            for (int i = 0; i < keys.length(); i++) out.put(keys.getString(i), titles.getJSONObject(keys.getString(i)));
        } catch (Exception ignored) {
        }
        return out;
    }

    /** A deck image: a fresh pick's from the files, anything else from the bundled assets. kind: posters or backdrops. */
    static InputStream open(Context ctx, String kind, String key) throws Exception {
        if (key.startsWith(PREFIX)) {
            return new FileInputStream(new File(dir(ctx), key + (kind.equals("posters") ? "-poster.jpg" : "-backdrop.jpg")));
        }
        return ctx.getAssets().open("moods/" + kind + "/" + key + ".jpg");
    }
}
