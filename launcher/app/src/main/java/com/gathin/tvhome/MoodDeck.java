package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * minimal_home's "Don't have time to browse?": a deck of mood cards for nights you can't pick. Left skips a mood;
 * Right or OK spins the mood's posters like a slot-machine reel, lands on one title, counts down from three and
 * waits on it, a carousel of the picks so far: Left goes back to the one before, Right forward or spins a new one,
 * Up and Down change the category (the mood) and land a pick from it, OK opens it in its app, Back returns to the
 * deck. Nothing opens by itself.
 * Moods, titles, posters and backdrops come from assets/moods (moods.json); a title whose app is not installed is
 * left out. The host shows the backdrop (a darkened black-and-white scene) behind the deck via {@link Host}.
 */
final class MoodDeck extends FrameLayout {

    interface Host {
        /** Show this title's backdrop behind the deck (assets/moods/backdrops/<key>.jpg), or null to hide it. */
        void onDeckBackdrop(String key, int moodColor, boolean colour);
        /** Up from the deck: back to the apps above. */
        void onDeckUp();
        void onDeckFocused();
    }

    static final class Title {
        final String key, name, pkg, link;

        Title(String key, String name, String pkg, String link) {
            this.key = key;
            this.name = name;
            this.pkg = pkg;
            this.link = link;
        }
    }

    static final class Mood {
        final String name;
        final int color;
        final List<Title> titles;
        /** A line under the name ("Thrillers that won't let go"); empty for the bundled moods. */
        final String line;

        Mood(String name, int color, List<Title> titles) {
            this(name, color, titles, "");
        }

        Mood(String name, int color, List<Title> titles, String line) {
            this.name = name;
            this.color = color;
            this.titles = titles;
            this.line = line;
        }
    }

    /** Reads assets/moods/moods.json; titles whose app is missing are dropped, and so are moods left empty. */
    static List<Mood> load(Context ctx, boolean keepMissing) {
        List<Mood> moods = new ArrayList<>();
        try (InputStream in = ctx.getAssets().open("moods/moods.json")) {
            byte[] buf = new byte[in.available()];
            int read = 0;
            while (read < buf.length) {
                int n = in.read(buf, read, buf.length - read);
                if (n < 0) break;
                read += n;
            }
            JSONObject root = new JSONObject(new String(buf, 0, read, "UTF-8"));
            JSONObject all = root.getJSONObject("titles");
            PackageManager pm = ctx.getPackageManager();
            Map<String, Title> titles = new LinkedHashMap<>();
            for (Iterator<String> it = all.keys(); it.hasNext(); ) {
                String key = it.next();
                JSONObject t = all.getJSONObject(key);
                String pkg = t.getString("package");
                if (!keepMissing) {
                    try {
                        pm.getApplicationInfo(pkg, 0);
                    } catch (PackageManager.NameNotFoundException e) {
                        continue;
                    }
                }
                if (keepMissing || pm.getApplicationEnabledSetting(pkg) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                    titles.put(key, new Title(key, t.getString("title"), pkg, t.getString("link")));
                }
            }
            // This week's fresh picks (FreshPicks) lead the deck as their own mood.
            List<Title> fresh = new ArrayList<>();
            for (Map.Entry<String, JSONObject> f : FreshPicks.load(ctx).entrySet()) {
                JSONObject t = f.getValue();
                String pkg = t.getString("package");
                if (!keepMissing) {
                    try {
                        pm.getApplicationInfo(pkg, 0);
                    } catch (PackageManager.NameNotFoundException e) {
                        continue;
                    }
                }
                Title title = new Title(f.getKey(), t.getString("title"), pkg, t.getString("link"));
                fresh.add(title);
                titles.put(f.getKey(), title);
            }
            if (fresh.size() >= 3) moods.add(new Mood(ctx.getString(R.string.mood_fresh), 0xFF9AA7FF, fresh));
            // Today's curations (DailyMoods) come next: new themes and new titles every day.
            for (JSONObject m : DailyMoods.load(ctx)) {
                List<Title> today = new ArrayList<>();
                JSONArray ts = m.getJSONArray("titles");
                for (int k = 0; k < ts.length(); k++) {
                    JSONObject t = ts.getJSONObject(k);
                    String pkg = t.getString("package");
                    if (!keepMissing) {
                        try {
                            pm.getApplicationInfo(pkg, 0);
                        } catch (PackageManager.NameNotFoundException e) {
                            continue;
                        }
                    }
                    Title title = new Title(t.getString("key"), t.getString("title"), pkg, t.getString("link"));
                    today.add(title);
                    titles.put(title.key, title);
                }
                if (today.size() >= 3) moods.add(new Mood(m.getString("name"), Color.parseColor(m.getString("color")), today, m.optString("line")));
            }
            int curated = moods.size();
            JSONArray list = root.getJSONArray("moods");
            for (int i = 0; i < list.length(); i++) {
                JSONObject m = list.getJSONObject(i);
                List<Title> in2 = new ArrayList<>();
                Object keys = m.get("titles");
                if ("all".equals(keys)) {
                    in2.addAll(titles.values());
                } else {
                    JSONArray ks = (JSONArray) keys;
                    for (int k = 0; k < ks.length(); k++) {
                        Title t = titles.get(ks.getString(k));
                        if (t != null) in2.add(t);
                    }
                }
                if (!in2.isEmpty()) moods.add(new Mood(m.getString("name"), Color.parseColor(m.getString("color")), in2));
            }
            // The bundled moods change places every day, and so do the posters on each card, so the deck never looks
            // the same two days running.
            Random day = new Random(java.time.LocalDate.now().toEpochDay());
            Collections.shuffle(moods.subList(curated, moods.size()), day);
            for (int i = curated; i < moods.size(); i++) Collections.shuffle(moods.get(i).titles, day);
        } catch (Exception ignored) {
            // No moods file or a broken one: no deck.
        }
        return moods;
    }

    private static final int COUNTDOWN_MS = 3000;

    private List<Mood> moods;
    private final Host host;
    private final float density;
    private final boolean motion;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final LruCache<String, Bitmap> posters = new LruCache<String, Bitmap>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    private final FrameLayout stack;
    private final View glow;
    private final FrameLayout[] cards = new FrameLayout[3];
    private final FrameLayout reel;
    private final ImageView reelPoster;
    private final TextView reelTitle, countdownText, hint, carousel;
    private final View countdownBar, countdownTrack;
    private final LinearLayout dots;
    private LinearLayout chipRow;

    private int top;
    /** 0 deck, 1 spinning, 2 counting down. */
    private int state;
    private Title picked;
    /** The picks this spin session landed on, oldest first, and the one showing; Left and Right move through them. */
    private final List<Title> history = new ArrayList<>();
    private int at = -1;
    private ImageView prevPoster, nextPoster;
    private TextView heading, subtitle, about;
    /** The carousel's categories: one chip per mood, the current one lit; Up and Down move along them. */
    private LinearLayout categories;
    private FrameLayout categoryWindow;
    /** The next reel is a short one: a category change, not a fresh spin. */
    private boolean quickReel;
    private int spinTick;

    private final int cardW, cardH;

    MoodDeck(Context ctx, List<Mood> moods, Host host, boolean motion, int height) {
        super(ctx);
        this.moods = moods;
        this.host = host;
        this.motion = motion;
        density = getResources().getDisplayMetrics().density;
        setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height));
        setFocusable(true);
        setFocusableInTouchMode(true);
        // No grey focus box: the deck shows focus by being the page you're on.
        setDefaultFocusHighlightEnabled(false);
        setClipChildren(false);
        setClipToPadding(false);
        cardW = dp(520);
        cardH = dp(260);

        heading = text(28, 0xFFFFFFFF, R.font.outfit_light);
        heading.setText(R.string.mood_heading);
        addView(heading, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START, dp(14), dp(22)));
        subtitle = text(14, 0x8CFFFFFF, R.font.outfit_regular);
        subtitle.setText(R.string.mood_subtitle);
        addView(subtitle, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START, dp(15), dp(60)));

        // The mood's colour as a soft light behind the cards: an ellipse that fades out well inside its own box,
        // so no edge of it is ever cut off.
        glow = new View(ctx);
        glow.setScaleX(1.9f);
        addView(glow, lp(dp(420), dp(380), Gravity.CENTER, 0, dp(10)));

        stack = new FrameLayout(ctx);
        stack.setClipChildren(false);
        addView(stack, lp(cardW, cardH, Gravity.CENTER, 0, dp(10)));
        for (int i = 2; i >= 0; i--) {
            cards[i] = new FrameLayout(ctx);
            stack.addView(cards[i], new FrameLayout.LayoutParams(cardW, cardH));
        }

        reel = new FrameLayout(ctx);
        reel.setVisibility(INVISIBLE);
        reel.setClipChildren(true);
        reelPoster = new ImageView(ctx);
        reelPoster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        reelPoster.setClipToOutline(true);
        reelPoster.setBackground(round(0xFF111111, dp(14)));
        reelPoster.setElevation(dp(10));
        reel.addView(reelPoster, lp(dp(130), dp(195), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(74)));
        // The carousel: the pick before and the one after, smaller and dim on either side.
        prevPoster = sidePoster(ctx);
        nextPoster = sidePoster(ctx);
        FrameLayout.LayoutParams pl = lp(dp(90), dp(135), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(104));
        pl.leftMargin = -dp(65 + 45 + 30);   // centre to centre: half of each poster and a gap
        reel.addView(prevPoster, 0, pl);
        FrameLayout.LayoutParams nl = lp(dp(90), dp(135), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(104));
        nl.leftMargin = dp(65 + 45 + 30);
        reel.addView(nextPoster, 0, nl);
        reelTitle = text(24, 0xFFFFFFFF, R.font.outfit_regular);
        reelTitle.setGravity(Gravity.CENTER);
        reel.addView(reelTitle, lp(dp(600), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(282)));
        countdownText = text(14, 0xB3FFFFFF, R.font.outfit_medium);
        countdownText.setGravity(Gravity.CENTER);
        countdownText.setLetterSpacing(0.04f);
        reel.addView(countdownText, lp(dp(600), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(314)));
        about = text(13, 0x99FFFFFF, R.font.outfit_regular);
        about.setGravity(Gravity.CENTER);
        about.setSingleLine(false);
        about.setMaxLines(2);
        about.setEllipsize(android.text.TextUtils.TruncateAt.END);
        about.setLineSpacing(dp(2), 1f);
        reel.addView(about, lp(dp(560), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(336)));
        // The categories along the top, where the heading was.
        categoryWindow = new FrameLayout(ctx);
        categoryWindow.setClipChildren(true);
        categories = new LinearLayout(ctx);
        categories.setGravity(Gravity.CENTER_VERTICAL);
        categoryWindow.addView(categories, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));
        reel.addView(categoryWindow, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(34), Gravity.TOP | Gravity.START, 0, dp(26)));
        countdownTrack = new View(ctx);
        countdownTrack.setBackground(round(0x33FFFFFF, dp(2)));
        reel.addView(countdownTrack, lp(dp(200), dp(3), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(380)));
        countdownBar = new View(ctx);
        countdownBar.setPivotX(0);
        reel.addView(countdownBar, lp(dp(200), dp(3), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(380)));
        carousel = text(12, 0x99FFFFFF, R.font.outfit_medium);
        carousel.setGravity(Gravity.CENTER);
        carousel.setVisibility(INVISIBLE);
        reel.addView(carousel, lp(dp(700), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(378)));
        addView(reel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Below the card: one dot per mood, then the two keys as chips.
        dots = new LinearLayout(ctx);
        dots.setGravity(Gravity.CENTER);
        addView(dots, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, -dp(58)));
        LinearLayout chips = new LinearLayout(ctx);
        chips.setGravity(Gravity.CENTER);
        chips.addView(chip("\u25C0", R.string.mood_chip_skip));
        View gap = new View(ctx);
        chips.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        chips.addView(chip("OK", R.string.mood_chip_spin));
        hint = new TextView(ctx);   // kept so the spin can fade the chips with it
        addView(chips, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, -dp(22)));
        chipRow = chips;

        bindAll(false);
        setOnFocusChangeListener((v, focused) -> {
            if (focused) {
                warm(current());
                host.onDeckFocused();
                showBackdropFor(current().titles.get(0));
            } else {
                cancelSpin();
                host.onDeckBackdrop(null, 0, false);
            }
        });
    }

    /** Home went to the background: the posters decode again in a moment, and another app needs the memory now. */
    void trim() {
        posters.evictAll();
    }

    /** New moods (this week's fresh picks came in): back to the first card. Not while a spin runs. */
    void setMoods(List<Mood> fresh) {
        if (state != 0 || fresh.isEmpty()) return;
        moods = fresh;
        top = 0;
        bindAll(false);
    }

    private Mood current() {
        return moods.get(top % moods.size());
    }

    // ---- cards -------------------------------------------------------------------------------------

    /** One dot per mood, the current one wide and in its colour. */
    private void bindDots() {
        dots.removeAllViews();
        int now = top % moods.size();
        for (int i = 0; i < moods.size(); i++) {
            View d = new View(getContext());
            boolean on = i == now;
            d.setBackground(round(on ? moods.get(i).color : 0x40FFFFFF, dp(3)));
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(on ? dp(18) : dp(6), dp(6));
            l.setMarginStart(dp(3));
            l.setMarginEnd(dp(3));
            dots.addView(d, l);
        }
    }

    private View chip(String key, int label) {
        LinearLayout c = new LinearLayout(getContext());
        c.setGravity(Gravity.CENTER_VERTICAL);
        TextView k = text(11, 0xE6FFFFFF, R.font.outfit_medium);
        k.setText(key);
        k.setGravity(Gravity.CENTER);
        GradientDrawable kb = round(0x26FFFFFF, dp(5));
        k.setBackground(kb);
        k.setPadding(dp(7), dp(3), dp(7), dp(3));
        c.addView(k);
        TextView t = text(12, 0x99FFFFFF, R.font.outfit_medium);
        t.setText(label);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.setMarginStart(dp(7));
        c.addView(t, tl);
        return c;
    }

    private void bindAll(boolean animate) {
        for (int i = 0; i < 3; i++) bindCard(cards[i], moods.get((top + i) % moods.size()));
        for (int i = 0; i < 3; i++) place(cards[i], i, animate);
        bindDots();
        int c = current().color;
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(dp(185));
        g.setColors(new int[]{(c & 0x00FFFFFF) | 0x47000000, (c & 0x00FFFFFF) | 0x14000000, 0x00000000});
        glow.setBackground(g);
    }

    /** Depth i: 0 on top, 1 and 2 peek out to the right behind it. */
    private void place(View card, int i, boolean animate) {
        float tx = dp(30) * i, s = 1f - 0.06f * i, a = i == 0 ? 1f : i == 1 ? 0.55f : 0.28f;
        card.setTranslationZ(-i);
        if (animate && motion) {
            card.animate().translationX(tx).translationY(0).scaleX(s).scaleY(s).alpha(a).rotation(0)
                    .setDuration(320).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        } else {
            card.animate().cancel();
            card.setTranslationX(tx);
            card.setTranslationY(0);
            card.setScaleX(s);
            card.setScaleY(s);
            card.setAlpha(a);
            card.setRotation(0);
        }
    }

    private void bindCard(FrameLayout card, Mood mood) {
        card.removeAllViews();
        // Dark frosted glass with the mood's colour only as a soft light from one corner and a fine rim, so the deck
        // sits in Home's black and white instead of shouting over it.
        GradientDrawable glass = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF141418, 0xFF0A0A0C});
        glass.setCornerRadius(dp(24));
        glass.setStroke(Math.max(1, dp(1)), (mood.color & 0x00FFFFFF) | 0x59000000);
        card.setBackground(glass);
        card.setClipToOutline(true);
        View light = new View(getContext());
        GradientDrawable corner = new GradientDrawable();
        corner.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        corner.setGradientRadius(dp(300));
        corner.setGradientCenter(0f, 1f);
        corner.setColors(new int[]{(mood.color & 0x00FFFFFF) | 0x73000000, (mood.color & 0x00FFFFFF) | 0x1A000000, 0x00000000});
        light.setBackground(corner);
        card.addView(light, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View bar = new View(getContext());
        bar.setBackground(round(mood.color, dp(2)));
        card.addView(bar, lp(dp(28), dp(3), Gravity.TOP | Gravity.START, dp(30), dp(30)));
        // Up to four posters fanned on the right, the front one largest.
        int n = Math.min(4, mood.titles.size());
        for (int i = n - 1; i >= 0; i--) {
            ImageView p = new ImageView(getContext());
            p.setScaleType(ImageView.ScaleType.CENTER_CROP);
            p.setImageBitmap(poster(mood.titles.get(i).key, 2));
            p.setBackground(round(0xFF111111, dp(10)));
            p.setClipToOutline(true);
            p.setElevation(dp(10 - i * 2));
            p.setRotation(-6f + i * 7f);
            float s = 1f - i * 0.07f;
            FrameLayout.LayoutParams plp = lp(Math.round(dp(118) * s), Math.round(dp(177) * s), Gravity.CENTER_VERTICAL | Gravity.END, 0, 0);
            plp.rightMargin = dp(150) - i * dp(40);
            card.addView(p, plp);
        }
        TextView name = text(30, 0xFFFFFFFF, R.font.outfit_regular);
        name.setText(mood.name);
        name.setSingleLine(false);
        name.setMaxLines(2);
        name.setLineSpacing(dp(2), 1f);
        name.setMaxWidth(dp(220));
        card.addView(name, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START, dp(28), -dp(54)));
        TextView count = text(14, 0x99FFFFFF, R.font.outfit_medium);
        String many = getResources().getQuantityString(R.plurals.mood_titles, mood.titles.size(), mood.titles.size());
        count.setText(mood.line.isEmpty() ? many : mood.line + "  \u00B7  " + many);
        count.setMaxWidth(dp(250));
        count.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(count, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START, dp(30), -dp(26)));
    }

    /** Left: the top card flies off to the left with a tilt, and the next mood comes up. */
    private void nope() {
        View gone = cards[0];
        Runnable next = () -> {
            // The card that left goes to the back with the mood after the two still showing.
            top = (top + 1) % moods.size();
            warm(current());
            FrameLayout first = cards[0];
            cards[0] = cards[1];
            cards[1] = cards[2];
            cards[2] = first;
            stack.removeView(first);
            stack.addView(first, 0);
            bindCard(first, moods.get((top + 2) % moods.size()));
            place(first, 2, false);
            first.setAlpha(0f);
            first.animate().alpha(0.28f).setDuration(240).start();
            place(cards[0], 0, true);
            place(cards[1], 1, true);
            bindGlow();
            bindDots();
            showBackdropFor(current().titles.get(0));
        };
        if (!motion) {
            next.run();
            return;
        }
        gone.animate().translationX(-dp(620)).rotation(-14f).alpha(0f).setDuration(260)
                .setInterpolator(new AccelerateInterpolator(1.4f)).withEndAction(next).start();
    }

    private void bindGlow() {
        int c = current().color;
        GradientDrawable g = new GradientDrawable();
        g.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        g.setGradientRadius(dp(185));
        g.setColors(new int[]{(c & 0x00FFFFFF) | 0x47000000, (c & 0x00FFFFFF) | 0x14000000, 0x00000000});
        glow.setBackground(g);
    }

    // ---- reel and countdown ------------------------------------------------------------------------

    /** Right or OK: the mood's posters spin past, fast then slower, and land on one random title. */
    private void spin() {
        Mood mood = current();
        handler.removeCallbacksAndMessages(null);
        if (state == 0) {
            history.clear();
            at = -1;
        }
        state = 1;
        picked = freshPick(mood);
        prevPoster.setVisibility(INVISIBLE);
        nextPoster.setVisibility(INVISIBLE);
        spinTick = 0;
        stack.animate().alpha(0f).setDuration(160).start();
        chipRow.animate().alpha(0f).setDuration(160).start();
        dots.animate().alpha(0f).setDuration(160).start();
        heading.animate().alpha(0f).setDuration(160).start();
        subtitle.animate().alpha(0f).setDuration(160).start();
        about.setText("");
        bindCategories();
        reel.setVisibility(VISIBLE);
        reel.setAlpha(1f);
        reelTitle.setText("");
        countdownText.setText("");
        countdownBar.setVisibility(INVISIBLE);
        countdownTrack.setVisibility(INVISIBLE);
        countdownBar.setBackground(round(mood.color, dp(2)));
        tick(mood, 40);
    }

    /** A random title, avoiding the last ones the reel landed on while the mood has others. */
    private Title freshPick(Mood mood) {
        android.content.SharedPreferences p = getContext().getSharedPreferences("deck", Context.MODE_PRIVATE);
        List<String> recent = new ArrayList<>(java.util.Arrays.asList(p.getString("recent", "").split("\\|")));
        List<Title> pool = new ArrayList<>();
        for (Title t : mood.titles) if (!recent.contains(t.key)) pool.add(t);
        if (pool.isEmpty()) pool = mood.titles;
        Title t = pool.get(random.nextInt(pool.size()));
        recent.remove(t.key);
        recent.add(0, t.key);
        while (recent.size() > 16) recent.remove(recent.size() - 1);
        p.edit().putString("recent", android.text.TextUtils.join("|", recent)).apply();
        return t;
    }

    private void tick(Mood mood, long delay) {
        int total = motion ? (quickReel ? 7 : 18) : 1;
        boolean last = spinTick >= total - 1;
        Title t = last ? picked : mood.titles.get(random.nextInt(mood.titles.size()));
        reelPoster.setImageBitmap(poster(t.key, 1));
        if (motion) {
            reelPoster.setTranslationY(-dp(36));
            reelPoster.setAlpha(0.35f);
            reelPoster.animate().translationY(0).alpha(1f).setDuration(Math.min(delay, 260))
                    .setInterpolator(last ? new DecelerateInterpolator(2f) : new LinearInterpolator()).start();
        }
        spinTick++;
        if (last) {
            handler.postDelayed(this::landed, motion ? 320 : 0);
            return;
        }
        handler.postDelayed(() -> tick(mood, (long) (delay * 1.12f)), delay);
    }

    /** The reel stopped: the pick joins the carousel and waits; nothing opens by itself. */
    private void landed() {
        state = 2;
        quickReel = false;
        history.add(picked);
        at = history.size() - 1;
        showPick(0);
    }

    /**
     * Shows history[at]: its poster (sliding in from the side it came from, dir -1 or +1), title, details and position,
     * the pick before and after on either side, and its colour scene behind the deck.
     */
    private void showPick(int dir) {
        Title t = history.get(at);
        picked = t;
        if (dir != 0) {
            reelPoster.setImageBitmap(poster(t.key, 1));
            if (motion) {
                reelPoster.setTranslationX(dir * dp(70));
                reelPoster.setAlpha(0f);
                reelPoster.animate().translationX(0).alpha(1f).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
            }
        }
        reelTitle.setText(t.name);
        org.json.JSONObject info = FreshPicks.info(getContext(), t.key);
        List<String> bits = new ArrayList<>();
        if (info != null) {
            if (info.has("imdb")) bits.add("IMDb " + info.optDouble("imdb"));
            if (info.has("year")) bits.add(String.valueOf(info.optInt("year")));
            String kind = info.optString("kind", "");
            if (!kind.isEmpty()) bits.add(kind);
            int min = info.optInt("runtime", 0);
            if (min > 0) bits.add(min >= 60 ? (min / 60) + "h " + (min % 60) + "m" : min + "m");
            org.json.JSONArray g = info.optJSONArray("genres");
            for (int i = 0; g != null && i < Math.min(2, g.length()); i++) bits.add(g.optString(i));
        }
        String app = appLabel(t.pkg);
        if (!app.isEmpty()) bits.add(app);
        about.setText(info == null ? "" : info.optString("about", ""));
        countdownText.setText(android.text.TextUtils.join("  \u00B7  ", bits));
        countdownTrack.setVisibility(INVISIBLE);
        countdownBar.setVisibility(INVISIBLE);
        carousel.setText(getResources().getString(R.string.mood_carousel, at + 1, history.size()));
        carousel.setVisibility(VISIBLE);
        side(prevPoster, at > 0 ? history.get(at - 1) : null);
        side(nextPoster, at < history.size() - 1 ? history.get(at + 1) : null);
        host.onDeckBackdrop(t.key, current().color, true);
    }

    private void side(ImageView v, Title t) {
        if (t == null) {
            v.setVisibility(INVISIBLE);
            return;
        }
        v.setImageBitmap(poster(t.key, 2));
        v.setVisibility(VISIBLE);
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getContext().getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void openPicked() {
        Title t = picked;
        cancelSpin();
        if (t == null) return;
        String link = playLink(t);
        ContinueStore.add(getContext(), t.key, t.name, t.pkg, link);
        SleepService.opened(t.pkg, link);
        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(t.pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            getContext().startActivity(i);
        } catch (Exception e) {
            Intent app = getContext().getPackageManager().getLeanbackLaunchIntentForPackage(t.pkg);
            if (app == null) app = getContext().getPackageManager().getLaunchIntentForPackage(t.pkg);
            if (app != null) {
                getContext().startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else {
                Toast.makeText(getContext(), getContext().getString(R.string.cant_open, t.name), Toast.LENGTH_SHORT).show();
            }
        }
    }

    /** A link that plays where the app allows it: Netflix's /watch/ starts the title instead of its page. */
    static String playLink(Title t) {
        return t.link.replace("www.netflix.com/title/", "www.netflix.com/watch/");
    }

    /** Back to the deck, nothing opened. */
    private void cancelSpin() {
        handler.removeCallbacksAndMessages(null);
        countdownBar.animate().cancel();
        reelPoster.animate().cancel();
        if (state == 0) return;
        state = 0;
        picked = null;
        history.clear();
        at = -1;
        carousel.setVisibility(INVISIBLE);
        reel.setVisibility(INVISIBLE);
        stack.animate().alpha(1f).setDuration(200).start();
        chipRow.animate().alpha(1f).setDuration(200).start();
        dots.animate().alpha(1f).setDuration(200).start();
        heading.animate().alpha(1f).setDuration(200).start();
        subtitle.animate().alpha(1f).setDuration(200).start();
        if (hasFocus() || isFocused()) showBackdropFor(current().titles.get(0));
    }

    private void showBackdropFor(Title t) {
        host.onDeckBackdrop(t.key, current().color, false);
    }

    // ---- keys --------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean ok = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean back = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE;
        if (state == 2) {
            if (ok) { if (!down && !event.isCanceled()) openPicked(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && event.getRepeatCount() == 0) {
                    if (at < history.size() - 1) {
                        at++;
                        showPick(1);
                    } else {
                        spin();
                    }
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && at > 0) {
                    at--;
                    showPick(-1);
                }
                return true;
            }
            if (back) { if (!down) cancelSpin(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (down && event.getRepeatCount() == 0) switchCategory(code == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1);
                return true;
            }
            return false;
        }
        if (state == 1) {
            // Left while the reel turns goes back to the last pick, if there is one; with none it cancels like Back.
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && !history.isEmpty()) {
                if (down) {
                    handler.removeCallbacksAndMessages(null);
                    reelPoster.animate().cancel();
                    state = 2;
                    at = history.size() - 1;
                    showPick(-1);
                }
                return true;
            }
            if (back || code == KeyEvent.KEYCODE_DPAD_LEFT) { if (down) cancelSpin(); return true; }
            return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_RIGHT || ok;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { if (down && event.getRepeatCount() == 0) nope(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT || ok) { if (down && event.getRepeatCount() == 0) spin(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP) { if (down) host.onDeckUp(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        handler.removeCallbacksAndMessages(null);
        state = 0;
        reel.setVisibility(INVISIBLE);
        stack.setAlpha(1f);
        chipRow.setAlpha(1f);
        dots.setAlpha(1f);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    /** A poster from assets, decoded at 1/sample of its 400x600 size and cached. */
    private Bitmap poster(String key, int sample) {
        String id = key + "@" + sample;
        Bitmap b = posters.get(id);
        if (b != null) return b;
        try (InputStream in = FreshPicks.open(getContext(), "posters", key)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;   // no alpha in a poster: half the memory, twice the cache
            b = BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
        if (b != null) posters.put(id, b);
        return b;
    }

    /** One chip per mood, the current one filled in its colour, slid so it sits in the middle of the screen. */
    private void bindCategories() {
        categories.removeAllViews();
        int now = top % moods.size();
        for (int i = 0; i < moods.size(); i++) {
            Mood m = moods.get(i);
            boolean on = i == now;
            TextView c = text(13, on ? 0xFF000000 : 0x99FFFFFF, R.font.outfit_medium);
            c.setText(m.name);
            c.setPadding(dp(14), dp(7), dp(14), dp(7));
            GradientDrawable bg = round(on ? 0xF2FFFFFF : 0x1AFFFFFF, dp(17));
            if (!on) bg.setStroke(Math.max(1, dp(1) / 2), (m.color & 0x00FFFFFF) | 0x66000000);
            c.setBackground(bg);
            LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            l.setMarginEnd(dp(8));
            categories.addView(c, l);
        }
        categories.post(() -> {
            View cur = categories.getChildAt(now);
            if (cur == null) return;
            float target = categoryWindow.getWidth() / 2f - (cur.getLeft() + cur.getWidth() / 2f);
            target = Math.min(dp(14), Math.max(target, categoryWindow.getWidth() - categories.getWidth() - dp(14)));
            if (categories.getWidth() < categoryWindow.getWidth()) target = (categoryWindow.getWidth() - categories.getWidth()) / 2f;
            if (motion) categories.animate().translationX(target).setDuration(240).setInterpolator(new DecelerateInterpolator(2f)).start();
            else categories.setTranslationX(target);
        });
    }

    private static final java.util.concurrent.ExecutorService WARM = java.util.concurrent.Executors.newSingleThreadExecutor();

    /**
     * Decodes the mood's posters ahead, in the background, so the reel's ticks only swap pictures already in the
     * cache: decoded on the tick they stuttered the first spin of every mood.
     */
    private void warm(Mood mood) {
        List<Title> titles = new ArrayList<>(mood.titles.subList(0, Math.min(12, mood.titles.size())));
        // The cards behind it show their first posters at half size: those too, for a Skip without a stall.
        List<Title> behind = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            Mood m = moods.get((top + i) % moods.size());
            behind.addAll(m.titles.subList(0, Math.min(4, m.titles.size())));
        }
        WARM.execute(() -> {
            for (Title t : titles) poster(t.key, 1);
            for (Title t : behind) poster(t.key, 2);
        });
    }

    /** Up or Down in the carousel: the category before or after, and a short reel lands a pick from it. */
    private void switchCategory(int dir) {
        top = Math.floorMod(top + dir, moods.size());
        warm(current());
        bindAll(false);
        quickReel = true;
        spin();
    }

    private ImageView sidePoster(Context ctx) {
        ImageView v = new ImageView(ctx);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setClipToOutline(true);
        v.setBackground(round(0xFF111111, dp(10)));
        v.setAlpha(0.4f);
        v.setVisibility(INVISIBLE);
        return v;
    }

    private TextView text(float sp, int color, int font) {
        TextView t = new TextView(getContext());
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(getResources().getFont(font));
        t.setIncludeFontPadding(false);
        t.setSingleLine(true);
        return t;
    }

    private static FrameLayout.LayoutParams lp(int w, int h, int gravity, int x, int y) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h, gravity);
        if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) p.bottomMargin = -y; else p.topMargin = y;
        if ((gravity & Gravity.END) == Gravity.END) p.rightMargin = x; else p.leftMargin = x;
        return p;
    }

    private static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int blend(int a, int b, float t) {
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
