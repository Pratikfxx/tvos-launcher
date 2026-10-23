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
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * minimal_home's "Don't have time to browse?": a deck of mood cards for nights you can't pick. Left skips a mood;
 * Right or OK spins the mood's posters like a slot-machine reel, lands on one title, counts down from three and
 * opens it in its app. During the countdown OK opens it now, Right spins again, Left or Back cancels.
 * Moods, titles, posters and backdrops come from assets/moods (moods.json); a title whose app is not installed is
 * left out. The host shows the backdrop (a darkened black-and-white scene) behind the deck via {@link Host}.
 */
final class MoodDeck extends FrameLayout {

    interface Host {
        /** Show this title's backdrop behind the deck (assets/moods/backdrops/<key>.jpg), or null to hide it. */
        void onDeckBackdrop(String key, int moodColor);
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

        Mood(String name, int color, List<Title> titles) {
            this.name = name;
            this.color = color;
            this.titles = titles;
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
    private final LruCache<String, Bitmap> posters = new LruCache<String, Bitmap>(10 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    private final FrameLayout stack;
    private final View glow;
    private final FrameLayout[] cards = new FrameLayout[3];
    private final FrameLayout reel;
    private final ImageView reelPoster;
    private final TextView reelTitle, countdownText, hint;
    private final View countdownBar, countdownTrack;
    private final LinearLayout dots;
    private LinearLayout chipRow;

    private int top;
    /** 0 deck, 1 spinning, 2 counting down. */
    private int state;
    private Title picked;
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

        TextView heading = text(28, 0xFFFFFFFF, R.font.outfit_light);
        heading.setText(R.string.mood_heading);
        addView(heading, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.START, dp(14), dp(22)));
        TextView subtitle = text(14, 0x8CFFFFFF, R.font.outfit_regular);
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
        reel.addView(reelPoster, lp(dp(150), dp(225), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(78)));
        reelTitle = text(24, 0xFFFFFFFF, R.font.outfit_regular);
        reelTitle.setGravity(Gravity.CENTER);
        reel.addView(reelTitle, lp(dp(600), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(318)));
        countdownText = text(14, 0xB3FFFFFF, R.font.outfit_medium);
        countdownText.setGravity(Gravity.CENTER);
        countdownText.setLetterSpacing(0.04f);
        reel.addView(countdownText, lp(dp(600), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(354)));
        countdownTrack = new View(ctx);
        countdownTrack.setBackground(round(0x33FFFFFF, dp(2)));
        reel.addView(countdownTrack, lp(dp(200), dp(3), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(380)));
        countdownBar = new View(ctx);
        countdownBar.setPivotX(0);
        reel.addView(countdownBar, lp(dp(200), dp(3), Gravity.CENTER_HORIZONTAL | Gravity.TOP, 0, dp(380)));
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
                host.onDeckFocused();
                showBackdropFor(current().titles.get(0));
            } else {
                cancelSpin();
                host.onDeckBackdrop(null, 0);
            }
        });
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
        count.setText(getResources().getQuantityString(R.plurals.mood_titles, mood.titles.size(), mood.titles.size()));
        card.addView(count, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START, dp(30), -dp(26)));
    }

    /** Left: the top card flies off to the left with a tilt, and the next mood comes up. */
    private void nope() {
        View gone = cards[0];
        Runnable next = () -> {
            // The card that left goes to the back with the mood after the two still showing.
            top = (top + 1) % moods.size();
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
        state = 1;
        picked = mood.titles.get(random.nextInt(mood.titles.size()));
        spinTick = 0;
        stack.animate().alpha(0f).setDuration(160).start();
        chipRow.animate().alpha(0f).setDuration(160).start();
        dots.animate().alpha(0f).setDuration(160).start();
        reel.setVisibility(VISIBLE);
        reel.setAlpha(1f);
        reelTitle.setText("");
        countdownText.setText("");
        countdownBar.setVisibility(INVISIBLE);
        countdownTrack.setVisibility(INVISIBLE);
        countdownBar.setBackground(round(mood.color, dp(2)));
        tick(mood, 40);
    }

    private void tick(Mood mood, long delay) {
        int total = motion ? 18 : 1;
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

    private void landed() {
        state = 2;
        reelTitle.setText(picked.name);
        host.onDeckBackdrop(picked.key, current().color);
        countdownTrack.setVisibility(VISIBLE);
        countdownBar.setVisibility(VISIBLE);
        countdownBar.setScaleX(0f);
        countdownBar.animate().scaleX(1f).setDuration(COUNTDOWN_MS).setInterpolator(new LinearInterpolator()).start();
        for (int s = 3; s >= 1; s--) {
            int left = s;
            handler.postDelayed(() -> countdownText.setText(getResources().getString(R.string.mood_opening, left)),
                    (3 - s) * 1000L);
        }
        handler.postDelayed(this::openPicked, COUNTDOWN_MS);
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
        reel.setVisibility(INVISIBLE);
        stack.animate().alpha(1f).setDuration(200).start();
        chipRow.animate().alpha(1f).setDuration(200).start();
        dots.animate().alpha(1f).setDuration(200).start();
        if (hasFocus() || isFocused()) showBackdropFor(current().titles.get(0));
    }

    private void showBackdropFor(Title t) {
        host.onDeckBackdrop(t.key, current().color);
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
            if (ok) { if (down) openPicked(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { if (down) spin(); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || back) { if (down) cancelSpin(); return true; }
            return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN;
        }
        if (state == 1) {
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
            b = BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
        if (b != null) posters.put(id, b);
        return b;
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
