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
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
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
 * minimal_home's Discover page, Left of Home like a phone's discovery screen. One long page that scrolls with Up and
 * Down through three sections (the sleep chips sit to the left of the headlines, which take focus first), Left
 * and Right at a row's end slide to the next, Up and Down move between rows: Today (greeting, festival countdown, weather with the next hours, quick
 * sleep chips, headlines), Watch (Continue watching and Fresh this week over the focused title's scene) and Sports
 * (cricket for the followed teams and the next Formula 1 weekend). The page moves focus itself over a small grid
 * of rows, so focus never falls through to Home underneath. Built only when it opens and let go when it closes,
 * so Home pays nothing for it; it fetches only while it shows, and nothing animates once a move has settled.
 */
final class DiscoverPage extends FrameLayout {

    interface Host {
        /** Discover starts to slide in (true) or out (false): Home steps aside or comes back. */
        void onDiscoverMoving(boolean opening);

        void onDiscoverClosed();
    }

    /** Headlines with a summary paragraph each: The Times of India's top stories, The Hindu's national news after. */
    private static final String[][] NEWS = {
            {"https://timesofindia.indiatimes.com/rssfeedstopstories.cms", "TOI"},
            {"https://www.thehindu.com/news/national/feeder/default.rss", "The Hindu"},
    };
    /** Fields of one headline in cachedNews: title, summary, source, published (epoch ms); headlines one per line. */
    private static final String FIELD = "\u001F";
    private static final long CACHE_MS = 30 * 60_000L;
    private static final String HOTSTAR = "in.startv.hotstar";
    private static String cachedWeather, cachedNews;
    private static long weatherAt, newsAt;

    private final Activity activity;
    private final Host host;
    private final float density;
    private final String lat, lon;
    private final List<String> follow;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ImageView backA, backB;
    private boolean backAFront = true;
    /** The three sections one under the other; it scrolls so the focused one fills the screen. */
    private LinearLayout stage;
    /** The headline Left came from, for the way back from the sleep chips. */
    private int chipReturn = 1;
    /** No key yet since the page opened: the first headline may still take focus when the headlines arrive. */
    private boolean untouched;
    private final Page[] pages = new Page[3];
    private int page, row, col;
    private TextView weatherNow, weatherDay, sleepState;
    private LinearLayout hourly, headlines;
    private TextView watchKicker, watchTitle, watchMeta, watchAbout;
    private LinearLayout watchRows;
    private TextView hint;
    private LinearLayout sectionIndex;
    /** The section a key press started in, so holding it jumps only once. */
    private int pressSection;
    private final List<View> watchRowHeads = new ArrayList<>();
    private LinearLayout sportsBody;
    private Bitmap todayLook;
    private boolean open, sportsAsked;
    private Runnable pendingBackdrop;

    DiscoverPage(Activity activity, Host host, String lat, String lon, List<String> follow) {
        super(activity);
        this.activity = activity;
        this.host = host;
        this.lat = lat;
        this.lon = lon;
        this.follow = follow;
        density = getResources().getDisplayMetrics().density;
        setVisibility(GONE);
        setBackgroundColor(0xFF000000);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
    }

    boolean isOpen() {
        return open;
    }

    /** A page: its view and the rows of things focus can stop on, top to bottom. */
    private static final class Page {
        final FrameLayout view;
        final List<List<View>> rows = new ArrayList<>();
        /** Rows that scroll sideways inside a fixed window, by row index; null for rows that fit. */
        final List<LinearLayout> strips = new ArrayList<>();

        Page(FrameLayout view) {
            this.view = view;
        }

        void addRow(List<View> cells, LinearLayout strip) {
            if (cells.isEmpty()) return;
            rows.add(cells);
            strips.add(strip);
        }
    }

    /** Builds the page and slides it in from the left while Home steps aside. */
    void show() {
        if (open) return;
        open = true;
        removeAllViews();
        build();
        setVisibility(VISIBLE);
        float w = getResources().getDisplayMetrics().widthPixels;
        setTranslationX(-w * 0.18f);
        setAlpha(0f);
        animate().translationX(0).alpha(1f).setDuration(340).setInterpolator(new DecelerateInterpolator(2.2f)).withLayer().start();
        host.onDiscoverMoving(true);
        untouched = true;
        page = 0;
        showSection(0, pages[0].rows.size() > 1 ? 1 : 0, 0);
        fetch();
        askSports();
        // Opened right after Home came up (morning, preview), Home may still be settling its own focus: claim it again.
        handler.postDelayed(() -> { if (open && !hasFocus()) focusCell(); }, 400);
    }

    void close() {
        if (!open) return;
        open = false;
        stopTrailer();
        handler.removeCallbacksAndMessages(null);
        float w = getResources().getDisplayMetrics().widthPixels;
        animate().translationX(-w * 0.18f).alpha(0f).setDuration(260).setInterpolator(new DecelerateInterpolator(1.6f)).withLayer()
                .withEndAction(() -> {
                    if (open) return;
                    setVisibility(GONE);
                    removeAllViews();          // let the bitmaps go; Home pays nothing while the page is shut
                    backA = backB = null;
                    todayLook = null;
                    for (int i = 0; i < pages.length; i++) pages[i] = null;
                }).start();
        host.onDiscoverMoving(false);
        host.onDiscoverClosed();
    }

    // ---- layout ------------------------------------------------------------------------------------

    private void build() {
        sportsAsked = false;
        Mood look = Mood.now(activity);
        todayLook = look.paint(activity);
        backA = new ImageView(activity);
        backB = new ImageView(activity);
        for (ImageView b : new ImageView[]{backA, backB}) {
            b.setScaleType(ImageView.ScaleType.CENTER_CROP);
            addView(b, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        backA.setImageBitmap(todayLook);
        backB.setAlpha(0f);
        backAFront = true;
        View shade = new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xE6000000, 0x99000000, 0x40000000}));
        addView(shade, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View bottom = new View(activity);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xCC000000, 0x00000000}));
        addView(bottom, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220), Gravity.BOTTOM));

        stage = new LinearLayout(activity);
        stage.setOrientation(LinearLayout.VERTICAL);
        stage.setClipChildren(false);
        int screen = getResources().getDisplayMetrics().heightPixels;
        addView(stage, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screen * 3));

        pages[0] = buildToday(look);
        pages[1] = buildWatch();
        // Watch's rows are one tall column that slides inside its window; the window has to be cut at the section's
        // edge (a parent clips a child to the child's own bounds), or the rows run on into Sports below.
        pages[1].view.setClipChildren(true);
        pages[2] = buildSports();
        for (Page p : pages) stage.addView(p.view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screen));

        // Where you are on the long page: the three sections at the top right, the current one lit.
        sectionIndex = new LinearLayout(activity);
        sectionIndex.setGravity(Gravity.CENTER_VERTICAL);
        int[] names = {R.string.discover_tab_today, R.string.discover_tab_watch, R.string.discover_tab_sports};
        for (int i = 0; i < names.length; i++) {
            TextView t = label(11, 0x66FFFFFF, R.font.outfit_medium);
            t.setAllCaps(true);
            t.setLetterSpacing(0.2f);
            t.setText(names[i]);
            t.setPadding(dp(10), dp(5), dp(10), dp(5));
            sectionIndex.addView(t);
        }
        LayoutParams sl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        sl.topMargin = dp(20);
        sl.rightMargin = dp(36);
        addView(sectionIndex, sl);

        hint = label(11, 0x59FFFFFF, R.font.outfit_medium);
        hint.setText(R.string.discover_hint);
        LayoutParams hlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        hlp.rightMargin = dp(40);
        hlp.bottomMargin = dp(18);
        addView(hint, hlp);
    }

    private FrameLayout pageFrame() {
        FrameLayout f = new FrameLayout(activity);
        f.setClipChildren(false);
        f.setClipToPadding(false);
        return f;
    }

    private Page buildToday(Mood look) {
        Page p = new Page(pageFrame());
        LinearLayout left = column();
        LayoutParams llp = new LayoutParams(dp(440), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        llp.leftMargin = dp(48);
        llp.topMargin = dp(62);
        p.view.addView(left, llp);

        TextView kicker = kicker(look.kicker);
        left.addView(kicker);
        TextView hello = label(36, 0xFFFFFFFF, R.font.outfit_light);
        hello.setText(greeting());
        left.addView(hello, topMargin(6));
        TextView date = label(14, 0xB3FFFFFF, R.font.outfit_regular);
        String when = LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()));
        String next = Festivals.countdown(LocalDate.now());
        date.setText(next == null ? when : when + "  ·  " + next);
        left.addView(date, topMargin(6));

        LinearLayout weather = new LinearLayout(activity);
        weather.setGravity(Gravity.CENTER_VERTICAL);
        left.addView(weather, topMargin(22));
        weatherNow = label(32, 0xFFFFFFFF, R.font.outfit_light);
        weatherNow.setCompoundDrawablePadding(dp(10));
        weather.addView(weatherNow);
        weatherDay = label(13, 0xB3FFFFFF, R.font.outfit_regular);
        LinearLayout.LayoutParams wd = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wd.setMarginStart(dp(16));
        weather.addView(weatherDay, wd);
        hourly = new LinearLayout(activity);
        left.addView(hourly, topMargin(14));
        if (cachedWeather != null) showWeather(cachedWeather);

        // Quick sleep chips: one press and the TV switches itself off later.
        left.addView(kicker(activity.getString(R.string.discover_sleep_head)), topMargin(26));
        LinearLayout chips = new LinearLayout(activity);
        chips.setClipChildren(false);
        left.addView(chips, topMargin(10));
        List<View> chipCells = new ArrayList<>();
        for (int minutes : new int[]{30, 60, 90, 0}) {
            TextView chip = chip(minutes == 0 ? activity.getString(R.string.discover_sleep_off)
                    : activity.getString(R.string.discover_sleep_in, minutes));
            chip.setOnClickListener(v -> {
                SleepTimer.set(activity, minutes);
                showSleepState();
                if (minutes > 0 && !SleepService.isOn()) Toast.makeText(activity, R.string.sleep_needs_service, Toast.LENGTH_LONG).show();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.setMarginEnd(dp(10));
            chips.addView(chip, clp);
            chipCells.add(chip);
        }
        sleepState = label(12, 0x99FFFFFF, R.font.outfit_regular);
        left.addView(sleepState, topMargin(10));
        showSleepState();
        p.addRow(chipCells, null);

        // Headlines on the right, each one a stop for focus that opens up to its full text.
        LinearLayout news = column();
        LayoutParams nlp = new LayoutParams(dp(380), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        nlp.topMargin = dp(62);
        nlp.rightMargin = dp(40);
        p.view.addView(news, nlp);
        news.addView(kicker(activity.getString(R.string.discover_headlines)));
        headlines = column();
        news.addView(headlines, topMargin(10));
        if (cachedNews != null) fillHeadlines(p, cachedNews);
        return p;
    }

    private void fillHeadlines(Page p, String list) {
        headlines.removeAllViews();
        // Drop the old headline rows (all rows after the chips) before adding the new ones.
        while (p.rows.size() > 1) {
            p.rows.remove(p.rows.size() - 1);
            p.strips.remove(p.strips.size() - 1);
        }
        for (String line : list.split("\n")) {
            String[] f = line.split(FIELD, -1);
            LinearLayout item = column();
            item.setPadding(dp(12), dp(8), dp(12), dp(8));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(10));
            bg.setColor(0x00FFFFFF);
            item.setBackground(bg);
            item.setFocusable(true);
            item.setDefaultFocusHighlightEnabled(false);
            TextView title = label(14, 0xD9FFFFFF, R.font.outfit_regular);
            title.setSingleLine(false);
            title.setMaxLines(2);
            title.setLineSpacing(dp(3), 1f);
            title.setText(f[0]);
            item.addView(title);
            // Selected, the headline opens up: where it is from and when, and the story's first paragraph.
            TextView meta = label(11, 0x80FFFFFF, R.font.outfit_medium);
            meta.setAllCaps(true);
            meta.setLetterSpacing(0.12f);
            meta.setText(f.length > 3 ? source(f[2], f[3]) : "");
            meta.setVisibility(GONE);
            item.addView(meta, topMargin(6));
            TextView about = label(13, 0xB3FFFFFF, R.font.outfit_regular);
            about.setSingleLine(false);
            about.setMaxLines(5);
            about.setLineSpacing(dp(3), 1f);
            about.setText(f.length > 1 ? f[1] : "");
            about.setVisibility(GONE);
            item.addView(about, topMargin(5));
            item.setOnFocusChangeListener((v, focused) -> {
                bg.setColor(focused ? 0x26FFFFFF : 0x00FFFFFF);
                title.setTextColor(focused ? 0xFFFFFFFF : 0xD9FFFFFF);
                title.setTypeface(getResources().getFont(focused ? R.font.outfit_medium : R.font.outfit_regular));
                meta.setVisibility(focused && meta.length() > 0 ? VISIBLE : GONE);
                about.setVisibility(focused && about.length() > 0 ? VISIBLE : GONE);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(2);
            headlines.addView(item, lp);
            List<View> one = new ArrayList<>();
            one.add(item);
            p.addRow(one, null);
        }
    }

    /** "TOI  ·  2h ago" from the feed's name and the story's time. */
    private static String source(String name, String when) {
        try {
            long mins = (System.currentTimeMillis() - Long.parseLong(when)) / 60_000L;
            String ago = mins < 1 ? "just now" : mins < 60 ? mins + "m ago" : mins < 24 * 60 ? (mins / 60) + "h ago" : (mins / 1440) + "d ago";
            return name + "  \u00B7  " + ago;
        } catch (Exception e) {
            return name;
        }
    }

    private void showSleepState() {
        if (sleepState == null) return;
        int left = SleepTimer.minutesLeft(activity);
        sleepState.setText(left > 0 ? activity.getString(R.string.discover_sleep_left, left) : "");
    }

    private static final class Tile {
        final String key, title, pkg, link, from;

        Tile(String key, String title, String pkg, String link, String from) {
            this.key = key;
            this.title = title;
            this.pkg = pkg;
            this.link = link;
            this.from = from;
        }
    }

    private Page buildWatch() {
        Page p = new Page(pageFrame());
        // The hero: what the focused title is, over its own scene (and, after a moment, its trailer).
        LinearLayout hero = column();
        LayoutParams hlp = new LayoutParams(dp(540), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        hlp.leftMargin = dp(48);
        hlp.topMargin = dp(58);
        p.view.addView(hero, hlp);
        watchKicker = kicker(activity.getString(R.string.discover_tab_watch));
        hero.addView(watchKicker);
        watchTitle = label(38, 0xFFFFFFFF, R.font.outfit_regular);
        watchTitle.setSingleLine(false);
        watchTitle.setMaxLines(2);
        watchTitle.setLineSpacing(0, 0.95f);
        watchTitle.setShadowLayer(dp(10), 0, 0, 0x99000000);
        hero.addView(watchTitle, topMargin(8));
        watchMeta = label(13, 0xE6FFFFFF, R.font.outfit_medium);
        watchMeta.setShadowLayer(dp(6), 0, 0, 0x99000000);
        hero.addView(watchMeta, topMargin(10));
        watchAbout = label(14, 0xB3FFFFFF, R.font.outfit_regular);
        watchAbout.setSingleLine(false);
        watchAbout.setMaxLines(3);
        watchAbout.setLineSpacing(dp(3), 1f);
        watchAbout.setShadowLayer(dp(6), 0, 0, 0x99000000);
        hero.addView(watchAbout, new LinearLayout.LayoutParams(dp(470), ViewGroup.LayoutParams.WRAP_CONTENT) {{
            topMargin = dp(10);
        }});

        // The rows below, one in full at a time: the focused row slides up to the top of this window.
        FrameLayout window = new FrameLayout(activity);
        window.setClipChildren(true);
        LayoutParams wlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP);
        wlp.topMargin = dp(300);
        p.view.addView(window, wlp);
        watchRows = column();
        watchRows.setClipChildren(false);
        watchRows.setClipToPadding(false);
        watchRows.setPadding(dp(48), dp(8), 0, dp(40));
        // Tall enough for every row: measured inside the window's height, the lower rows got no room and were cut off.
        window.addView(watchRows, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2400)));
        watchRowHeads.clear();

        List<ContinueStore.Item> recent = ContinueStore.load(activity);
        if (!recent.isEmpty()) {
            List<Tile> tiles = new ArrayList<>();
            String from = activity.getString(R.string.discover_continue);
            for (ContinueStore.Item it : recent) tiles.add(new Tile(it.key, it.title, it.pkg, it.link, from));
            addTileRow(p, from, tiles, true);
        }
        List<Tile> fresh = new ArrayList<>();
        String from = activity.getString(R.string.mood_fresh);
        for (Map.Entry<String, JSONObject> f : FreshPicks.load(activity).entrySet()) {
            JSONObject t = f.getValue();
            fresh.add(new Tile(f.getKey(), t.optString("title"), t.optString("package"), t.optString("link"), from));
        }
        if (!fresh.isEmpty()) addTileRow(p, from, fresh, false);
        for (JSONObject m : DailyMoods.load(activity)) {
            List<Tile> tiles = new ArrayList<>();
            String name = m.optString("name");
            JSONArray ts = m.optJSONArray("titles");
            for (int i = 0; ts != null && i < ts.length(); i++) {
                JSONObject t = ts.optJSONObject(i);
                tiles.add(new Tile(t.optString("key"), t.optString("title"), t.optString("package"), t.optString("link"), name));
            }
            if (!tiles.isEmpty()) addTileRow(p, name, tiles, false);
        }
        if (p.rows.isEmpty()) {
            watchTitle.setText(R.string.discover_watch_empty);
            watchMeta.setText(R.string.discover_watch_empty_hint);
        }
        return p;
    }

    private void addTileRow(Page p, String heading, List<Tile> tiles, boolean wide) {
        TextView head = kicker(heading);
        watchRows.addView(head, topMargin(p.rows.isEmpty() ? 0 : 22));
        watchRowHeads.add(head);
        LinearLayout strip = new LinearLayout(activity);
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        watchRows.addView(strip, topMargin(10));
        int w = wide ? dp(208) : dp(104), h = wide ? dp(117) : dp(156);
        List<View> cells = new ArrayList<>();
        for (Tile t : tiles) {
            FrameLayout cell = new FrameLayout(activity);
            cell.setFocusable(true);
            cell.setDefaultFocusHighlightEnabled(false);
            ImageView pic = new ImageView(activity);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            loadInto(pic, wide ? "scenes" : "posters", t.key, wide ? 2 : 3);
            GradientDrawable round = new GradientDrawable();
            round.setColor(0xFF1A1A1E);
            round.setCornerRadius(dp(10));
            pic.setBackground(round);
            pic.setClipToOutline(true);
            cell.addView(pic, new LayoutParams(w, h));
            if (wide) {
                View fade = new View(activity);
                GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xB3000000, 0x00000000});
                g.setCornerRadius(dp(10));
                fade.setBackground(g);
                cell.addView(fade, new LayoutParams(w, h / 2, Gravity.BOTTOM));
                TextView name = label(13, 0xFFFFFFFF, R.font.outfit_medium);
                name.setText(t.title);
                LayoutParams nl = new LayoutParams(w - dp(16), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
                nl.leftMargin = dp(9);
                nl.bottomMargin = dp(8);
                cell.addView(name, nl);
            }
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(dp(10));
            ring.setStroke(Math.max(1, dp(2)), 0x00FFFFFF);
            cell.setForeground(ring);
            cell.setOnFocusChangeListener((v, focused) -> {
                ring.setStroke(Math.max(1, dp(2)), focused ? 0xF2FFFFFF : 0x00FFFFFF);
                v.animate().scaleX(focused ? 1.1f : 1f).scaleY(focused ? 1.1f : 1f).translationZ(focused ? dp(8) : 0)
                        .setDuration(170).setInterpolator(new DecelerateInterpolator(1.5f)).start();
                if (focused) focusTitle(t);
            });
            cell.setOnClickListener(v -> openTitle(t));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(w, h);
            clp.setMarginEnd(dp(16));
            strip.addView(cell, clp);
            cells.add(cell);
        }
        p.addRow(cells, strip);
    }

    /** Slides the Watch page's rows so the focused one sits at the top of their window. */
    private void scrollWatchRows() {
        if (watchRows == null || row < 0 || row >= watchRowHeads.size()) return;
        View head = watchRowHeads.get(row);
        float target = -(head.getTop() - watchRows.getPaddingTop());
        if (head.getTop() == 0 && row > 0) {
            watchRows.post(this::scrollWatchRows);   // not laid out yet
            return;
        }
        watchRows.animate().translationY(target).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        // Rows that went up past the window fade out, so they never sit over the title and its story.
        Page p = pages[1];
        for (int i = 0; i < watchRowHeads.size(); i++) {
            float alpha = i < row ? 0f : 1f;
            watchRowHeads.get(i).animate().alpha(alpha).setDuration(200).start();
            if (p != null && i < p.strips.size() && p.strips.get(i) != null) p.strips.get(i).animate().alpha(alpha).setDuration(200).start();
        }
    }

    /**
     * The Watch page follows focus like a streaming app's home: the title, its year, kind, runtime, rating and genres,
     * the story, then its scene in colour drifting slowly in; when focus rests on it, its trailer plays behind.
     */
    private void focusTitle(Tile t) {
        stopTrailer();
        JSONObject info = FreshPicks.info(activity, t.key);
        watchKicker.setText(t.from);
        watchTitle.setText(t.title);
        List<String> bits = new ArrayList<>();
        if (info != null) {
            if (info.has("imdb")) bits.add("IMDb " + info.optDouble("imdb"));
            if (info.has("year")) bits.add(String.valueOf(info.optInt("year")));
            bits.add(info.optString("kind", ""));
            int min = info.optInt("runtime", 0);
            if (min > 0) bits.add(min >= 60 ? (min / 60) + "h " + (min % 60) + "m" : min + "m");
            if (info.has("cert")) bits.add(info.optString("cert"));
            JSONArray g = info.optJSONArray("genres");
            if (g != null && g.length() > 0) {
                List<String> names = new ArrayList<>();
                for (int i = 0; i < g.length(); i++) names.add(g.optString(i));
                bits.add(TextUtils.join(", ", names));
            }
        }
        bits.add(appName(t.pkg));
        bits.removeIf(String::isEmpty);
        watchMeta.setText(TextUtils.join("   ·   ", bits));
        String about = info == null ? "" : info.optString("about", "");
        watchAbout.setText(about);
        watchAbout.setVisibility(about.isEmpty() ? GONE : VISIBLE);
        if (pendingBackdrop != null) handler.removeCallbacks(pendingBackdrop);
        pendingBackdrop = () -> {
            if (!open || page != 1) return;
            String want = t.key;
            backdropKey = want;
            SCENES.execute(() -> {
                Bitmap b = image("scenes", want, 1);
                handler.post(() -> { if (b != null && open && page == 1 && want.equals(backdropKey)) crossfade(b, true); });
            });
        };
        handler.postDelayed(pendingBackdrop, 200);

    }

    /** Trailers were taken out (a WebView cost ~150-200 MB on this 1 GB TV); nothing plays, nothing to stop. */
    private void stopTrailer() {
    }

    private String appName(String pkg) {
        try {
            return activity.getPackageManager().getApplicationLabel(activity.getPackageManager().getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private void crossfade(Bitmap b) {
        crossfade(b, false);
    }

    /** drift: the picture leans in slowly once, like a streaming app's hero, and then stays still. */
    private void crossfade(Bitmap b, boolean drift) {
        if (backA == null) return;
        ImageView front = backAFront ? backA : backB, back = backAFront ? backB : backA;
        back.animate().cancel();
        front.animate().cancel();
        if (front.getAlpha() > 0.99f && front.getDrawable() instanceof android.graphics.drawable.BitmapDrawable
                && ((android.graphics.drawable.BitmapDrawable) front.getDrawable()).getBitmap() == b) return;
        // Both pictures sit under the shades; one fades in while the other fades out, so neither order shows black.
        back.setImageBitmap(b);
        back.setScaleX(1f);
        back.setScaleY(1f);
        back.animate().alpha(1f).setDuration(420).setStartDelay(0).withLayer().start();
        front.animate().alpha(0f).setDuration(420).setStartDelay(80).withLayer().start();
        if (drift) {
            back.setPivotX(back.getWidth() * 0.7f);
            back.setPivotY(back.getHeight() * 0.4f);
            back.animate().scaleX(1.07f).scaleY(1.07f).setDuration(12_000).setInterpolator(new DecelerateInterpolator(1.2f));
        }
        backAFront = !backAFront;
    }

    private Page buildSports() {
        Page p = new Page(pageFrame());
        sportsBody = column();
        sportsBody.setClipChildren(false);
        LayoutParams blp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        blp.leftMargin = dp(48);
        blp.topMargin = dp(62);
        p.view.addView(sportsBody, blp);
        fillSports(p);
        return p;
    }

    private void fillSports(Page p) {
        sportsBody.removeAllViews();
        p.rows.clear();
        p.strips.clear();
        sportsBody.addView(kicker(activity.getString(R.string.discover_cricket)));
        List<Sports.Match> matches = Sports.cachedMatches();
        if (matches == null || matches.isEmpty()) {
            TextView none = label(15, 0x99FFFFFF, R.font.outfit_regular);
            none.setText(matches == null ? R.string.discover_loading : R.string.discover_no_cricket);
            sportsBody.addView(none, topMargin(10));
        } else {
            FrameLayout window = new FrameLayout(activity);
            window.setClipChildren(false);
            LinearLayout strip = new LinearLayout(activity);
            strip.setClipChildren(false);
            strip.setClipToPadding(false);
            window.addView(strip, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            sportsBody.addView(window, topMargin(10));
            List<View> cells = new ArrayList<>();
            for (Sports.Match m : matches) {
                View card = matchCard(m);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(250), dp(128));
                lp.setMarginEnd(dp(14));
                strip.addView(card, lp);
                cells.add(card);
            }
            p.addRow(cells, strip);
        }

        sportsBody.addView(kicker(activity.getString(R.string.discover_f1)), topMargin(26));
        Sports.Race race = Sports.cachedRace();
        if (race == null) {
            TextView none = label(15, 0x99FFFFFF, R.font.outfit_regular);
            none.setText(R.string.discover_loading);
            sportsBody.addView(none, topMargin(10));
        } else {
            View card = raceCard(race);
            sportsBody.addView(card, new LinearLayout.LayoutParams(dp(620), ViewGroup.LayoutParams.WRAP_CONTENT) {{
                topMargin = dp(10);
            }});
            List<View> one = new ArrayList<>();
            one.add(card);
            p.addRow(one, null);
        }
    }

    private View matchCard(Sports.Match m) {
        LinearLayout card = glassCard();
        TextView league = label(10, 0x99FFFFFF, R.font.outfit_medium);
        league.setAllCaps(true);
        league.setLetterSpacing(0.14f);
        String paused = "in".equals(m.state) ? Sports.breakName(m.status) : null;
        league.setText(m.live() ? activity.getString(R.string.match_live) + "  ·  " + m.league
                : paused != null ? m.status + "  ·  " + m.league : m.league);
        if (m.live()) {
            league.setCompoundDrawablesRelativeWithIntrinsicBounds(dot(0xFFFF3B3B), null, null, null);
            league.setCompoundDrawablePadding(dp(6));
        }
        card.addView(league);
        for (Sports.Team t : m.teams) {
            LinearLayout line = new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            TextView name = label(15, 0xFFFFFFFF, R.font.outfit_medium);
            name.setText(t.abbr);
            line.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView score = label(15, 0xFFFFFFFF, R.font.outfit_regular);
            score.setText(t.score.isEmpty() ? "–" : t.score);
            line.addView(score);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            card.addView(line, lp);
        }
        TextView summary = label(12, 0xB3FFFFFF, R.font.outfit_regular);
        summary.setText(m.summary);
        card.addView(summary, topMargin(8));
        card.setOnClickListener(v -> openApp(HOTSTAR));
        return card;
    }

    private View raceCard(Sports.Race race) {
        LinearLayout card = glassCard();
        card.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout left = column();
        card.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        TextView name = label(18, 0xFFFFFFFF, R.font.outfit_medium);
        name.setText(race.name);
        left.addView(name);
        TextView place = label(12, 0x99FFFFFF, R.font.outfit_regular);
        place.setText(race.place);
        left.addView(place, topMargin(4));
        Instant now = Instant.now();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.getDefault()).withZone(ZoneId.systemDefault());
        boolean nextMarked = false;
        for (Sports.Session s : race.sessions) {
            boolean done = s.start.plus(Duration.ofHours(2)).isBefore(now);
            boolean next = !done && !nextMarked;
            if (next) nextMarked = true;
            TextView line = label(13, done ? 0x66FFFFFF : next ? 0xFFFFFFFF : 0xB3FFFFFF, next ? R.font.outfit_medium : R.font.outfit_regular);
            String when = fmt.format(s.start);
            if (next) {
                Duration d = Duration.between(now, s.start);
                when += d.isNegative() ? "  ·  " + activity.getString(R.string.match_live)
                        : "  ·  " + activity.getString(R.string.discover_in_time, d.toHours(), d.toMinutes() % 60);
            }
            line.setText(s.name + "   " + when);
            left.addView(line, topMargin(6));
        }
        if (!race.table.isEmpty()) {
            LinearLayout right = column();
            card.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView head = label(10, 0x99FFFFFF, R.font.outfit_medium);
            head.setAllCaps(true);
            head.setLetterSpacing(0.14f);
            head.setText(R.string.discover_f1_table);
            right.addView(head);
            for (String r : race.table) {
                TextView t = label(13, 0xD9FFFFFF, R.font.outfit_regular);
                t.setText(r);
                right.addView(t, topMargin(7));
            }
        }
        return card;
    }

    private LinearLayout glassCard() {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(13), dp(16), dp(13));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x8C0A0A0C);
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(1)), 0x1FFFFFFF);
        card.setBackground(bg);
        card.setFocusable(true);
        card.setDefaultFocusHighlightEnabled(false);
        card.setOnFocusChangeListener((v, focused) -> {
            bg.setStroke(Math.max(1, dp(1)), focused ? 0xCCFFFFFF : 0x1FFFFFFF);
            bg.setColor(focused ? 0xB31A1A1E : 0x8C0A0A0C);
            v.animate().scaleX(focused ? 1.04f : 1f).scaleY(focused ? 1.04f : 1f).setDuration(170)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
        });
        return card;
    }

    private GradientDrawable dot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        d.setSize(dp(7), dp(7));
        return d;
    }

    private TextView chip(String text) {
        TextView t = label(13, 0xD9FFFFFF, R.font.outfit_medium);
        t.setText(text);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(Math.max(1, dp(1)), 0x26FFFFFF);
        t.setBackground(bg);
        t.setFocusable(true);
        t.setDefaultFocusHighlightEnabled(false);
        t.setOnFocusChangeListener((v, focused) -> {
            bg.setColor(focused ? 0xF2FFFFFF : 0x1AFFFFFF);
            t.setTextColor(focused ? 0xFF000000 : 0xD9FFFFFF);
        });
        return t;
    }

    private void openTitle(Tile t) {
        String link = t.link.replace("www.netflix.com/title/", "www.netflix.com/watch/");
        ContinueStore.add(activity, t.key, t.title, t.pkg, link);
        SleepService.opened(t.pkg, link);
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(t.pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            openApp(t.pkg);
        }
    }

    private void openApp(String pkg) {
        Intent app = activity.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        if (app == null) app = activity.getPackageManager().getLaunchIntentForPackage(pkg);
        if (app != null) activity.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** Posters and scenes decode here, off the main thread, so opening the page and moving along it never stall. */
    private static final java.util.concurrent.ExecutorService TILES = java.util.concurrent.Executors.newSingleThreadExecutor();
    /** The focused title's full scene has its own lane, so it never waits behind a page of posters. */
    private static final java.util.concurrent.ExecutorService SCENES = java.util.concurrent.Executors.newSingleThreadExecutor();
    private String backdropKey;

    /** Decodes in the background and fades the picture in; the tile's dark rounded shape shows until then. */
    private void loadInto(ImageView v, String kind, String key, int sample) {
        String tag = kind + "/" + key;
        v.setTag(tag);
        TILES.execute(() -> {
            if (!open) return;
            Bitmap b = image(kind, key, sample);
            if (b == null) return;
            handler.post(() -> {
                if (!open || !tag.equals(v.getTag())) return;
                v.setImageBitmap(b);
                v.setAlpha(0f);
                v.animate().alpha(1f).setDuration(160).start();
            });
        });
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

    private String greeting() {
        int h = LocalTime.now().getHour();
        int res = h < 5 ? R.string.discover_night : h < 12 ? R.string.discover_morning
                : h < 17 ? R.string.discover_afternoon : h < 22 ? R.string.discover_evening : R.string.discover_night;
        return activity.getString(res);
    }

    // ---- paging and focus --------------------------------------------------------------------------

    /**
     * Scrolls the long page to section {@code to} (0 Today, 1 Watch, 2 Sports) and focuses its row and column. The
     * page slides; the scene behind follows the section (the trailer only plays on Watch).
     */
    private void showSection(int to, int landRow, int landCol) {
        Page next = pages[to];
        float y = -to * (float) getResources().getDisplayMetrics().heightPixels;
        if (stage.getTranslationY() != y) {
            stage.animate().cancel();
            stage.animate().translationY(y).setDuration(300).setInterpolator(new DecelerateInterpolator(2.2f)).start();
        }
        if (to != 1) stopTrailer();
        if (hint != null) hint.animate().alpha(to == 1 ? 0f : 1f).setDuration(200).start();   // the rows reach it there
        if (to != page && to != 1) crossfade(todayLook);
        page = to;
        for (int i = 0; sectionIndex != null && i < sectionIndex.getChildCount(); i++) {
            TextView t = (TextView) sectionIndex.getChildAt(i);
            boolean on = i == to;
            t.setTextColor(on ? 0xFF000000 : 0x80FFFFFF);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(on ? 0xE6FFFFFF : 0x00000000);
            t.setBackground(bg);
        }
        row = next.rows.isEmpty() ? -1 : Math.max(0, Math.min(landRow, next.rows.size() - 1));
        col = landCol;
        focusCell();
    }

    /** The next (+1) or previous (-1) section that has something to focus, at its first row. */
    private void jumpSection(int dir) {
        int to = page + dir;
        while (to >= 0 && to < pages.length && pages[to].rows.isEmpty() && to != 2) to += dir;
        if (to < 0 || to >= pages.length) return;
        showSection(to, firstRow(to), 0);
        playSoundEffect(dir > 0 ? SoundEffectConstants.NAVIGATION_DOWN : SoundEffectConstants.NAVIGATION_UP);
    }

    /** The first row focus stops at in a section: in Today that is the first headline, not the sleep chips. */
    private int firstRow(int section) {
        return section == 0 && pages[0].rows.size() > 1 ? 1 : 0;
    }

    private void focusCell() {
        Page p = pages[page];
        if (row < 0 || p.rows.isEmpty()) {
            requestFocus();
            return;
        }
        List<View> cells = p.rows.get(row);
        col = Math.max(0, Math.min(col, cells.size() - 1));
        View v = cells.get(col);
        v.requestFocus();
        LinearLayout strip = p.strips.get(row);
        if (strip != null) keepInWindow(strip, v);
        if (page == 1) scrollWatchRows();
    }

    /** Slides a long row sideways so the focused cell stays inside the screen with a little of the next one showing. */
    private void keepInWindow(LinearLayout strip, View cell) {
        int screen = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        int visible = screen - dp(48) - dp(40);
        float tx = strip.getTranslationX();
        int left = cell.getLeft(), right = cell.getRight();
        if (left == 0 && right == 0) return;   // not laid out yet; the first cell needs no slide anyway
        float target = tx;
        if (right + tx > visible - dp(60)) target = visible - dp(60) - right;
        if (left + tx < 0) target = -left;
        target = Math.min(0, target);
        if (target != tx) strip.animate().translationX(target).setDuration(240).setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    /** Column in the row {@code to} nearest on screen to the focused cell, so Up and Down go straight up and down. */
    private int nearestCol(List<View> from, int fromCol, List<View> to) {
        if (from == null || from.isEmpty() || to.size() == 1) return 0;
        int[] a = new int[2];
        from.get(Math.min(fromCol, from.size() - 1)).getLocationOnScreen(a);
        int x = a[0];
        int best = 0, bestD = Integer.MAX_VALUE;
        for (int i = 0; i < to.size(); i++) {
            to.get(i).getLocationOnScreen(a);
            int d = Math.abs(a[0] - x);
            if (d < bestD) {
                bestD = d;
                best = i;
            }
        }
        return best;
    }

    /** Every key goes through here while the page is open: MainActivity hands them over before Home sees them. */
    boolean handleKey(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (!down) close();
            return true;
        }
        Page p = pages[page];
        if (p == null) return true;
        List<View> cells = row >= 0 && row < p.rows.size() ? p.rows.get(row) : null;
        if (down && code != KeyEvent.KEYCODE_DPAD_CENTER) untouched = false;
        // Sections are a jump away: holding Up or Down (its first repeat), Channel up and down, or rewind and
        // fast-forward go to the previous or next section's first row. A tap still moves one row.
        boolean jumpDown = code == KeyEvent.KEYCODE_CHANNEL_DOWN || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || code == KeyEvent.KEYCODE_PAGE_DOWN || (code == KeyEvent.KEYCODE_DPAD_DOWN && event.getRepeatCount() > 0);
        boolean jumpUp = code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_MEDIA_REWIND
                || code == KeyEvent.KEYCODE_PAGE_UP || (code == KeyEvent.KEYCODE_DPAD_UP && event.getRepeatCount() > 0);
        if (down && event.getRepeatCount() == 0) pressSection = page;
        if (jumpDown || jumpUp) {
            // A held arrow jumps once, and not at all when its first press already crossed into another section.
            boolean held = code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_UP;
            if (down && (!held || (event.getRepeatCount() == 1 && page == pressSection))) jumpSection(jumpDown ? 1 : -1);
            return true;
        }
        // Today's row 0 is the sleep chips, a column to the left of the headlines (rows 1 and on).
        boolean chips = page == 0 && row == 0 && p.rows.size() > 1;
        switch (code) {
            // Left and Right move along a row; Right past its end goes back Home. From a headline Left goes to the
            // sleep chips beside it, and Right past the last chip comes back to that headline.
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!down) return true;
                if (cells != null && col > 0) {
                    col--;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT);
                } else if (page == 0 && row >= 1) {
                    chipReturn = row;
                    row = 0;
                    col = p.rows.get(0).size() - 1;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_LEFT);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (!down) return true;
                if (cells != null && col < cells.size() - 1) {
                    col++;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT);
                } else if (chips) {
                    row = Math.min(chipReturn, p.rows.size() - 1);
                    col = 0;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_RIGHT);
                } else if (event.getRepeatCount() == 0) {
                    close();
                }
                return true;
            // Up and Down go row to row down the long page, from one section into the next.
            case KeyEvent.KEYCODE_DPAD_UP:
                if (!down) return true;
                if (chips) {
                    row = Math.min(chipReturn, p.rows.size() - 1);
                    col = 0;
                    focusCell();
                } else if (row > firstRow(page)) {
                    col = nearestCol(cells, col, p.rows.get(row - 1));
                    row--;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_UP);
                } else if (page > 0) {
                    int to = page - 1;
                    while (to > 0 && pages[to].rows.isEmpty()) to--;
                    showSection(to, pages[to].rows.size() - 1, 0);
                    playSoundEffect(SoundEffectConstants.NAVIGATION_UP);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!down) return true;
                if (chips) {
                    row = Math.min(chipReturn, p.rows.size() - 1);
                    col = 0;
                    focusCell();
                } else if (row >= 0 && row < p.rows.size() - 1) {
                    col = nearestCol(cells, col, p.rows.get(row + 1));
                    row++;
                    focusCell();
                    playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN);
                } else if (page < pages.length - 1 && event.getRepeatCount() == 0) {
                    int to = page + 1;
                    while (to < pages.length - 1 && pages[to].rows.isEmpty()) to++;
                    showSection(to, firstRow(to), 0);
                    playSoundEffect(SoundEffectConstants.NAVIGATION_DOWN);
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (!down && !event.isCanceled() && cells != null) {
                    View v = cells.get(Math.min(col, cells.size() - 1));
                    v.playSoundEffect(SoundEffectConstants.CLICK);
                    v.performClick();
                }
                return true;
            default:
                return false;   // volume, media and the rest do what they always do
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (open && handleKey(event)) return true;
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
                        + "&current=temperature_2m,weather_code&hourly=temperature_2m,weather_code"
                        + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=2&timezone=auto");
                if (w != null) {
                    cachedWeather = w;
                    weatherAt = SystemClock.elapsedRealtime();
                    handler.post(() -> { if (open) showWeather(w); });
                }
            }
            if (wantNews) {
                String list = headlines();
                if (list != null) {
                    cachedNews = list;
                    newsAt = SystemClock.elapsedRealtime();
                    handler.post(() -> {
                        if (!open || pages[0] == null) return;
                        boolean onNews = page == 0 && row > 0;
                        fillHeadlines(pages[0], list);
                        if (page == 0 && untouched) {
                            row = 1;
                            col = 0;
                            post(this::focusCell);   // after the new rows are laid out, or the focus does not show
                            return;
                        }
                        if (onNews) {
                            row = Math.min(row, pages[0].rows.size() - 1);
                            focusCell();
                        }
                    });
                }
            }
        }, "discover").start();
    }

    private void askSports() {
        if (sportsAsked) return;
        sportsAsked = true;
        long now = SystemClock.elapsedRealtime();
        if (!Sports.due(now)) return;
        new Thread(() -> {
            Sports.refresh(now, follow);
            handler.post(() -> {
                if (!open || pages[2] == null) return;
                fillSports(pages[2]);
                if (page == 2) {
                    row = pages[2].rows.isEmpty() ? -1 : 0;
                    col = 0;
                    focusCell();
                }
            });
        }, "discover-sports").start();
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
            JSONObject hours = o.optJSONObject("hourly");
            if (hours == null || hourly == null) return;
            hourly.removeAllViews();
            JSONArray times = hours.getJSONArray("time"), temps = hours.getJSONArray("temperature_2m"), codes = hours.getJSONArray("weather_code");
            String nowHour = cur.optString("time");
            nowHour = nowHour.length() >= 13 ? nowHour.substring(0, 13) : nowHour;
            int start = 0;
            while (start < times.length() && times.getString(start).substring(0, 13).compareTo(nowHour) <= 0) start++;
            for (int i = start; i < Math.min(times.length(), start + 6); i++) {
                LinearLayout cell = column();
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView hr = label(11, 0x99FFFFFF, R.font.outfit_medium);
                int h = Integer.parseInt(times.getString(i).substring(11, 13));
                hr.setText(h == 0 ? "12 AM" : h < 12 ? h + " AM" : h == 12 ? "12 PM" : (h - 12) + " PM");
                cell.addView(hr);
                ImageView icon = new ImageView(activity);
                icon.setImageResource(weatherIconBig(codes.getInt(i)));
                icon.setAlpha(0.85f);
                LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(dp(18), dp(18));
                il.topMargin = dp(6);
                cell.addView(icon, il);
                TextView tv = label(13, 0xE6FFFFFF, R.font.outfit_regular);
                tv.setText(Math.round(temps.getDouble(i)) + "°");
                cell.addView(tv, topMargin(5));
                LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(dp(54), ViewGroup.LayoutParams.WRAP_CONTENT);
                hourly.addView(cell, cl);
            }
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

    /**
     * Five headlines that come with a summary, newest feed first (NEWS), as lines of title, summary, source and time
     * (FIELD between them), or null when no feed answered.
     */
    private static String headlines() {
        StringBuilder out = new StringBuilder();
        int n = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] feed : NEWS) {
            String rss = get(feed[0]);
            if (rss == null) continue;
            Matcher item = Pattern.compile("<item>(.*?)</item>", Pattern.DOTALL).matcher(rss);
            while (item.find() && n < 5) {
                String body = item.group(1);
                String title = clean(tag(body, "title")), about = clean(tag(body, "description"));
                if (title.isEmpty() || about.length() < 40 || !seen.add(title.toLowerCase(Locale.ROOT))) continue;
                long when = 0;
                try {
                    when = java.time.ZonedDateTime.parse(tag(body, "pubDate").trim(),
                            DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                } catch (Exception ignored) {
                }
                if (out.length() > 0) out.append("\n");
                out.append(title).append(FIELD).append(about).append(FIELD).append(feed[1]).append(FIELD).append(when == 0 ? "" : String.valueOf(when));
                n++;
            }
            if (n >= 5) break;
        }
        return n == 0 ? null : out.toString();
    }

    private static String tag(String body, String name) {
        Matcher m = Pattern.compile("<" + name + "[^>]*>(.*?)</" + name + ">", Pattern.DOTALL).matcher(body);
        return m.find() ? m.group(1) : "";
    }

    /** CDATA, markup and entities out; one line. */
    private static String clean(String s) {
        s = s.replace("<![CDATA[", "").replace("]]>", "");
        s = android.text.Html.fromHtml(s, android.text.Html.FROM_HTML_MODE_LEGACY).toString();
        s = s.replaceAll("<[^>]+>", "").replace('\n', ' ').replace(FIELD, " ").replaceAll("\\s+", " ").trim();
        return s;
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
                // Appearance Colour: the scene in colour; Mono keeps the black-and-white one.
                try (InputStream in = FreshPicks.open(a, Appearance.colour(a) ? "scenes" : "backdrops", trendingKey)) {
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    o.inSampleSize = Appearance.colour(a) ? 1 : 2;   // the colour scene is already 960x540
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

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(activity);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView kicker(String text) {
        TextView k = label(11, 0x99FFFFFF, R.font.outfit_medium);
        k.setAllCaps(true);
        k.setLetterSpacing(0.2f);
        k.setText(text);
        return k;
    }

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
