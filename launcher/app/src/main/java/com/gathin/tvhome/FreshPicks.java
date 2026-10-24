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
    static final String IMAGES = "https://images.justwatch.com";
    private static final int KEEP = 8;
    /** JustWatch package to the TV app that plays it, in order of preference. */
    static final Map<String, String> APPS = new LinkedHashMap<>();
    static {
        APPS.put("nfx", "com.netflix.ninja");
        APPS.put("prv", "com.amazon.amazonvideo.livingroom");
        APPS.put("jhs", "in.startv.hotstar");
        APPS.put("cru", "com.crunchyroll.crunchyroid");
        APPS.put("cra", "com.crunchyroll.crunchyroid");   // JustWatch India lists Crunchyroll under both
        APPS.put("atp", "com.apple.atve.androidtv.appletv");
    }
    private static final String QUERY = "query N($d:Date!,$p:[String!]){ newTitles(country:IN, date:$d, first:15,"
            + " filter:{packages:$p, objectTypes:[MOVIE,SHOW]}, pageType:NEW){ edges{ node{ ... on MovieOrShow {"
            + " objectType content(country:IN, language:\"en\"){ title posterUrl backdrops{backdropUrl} scoring{ tmdbPopularity imdbScore }"
            + " originalReleaseYear runtime shortDescription genres{shortName} ageCertification }"
            + " offers(country:IN, platform:WEB){ monetizationType package{ shortName } standardWebURL } } } } } }";

    /** What a saved pick carries; 2 added the details, the colour scene and the trailer; 3 keys by title. */
    static final int DATA = 3;

    private static volatile boolean running;

    static File dir(Context ctx) {
        return new File(ctx.getFilesDir(), "fresh");
    }

    /** Starts a refresh in the background when one is due; onDone runs on that thread after a successful one. */
    static void refreshIfDue(Context ctx, boolean anyApp, Runnable onDone) {
        if (running) return;
        LocalDate today = LocalDate.now();
        String last = ctx.getSharedPreferences("fresh", Context.MODE_PRIVATE).getString("date", "");
        // Picks saved before the Watch page's details and trailers (DATA) are fetched again once.
        boolean due = last.isEmpty() || ctx.getSharedPreferences("fresh", Context.MODE_PRIVATE).getInt("data", 0) < DATA;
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
                    app.getSharedPreferences("fresh", Context.MODE_PRIVATE).edit().putString("date", today.toString()).putInt("data", DATA).apply();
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
            String key = keyFor(PREFIX, title);
            try {
                Bitmap poster = fetchBitmap(IMAGES + content.getString("posterUrl").replace("{profile}", "s332").replace("{format}", "jpg"), 1);
                Bitmap scene = fetchBitmap(IMAGES + content.getJSONArray("backdrops").getJSONObject(0).getString("backdropUrl")
                        .replace("{profile}", "s1440").replace("{format}", "jpg"), 1);
                if (poster == null || scene == null) continue;
                save(Bitmap.createScaledBitmap(poster, 400, 600, true), new File(staging, key + "-poster.jpg"));
                save(darkMono(scene), new File(staging, key + "-backdrop.jpg"));
                save(colour(scene), new File(staging, key + "-scene.jpg"));
            } catch (Exception e) {
                continue;
            }
            outTitles.put(key, details(node, title).put("package", watch[0]).put("link", watch[1]));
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
    static String[] pickOffer(JSONArray offers) throws Exception {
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

    /** The Watch page's details: title, year, kind, runtime, certificate, IMDb score, genres, synopsis and a trailer. */
    static JSONObject details(JSONObject node, String title) throws Exception {
        JSONObject c = node.getJSONObject("content");
        JSONObject out = new JSONObject().put("title", title);
        out.put("kind", "SHOW".equals(node.optString("objectType")) ? "Series" : "Movie");
        int year = c.optInt("originalReleaseYear", 0);
        if (year > 0) out.put("year", year);
        int runtime = c.optInt("runtime", 0);
        if (runtime > 0) out.put("runtime", runtime);
        String cert = c.optString("ageCertification", "");
        if (!cert.isEmpty() && !"null".equals(cert)) out.put("cert", cert);
        JSONObject scoring = c.optJSONObject("scoring");
        if (scoring != null && scoring.optDouble("imdbScore", 0) > 0) out.put("imdb", scoring.getDouble("imdbScore"));
        JSONArray genres = c.optJSONArray("genres");
        if (genres != null) {
            JSONArray names = new JSONArray();
            for (int i = 0; i < genres.length() && names.length() < 3; i++) {
                String g = GENRES.get(genres.getJSONObject(i).optString("shortName"));
                if (g != null) names.put(g);
            }
            out.put("genres", names);
        }
        String about = c.optString("shortDescription", "");
        if (!about.isEmpty() && !"null".equals(about)) out.put("about", about);
        return out;
    }

    private static final Map<String, String> GENRES = new HashMap<>();
    static {
        String[] g = {"act", "Action", "ani", "Animation", "cmy", "Comedy", "crm", "Crime", "doc", "Documentary", "drm", "Drama",
                "fml", "Family", "fnt", "Fantasy", "hst", "History", "hrr", "Horror", "msc", "Music", "mys", "Mystery",
                "rma", "Romance", "scf", "Sci-Fi", "spt", "Sport", "trl", "Thriller", "war", "War", "wsn", "Western", "rly", "Reality"};
        for (int i = 0; i < g.length; i += 2) GENRES.put(g[i], g[i + 1]);
    }

    /** The Watch page's scene: in colour, 960x540. */
    static Bitmap colour(Bitmap src) {
        Bitmap out = Bitmap.createBitmap(960, 540, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(out);
        float scale = Math.max(960f / src.getWidth(), 540f / src.getHeight());
        float w = src.getWidth() * scale, h = src.getHeight() * scale;
        c.translate((960 - w) / 2f, (540 - h) / 2f);
        c.scale(scale, scale);
        c.drawBitmap(src, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /**
     * A pick's key from its title, so a key always means the same title: keyed by place in the list, a new week's or
     * day's set gave old keys (still held by Continue watching and Tonight's pick) another title's pictures.
     */
    static String keyFor(String prefix, String title) {
        return prefix + Integer.toHexString(title.trim().toLowerCase(java.util.Locale.ROOT).hashCode());
    }

    /** True when a colour scene of this title is saved (this week's, today's or kept). */
    static boolean hasScene(Context ctx, String key) {
        for (File f : new File[]{dir(ctx), DailyMoods.dir(ctx), kept(ctx)}) {
            if (new File(f, key + "-scene.jpg").isFile()) return true;
        }
        return false;
    }

    /** Pictures of fresh and daily titles Continue watching still shows after they left their set. */
    static File kept(Context ctx) {
        return new File(ctx.getFilesDir(), "kept");
    }

    private static final java.util.Set<String> looked = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    /**
     * A Continue watching title whose pictures are gone (its set moved on before they were kept): finds it on
     * JustWatch by name and keeps its poster and scenes. Once per key per run, off the main thread; true when saved.
     */
    static boolean fetchKept(Context ctx, String key, String title) {
        if (!looked.add(key)) return false;
        try {
            JSONObject filter = new JSONObject().put("searchQuery", title);
            String q = "query P($f:TitleFilter){ popularTitles(country:IN, first:1, filter:$f){ edges{ node{ ... on MovieOrShow {"
                    + " content(country:IN, language:\"en\"){ title posterUrl backdrops{backdropUrl} } } } } } }";
            JSONArray edges = new JSONObject(post(new JSONObject().put("query", q).put("variables", new JSONObject().put("f", filter)).toString()))
                    .getJSONObject("data").getJSONObject("popularTitles").getJSONArray("edges");
            if (edges.length() == 0) return false;
            JSONObject content = edges.getJSONObject(0).getJSONObject("node").getJSONObject("content");
            JSONArray backs = content.optJSONArray("backdrops");
            if (content.optString("posterUrl").isEmpty() || backs == null || backs.length() == 0) return false;
            Bitmap poster = fetchBitmap(IMAGES + content.getString("posterUrl").replace("{profile}", "s332").replace("{format}", "jpg"), 1);
            Bitmap scene = fetchBitmap(IMAGES + backs.getJSONObject(0).getString("backdropUrl").replace("{profile}", "s1440").replace("{format}", "jpg"), 1);
            if (poster == null || scene == null) return false;
            File into = kept(ctx);
            //noinspection ResultOfMethodCallIgnored
            into.mkdirs();
            save(Bitmap.createScaledBitmap(poster, 400, 600, true), new File(into, key + "-poster.jpg"));
            save(darkMono(scene), new File(into, key + "-backdrop.jpg"));
            save(colour(scene), new File(into, key + "-scene.jpg"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Continue watching took this title: keep its pictures, and let go of those it no longer shows. */
    static void keep(Context ctx, String key, java.util.Collection<String> stillShown) {
        File folder = key.startsWith(PREFIX) ? dir(ctx) : key.startsWith(DailyMoods.PREFIX) ? DailyMoods.dir(ctx) : null;
        File into = kept(ctx);
        //noinspection ResultOfMethodCallIgnored
        into.mkdirs();
        if (folder != null) {
            for (String end : new String[]{"-poster.jpg", "-backdrop.jpg", "-scene.jpg"}) {
                File from = new File(folder, key + end), to = new File(into, key + end);
                if (!from.isFile() || to.isFile()) continue;
                try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
                    byte[] buf = new byte[16384];
                    for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
                } catch (Exception ignored) {
                }
            }
        }
        File[] all = into.listFiles();
        for (int i = 0; all != null && i < all.length; i++) {
            String name = all[i].getName();
            int dash = name.lastIndexOf('-');
            if (dash > 0 && !stillShown.contains(name.substring(0, dash))) {
                //noinspection ResultOfMethodCallIgnored
                all[i].delete();
            }
        }
    }

    /** A saved pick's details (fresh or daily), or null for the bundled titles and anything unknown. */
    static JSONObject info(Context ctx, String key) {
        if (key.startsWith(PREFIX)) return load(ctx).get(key);
        if (key.startsWith(DailyMoods.PREFIX)) {
            for (JSONObject m : DailyMoods.load(ctx)) {
                JSONArray ts = m.optJSONArray("titles");
                for (int i = 0; ts != null && i < ts.length(); i++) {
                    if (key.equals(ts.optJSONObject(i).optString("key"))) return ts.optJSONObject(i);
                }
            }
        }
        return null;
    }

    /** The scene behind the deck: black and white, darkened, 1280x720. */
    static Bitmap darkMono(Bitmap src) {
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

    static void save(Bitmap b, File f) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.JPEG, 88, out);
        }
    }

    static Bitmap fetchBitmap(String url, int sample) throws Exception {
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

    static String post(String body) throws Exception {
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

    static void deleteAll(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteAll(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ---- for the deck ------------------------------------------------------------------------------

    /** This week's picks as {key -> {title, package, link}} in order, empty when there are none. */
    private static LinkedHashMap<String, JSONObject> cached;

    /** NightlyCleanup: let the parsed picks go; the next caller reads the file again. */
    static synchronized void dropCache() {
        cached = null;
        cachedStamp = "";
    }
    private static String cachedStamp = "";

    /**
     * Read once and kept until the file changes: Home, the deck, Discover and Tonight's pick ask for it on every
     * focus move, and parsing it each time cost a frame. Callers only read what it returns.
     */
    static synchronized LinkedHashMap<String, JSONObject> load(Context ctx) {
        File f = new File(dir(ctx), "fresh.json");
        String stamp = f.isFile() ? f.lastModified() + ":" + f.length() : "";
        if (cached == null || !stamp.equals(cachedStamp)) {
            cached = read(f);
            cachedStamp = stamp;
        }
        return cached;
    }

    private static LinkedHashMap<String, JSONObject> read(File f) {
        LinkedHashMap<String, JSONObject> out = new LinkedHashMap<>();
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
        // kind "scenes": the colour scene where one was saved, else the black-and-white backdrop.
        String end = kind.equals("posters") ? "-poster.jpg" : "-backdrop.jpg";
        File folder = key.startsWith(PREFIX) ? dir(ctx) : key.startsWith(DailyMoods.PREFIX) ? DailyMoods.dir(ctx) : null;
        if (folder != null) {
            // This week's or today's set first, then the copies Continue watching kept of titles that have left it.
            // A colour scene anywhere wins over a black-and-white backdrop for "scenes".
            if (kind.equals("scenes")) {
                for (File f : new File[]{folder, kept(ctx)}) {
                    File colour = new File(f, key + "-scene.jpg");
                    if (colour.isFile()) return new FileInputStream(colour);
                }
            }
            for (File f : new File[]{folder, kept(ctx)}) {
                File file = new File(f, key + end);
                if (file.isFile()) return new FileInputStream(file);
            }
            throw new java.io.FileNotFoundException(key);
        }
        // Anything else (titles the old bundled deck opened): only what Continue watching kept or looked up.
        String keptEnd = kind.equals("posters") ? "-poster.jpg" : kind.equals("scenes") ? "-scene.jpg" : "-backdrop.jpg";
        File keptFile = new File(kept(ctx), key + keptEnd);
        if (!keptFile.isFile() && kind.equals("scenes")) keptFile = new File(kept(ctx), key + "-backdrop.jpg");
        return new FileInputStream(keptFile);
    }
}
