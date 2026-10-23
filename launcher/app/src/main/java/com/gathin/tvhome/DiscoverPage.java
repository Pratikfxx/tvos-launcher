package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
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

import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * minimal_home's Discover page, Left of Home like a phone's discovery screen: a greeting with the date and the next
 * festival, today's weather, Continue watching, Fresh this week and the day's headlines, over a background that
 * follows the festival, the season or what is trending. Built only when it opens and let go when it closes, so Home
 * pays nothing for it; it fetches only while it shows (weather and headlines, cached for half an hour).
 */
final class DiscoverPage extends FrameLayout {

    interface Host {
        void onDiscoverClosed();
    }

    private static final String NEWS = "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en";
    private static final long CACHE_MS = 30 * 60_000L;
    private static String cachedWeather, cachedNews;
    private static long weatherAt, newsAt;

    private final Activity activity;
    private final Host host;
    private final float density;
    private final String lat, lon;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ImageView background;
    private LinearLayout content, rows;
    private TextView weatherNow, weatherDay, headlines;
    private boolean open;

    DiscoverPage(Activity activity, Host host, String lat, String lon) {
        super(activity);
        this.activity = activity;
        this.host = host;
        this.lat = lat;
        this.lon = lon;
        density = getResources().getDisplayMetrics().density;
        setVisibility(GONE);
        setBackgroundColor(0xFF000000);
    }

    boolean isOpen() {
        return open;
    }

    /** Builds the page and slides it in from the left. */
    void show() {
        if (open) return;
        open = true;
        removeAllViews();
        build();
        setVisibility(VISIBLE);
        setTranslationX(-getResources().getDisplayMetrics().widthPixels * 0.25f);
        setAlpha(0f);
        animate().translationX(0).alpha(1f).setDuration(320).setInterpolator(new DecelerateInterpolator(2f)).start();
        focusFirst();
        fetch();
    }

    void close() {
        if (!open) return;
        open = false;
        animate().translationX(-getResources().getDisplayMetrics().widthPixels * 0.25f).alpha(0f).setDuration(240)
                .withEndAction(() -> {
                    setVisibility(GONE);
                    removeAllViews();          // let the bitmaps go; Home pays nothing while the page is shut
                    background = null;
                }).start();
        host.onDiscoverClosed();
    }

    // ---- layout ------------------------------------------------------------------------------------

    private void build() {
        Mood look = Mood.now(activity);
        background = new ImageView(activity);
        background.setScaleType(ImageView.ScaleType.CENTER_CROP);
        background.setImageBitmap(look.paint(activity));
        addView(background, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xD9000000, 0x8C000000, 0x33000000}));
        addView(shade, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(64), dp(34), dp(40), dp(24));
        addView(content, new LayoutParams(dp(640), ViewGroup.LayoutParams.MATCH_PARENT));

        TextView kicker = label(12, 0x99FFFFFF, R.font.outfit_medium);
        kicker.setAllCaps(true);
        kicker.setLetterSpacing(0.2f);
        kicker.setText(look.kicker);
        content.addView(kicker);
        TextView hello = label(40, 0xFFFFFFFF, R.font.outfit_light);
        hello.setText(greeting());
        content.addView(hello, topMargin(6));
        TextView date = label(15, 0xB3FFFFFF, R.font.outfit_regular);
        String when = LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()));
        String next = Festivals.countdown(LocalDate.now());
        date.setText(next == null ? when : when + "  ·  " + next);
        content.addView(date, topMargin(6));

        LinearLayout weather = new LinearLayout(activity);
        weather.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(weather, topMargin(18));
        weatherNow = label(30, 0xFFFFFFFF, R.font.outfit_light);
        weatherNow.setCompoundDrawablePadding(dp(10));
        weather.addView(weatherNow);
        weatherDay = label(14, 0xB3FFFFFF, R.font.outfit_regular);
        LinearLayout.LayoutParams wd = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wd.setMarginStart(dp(18));
        weather.addView(weatherDay, wd);
        if (cachedWeather != null) showWeather(cachedWeather);

        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        content.addView(rows, topMargin(20));
        List<ContinueStore.Item> recent = ContinueStore.load(activity);
        if (!recent.isEmpty()) {
            List<Tile> tiles = new ArrayList<>();
            for (ContinueStore.Item it : recent) tiles.add(new Tile(it.key, it.title, it.pkg, it.link, true));
            addRow(R.string.discover_continue, tiles, true);
        }
        List<Tile> fresh = new ArrayList<>();
        for (Map.Entry<String, JSONObject> f : FreshPicks.load(activity).entrySet()) {
            JSONObject t = f.getValue();
            fresh.add(new Tile(f.getKey(), t.optString("title"), t.optString("package"), t.optString("link"), false));
            if (fresh.size() == 6) break;
        }
        if (!fresh.isEmpty()) addRow(R.string.mood_fresh, fresh, false);

        // Headlines on the right, over the picture.
        LinearLayout news = new LinearLayout(activity);
        news.setOrientation(LinearLayout.VERTICAL);
        LayoutParams nlp = new LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.TOP);
        nlp.topMargin = dp(40);
        nlp.rightMargin = dp(56);
        addView(news, nlp);
        TextView newsHead = label(12, 0x99FFFFFF, R.font.outfit_medium);
        newsHead.setAllCaps(true);
        newsHead.setLetterSpacing(0.2f);
        newsHead.setText(R.string.discover_headlines);
        news.addView(newsHead);
        headlines = label(14, 0xD9FFFFFF, R.font.outfit_regular);
        headlines.setSingleLine(false);
        headlines.setMaxLines(12);
        headlines.setLineSpacing(dp(7), 1f);
        news.addView(headlines, topMargin(10));
        if (cachedNews != null) headlines.setText(cachedNews);

        TextView hint = label(12, 0x66FFFFFF, R.font.outfit_medium);
        hint.setText(R.string.discover_hint);
        LayoutParams hlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        hlp.rightMargin = dp(56);
        hlp.bottomMargin = dp(26);
        addView(hint, hlp);
    }

    private static final class Tile {
        final String key, title, pkg, link;
        final boolean wide;

        Tile(String key, String title, String pkg, String link, boolean wide) {
            this.key = key;
            this.title = title;
            this.pkg = pkg;
            this.link = link;
            this.wide = wide;
        }
    }

    private void addRow(int heading, List<Tile> tiles, boolean wide) {
        TextView h = label(12, 0x99FFFFFF, R.font.outfit_medium);
        h.setAllCaps(true);
        h.setLetterSpacing(0.2f);
        h.setText(heading);
        rows.addView(h, topMargin(rows.getChildCount() == 0 ? 0 : 16));
        LinearLayout row = new LinearLayout(activity);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        rows.addView(row, topMargin(10));
        int w = wide ? dp(150) : dp(64), hgt = wide ? dp(84) : dp(96);
        for (Tile t : tiles) {
            FrameLayout cell = new FrameLayout(activity);
            cell.setFocusable(true);
            cell.setDefaultFocusHighlightEnabled(false);
            ImageView pic = new ImageView(activity);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            pic.setImageBitmap(image(wide ? "backdrops" : "posters", t.key, wide ? 4 : 4));
            GradientDrawable round = new GradientDrawable();
            round.setColor(0xFF1A1A1E);
            round.setCornerRadius(dp(10));
            pic.setBackground(round);
            pic.setClipToOutline(true);
            cell.addView(pic, new LayoutParams(w, hgt));
            if (wide) {
                TextView name = label(12, 0xFFFFFFFF, R.font.outfit_medium);
                name.setText(t.title);
                name.setShadowLayer(dp(4), 0, 0, 0xCC000000);
                LayoutParams nl = new LayoutParams(w - dp(16), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
                nl.leftMargin = dp(8);
                nl.bottomMargin = dp(7);
                cell.addView(name, nl);
            }
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(dp(10));
            ring.setStroke(Math.max(1, dp(1)), 0x00FFFFFF);
            cell.setForeground(ring);
            cell.setOnFocusChangeListener((v, focused) -> {
                ring.setStroke(Math.max(1, dp(1)), focused ? 0xB3FFFFFF : 0x00FFFFFF);
                v.animate().scaleX(focused ? 1.1f : 1f).scaleY(focused ? 1.1f : 1f).setDuration(180)
                        .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            });
            cell.setOnClickListener(v -> openTitle(t));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, hgt);
            clp.setMarginEnd(dp(14));
            row.addView(cell, clp);
        }
    }

    private void openTitle(Tile t) {
        String link = t.link.replace("www.netflix.com/title/", "www.netflix.com/watch/");
        ContinueStore.add(activity, t.key, t.title, t.pkg, link);
        SleepService.opened(t.pkg, link);
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(t.pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Intent app = activity.getPackageManager().getLeanbackLaunchIntentForPackage(t.pkg);
            if (app != null) activity.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    private Bitmap image(String kind, String key, int sample) {
        try (InputStream in = FreshPicks.open(activity, kind, key)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
    }

    private void focusFirst() {
        for (int r = 0; rows != null && r < rows.getChildCount(); r++) {
            View child = rows.getChildAt(r);
            if (child instanceof LinearLayout && ((LinearLayout) child).getChildCount() > 0) {
                ((LinearLayout) child).getChildAt(0).requestFocus();
                return;
            }
        }
        setFocusable(true);
        setFocusableInTouchMode(true);
        requestFocus();
    }

    private String greeting() {
        int h = LocalTime.now().getHour();
        int res = h < 5 ? R.string.discover_night : h < 12 ? R.string.discover_morning
                : h < 17 ? R.string.discover_afternoon : h < 22 ? R.string.discover_evening : R.string.discover_night;
        return activity.getString(res);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (!down) close();
            return true;
        }
        View f = activity.getCurrentFocus();
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && down && f != null && f.getParent() instanceof LinearLayout) {
            LinearLayout row = (LinearLayout) f.getParent();
            if (row.indexOfChild(f) == row.getChildCount() - 1) { close(); return true; }
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT && down && (f == this || f == null)) { close(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT && down && f != null && f.getParent() instanceof LinearLayout
                && ((LinearLayout) f.getParent()).indexOfChild(f) == 0) return true;
        return super.dispatchKeyEvent(event);
    }

    // ---- network -----------------------------------------------------------------------------------

    private void fetch() {
        long now = SystemClock.elapsedRealtime();
        boolean wantWeather = !lat.isEmpty() && (cachedWeather == null || now - weatherAt > CACHE_MS);
        boolean wantNews = cachedNews == null || now - newsAt > CACHE_MS;
        if (!wantWeather && !wantNews) return;
        new Thread(() -> {
            if (wantWeather) {
                String w = get("https://api.open-meteo.com/v1/forecast?latitude=" + Uri.encode(lat) + "&longitude=" + Uri.encode(lon)
                        + "&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=1&timezone=auto");
                if (w != null) {
                    cachedWeather = w;
                    weatherAt = SystemClock.elapsedRealtime();
                    handler.post(() -> { if (open) showWeather(w); });
                }
            }
            if (wantNews) {
                String rss = get(NEWS);
                String list = rss == null ? null : headlines(rss);
                if (list != null) {
                    cachedNews = list;
                    newsAt = SystemClock.elapsedRealtime();
                    handler.post(() -> { if (open && headlines != null) headlines.setText(list); });
                }
            }
        }, "discover").start();
    }

    private void showWeather(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONObject cur = o.getJSONObject("current");
            JSONObject day = o.getJSONObject("daily");
            long t = Math.round(cur.getDouble("temperature_2m"));
            weatherNow.setText(t + "°");
            weatherNow.setCompoundDrawablesRelativeWithIntrinsicBounds(weatherIconBig(cur.getInt("weather_code")), 0, 0, 0);
            long hi = Math.round(day.getJSONArray("temperature_2m_max").getDouble(0));
            long lo = Math.round(day.getJSONArray("temperature_2m_min").getDouble(0));
            int rain = day.getJSONArray("precipitation_probability_max").optInt(0, 0);
            weatherDay.setText(activity.getString(R.string.discover_weather_day, hi, lo, rain));
        } catch (Exception ignored) {
        }
    }

    private static int weatherIconBig(int code) {
        if (code == 0) return R.drawable.ic_wx_clear;
        if (code <= 2) return R.drawable.ic_wx_partly;
        if (code == 3) return R.drawable.ic_wx_cloud;
        if (code == 45 || code == 48) return R.drawable.ic_wx_fog;
        if (code >= 95) return R.drawable.ic_wx_storm;
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return R.drawable.ic_wx_rain;
        return R.drawable.ic_wx_cloud;
    }

    /** The first five titles of Google News India, one per line with a bullet, the source cut off. */
    private static String headlines(String rss) {
        Matcher m = Pattern.compile("<item>.*?<title>(.*?)</title>", Pattern.DOTALL).matcher(rss);
        StringBuilder out = new StringBuilder();
        int n = 0;
        while (m.find() && n < 5) {
            String t = m.group(1).replace("<![CDATA[", "").replace("]]>", "")
                    .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'");
            int dash = t.lastIndexOf(" - ");
            if (dash > 20) t = t.substring(0, dash);
            if (out.length() > 0) out.append("\n");
            out.append("•  ").append(t.trim());
            n++;
        }
        return n == 0 ? null : out.toString();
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

    // ---- look --------------------------------------------------------------------------------------

    /** What the page's background follows today: a festival, what is trending this week, or the season. */
    private static final class Mood {
        final String kicker;
        final int[] colors;
        final int motif;
        final String trendingKey;
        static final int NONE = 0, LIGHTS = 1, SNOW = 2, COLOUR = 3, RAIN = 4;

        Mood(String kicker, int[] colors, int motif, String trendingKey) {
            this.kicker = kicker;
            this.colors = colors;
            this.motif = motif;
            this.trendingKey = trendingKey;
        }

        static Mood now(Activity a) {
            LocalDate today = LocalDate.now();
            String festival = Festivals.today(today);
            if ("Diwali".equals(festival)) return new Mood(a.getString(R.string.discover_festive, festival), new int[]{0xFF3A0A06, 0xFF120302, 0xFF000000}, LIGHTS, null);
            if ("Christmas".equals(festival)) return new Mood(a.getString(R.string.discover_festive, festival), new int[]{0xFF0A2A1A, 0xFF04120B, 0xFF000000}, SNOW, null);
            if ("Holi".equals(festival)) return new Mood(a.getString(R.string.discover_festive, festival), new int[]{0xFF2A0A3A, 0xFF0A0A20, 0xFF000000}, COLOUR, null);
            if (festival != null) return new Mood(a.getString(R.string.discover_festive, festival), new int[]{0xFF2A1A06, 0xFF100A02, 0xFF000000}, LIGHTS, null);
            Map<String, JSONObject> fresh = FreshPicks.load(a);
            if (!fresh.isEmpty()) {
                Map.Entry<String, JSONObject> top = fresh.entrySet().iterator().next();
                return new Mood(a.getString(R.string.discover_trending, top.getValue().optString("title")),
                        new int[]{0xFF000000, 0xFF000000}, NONE, top.getKey());
            }
            int m = today.getMonthValue();
            if (m >= 6 && m <= 9) return new Mood(a.getString(R.string.discover_monsoon), new int[]{0xFF06202A, 0xFF02090D, 0xFF000000}, RAIN, null);
            if (m == 12 || m <= 2) return new Mood(a.getString(R.string.discover_winter), new int[]{0xFF141A24, 0xFF07090C, 0xFF000000}, SNOW, null);
            if (m <= 5) return new Mood(a.getString(R.string.discover_summer), new int[]{0xFF2E1A06, 0xFF100902, 0xFF000000}, NONE, null);
            return new Mood(a.getString(R.string.discover_autumn), new int[]{0xFF2A1408, 0xFF0E0703, 0xFF000000}, NONE, null);
        }

        /** Painted once at 640x360 and stretched: a gradient and a few soft shapes, or the trending scene. */
        Bitmap paint(Activity a) {
            if (trendingKey != null) {
                try (InputStream in = FreshPicks.open(a, "backdrops", trendingKey)) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap b = BitmapFactory.decodeStream(in, null, o);
                    if (b != null) return b;
                } catch (Exception ignored) {
                }
            }
            int w = 640, h = 360;
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setShader(new LinearGradient(w, 0, 0, h, colors, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            Random r = new Random(LocalDate.now().getDayOfYear());
            if (motif == LIGHTS) {
                for (int i = 0; i < 26; i++) {
                    float x = w * (0.45f + r.nextFloat() * 0.55f), y = h * r.nextFloat(), rad = 6 + r.nextFloat() * 18;
                    p.setShader(new RadialGradient(x, y, rad, new int[]{0xAAFFC46B, 0x00FFC46B}, null, Shader.TileMode.CLAMP));
                    c.drawCircle(x, y, rad, p);
                }
            } else if (motif == SNOW) {
                p.setShader(null);
                for (int i = 0; i < 90; i++) {
                    p.setColor(0x33FFFFFF + (r.nextInt(0x40) << 24));
                    c.drawCircle(w * r.nextFloat(), h * r.nextFloat(), 0.8f + r.nextFloat() * 1.8f, p);
                }
            } else if (motif == COLOUR) {
                int[] hues = {0x66FF3D7F, 0x6633C4FF, 0x66FFD23D, 0x6642FF8C, 0x66B44DFF};
                for (int i = 0; i < 7; i++) {
                    float x = w * (0.4f + r.nextFloat() * 0.6f), y = h * r.nextFloat(), rad = 50 + r.nextFloat() * 90;
                    int col = hues[i % hues.length];
                    p.setShader(new RadialGradient(x, y, rad, new int[]{col, col & 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                    c.drawCircle(x, y, rad, p);
                }
            } else if (motif == RAIN) {
                p.setShader(null);
                p.setStrokeWidth(1f);
                for (int i = 0; i < 120; i++) {
                    p.setColor(0x22FFFFFF + (r.nextInt(0x30) << 24));
                    float x = w * r.nextFloat(), y = h * r.nextFloat(), len = 8 + r.nextFloat() * 14;
                    c.drawLine(x, y, x - len * 0.25f, y + len, p);
                }
            }
            return b;
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------

    private LinearLayout.LayoutParams topMargin(int dpTop) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpTop);
        return lp;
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

    private int dp(float v) {
        return Math.round(v * density);
    }

    /** India's big festivals by date (2026 and 2027), for the page's look and the countdown under the date. */
    static final class Festivals {
        private static final String[][] DATES = {
                {"2026-11-08", "Diwali"}, {"2026-12-25", "Christmas"}, {"2027-01-01", "New Year"},
                {"2027-01-14", "Makar Sankranti"}, {"2027-03-22", "Holi"},
                {"2027-12-25", "Christmas"}, {"2028-01-01", "New Year"},
        };

        /** The festival whose days these are (a few days around it), or null. */
        static String today(LocalDate d) {
            for (String[] f : DATES) {
                long days = ChronoUnit.DAYS.between(d, LocalDate.parse(f[0]));
                if (days <= 4 && days >= -1) return f[1];
            }
            return null;
        }

        /** "Diwali in 15 days" for the next festival within six weeks, else null. */
        static String countdown(LocalDate d) {
            for (String[] f : DATES) {
                long days = ChronoUnit.DAYS.between(d, LocalDate.parse(f[0]));
                if (days == 0) return f[1] + " today";
                if (days > 0 && days <= 42) return f[1] + " in " + days + (days == 1 ? " day" : " days");
            }
            return null;
        }
    }
}
