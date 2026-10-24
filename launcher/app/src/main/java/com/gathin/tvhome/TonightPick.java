package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * minimal_home's Tonight's pick: one title from today's curations (DailyMoods) and this week's fresh picks, above the
 * dock on the left where the tagline sits. Up from the dock focuses it; Left and Right flip through the day's picks,
 * OK opens the one showing, and while it has focus the wallpaper gives way to the title's scene. Each time Home comes
 * back it shows the next pick. It never animates on its own, so an idle Home draws nothing.
 */
final class TonightPick extends LinearLayout {

    interface Host {
        /** The pick has focus on this title (show its scene), or lost it (null). */
        void onPickScene(String key);
        void onPickDown();
        void onPickUp();
        /** Left: the screen's left edge, which opens Discover. */
        void onPickLeft();
    }

    private static final class Pick {
        final String key, title, pkg, link, mood;

        Pick(String key, String title, String pkg, String link, String mood) {
            this.key = key;
            this.title = title;
            this.pkg = pkg;
            this.link = link;
            this.mood = mood;
        }
    }

    private final Activity activity;
    private final Host host;
    private final float density;
    private final ImageView poster;
    private final TextView kicker, title, meta, hint;
    private final GradientDrawable bg;
    private final List<Pick> picks = new ArrayList<>();
    private int at;
    private String loadedFor = "";

    TonightPick(Activity activity, Host host) {
        super(activity);
        this.activity = activity;
        this.host = host;
        density = getResources().getDisplayMetrics().density;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setVisibility(GONE);
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        bg = new GradientDrawable();
        bg.setColor(0x8C0A0A0C);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(1) / 2), 0x1FFFFFFF);
        setBackground(bg);
        setPadding(dp(10), dp(9), dp(18), dp(9));

        poster = new ImageView(activity);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        GradientDrawable round = new GradientDrawable();
        round.setColor(0xFF1A1A1E);
        round.setCornerRadius(dp(8));
        poster.setBackground(round);
        poster.setClipToOutline(true);
        addView(poster, new LayoutParams(dp(42), dp(63)));

        LinearLayout text = new LinearLayout(activity);
        text.setOrientation(VERTICAL);
        LayoutParams tl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.setMarginStart(dp(14));
        addView(text, tl);
        kicker = label(10, 0x99FFFFFF, R.font.outfit_medium);
        kicker.setAllCaps(true);
        kicker.setLetterSpacing(0.18f);
        text.addView(kicker);
        title = label(19, 0xFFFFFFFF, R.font.outfit_regular);
        title.setMaxWidth(dp(330));
        text.addView(title, top(4));
        meta = label(12, 0xB3FFFFFF, R.font.outfit_regular);
        meta.setMaxWidth(dp(330));
        text.addView(meta, top(4));
        hint = label(11, 0x80FFFFFF, R.font.outfit_medium);
        hint.setVisibility(GONE);
        text.addView(hint, top(7));

        setOnFocusChangeListener((v, focused) -> {
            bg.setStroke(Math.max(1, dp(1)), focused ? 0xCCFFFFFF : 0x1FFFFFFF);
            bg.setColor(focused ? 0xB3101012 : 0x8C0A0A0C);
            hint.setVisibility(focused ? VISIBLE : GONE);
            // No growing on focus: Home's root clips each card to its own bounds.
            host.onPickScene(focused && !picks.isEmpty() ? picks.get(at).key : null);
        });
    }

    /** The pick showing, for Appearance Colour's live wallpaper; null when there is none. */
    String currentKey() {
        return picks.isEmpty() ? null : picks.get(at).key;
    }

    boolean hasPicks() {
        return !picks.isEmpty();
    }

    /** New picks came in (today's set was fetched): read them again and show the one at the same place. */
    void reload() {
        loadedFor = "";
        int keep = at;
        String today = LocalDate.now().toString() + "/" + DailyMoods.load(activity).size() + "/" + FreshPicks.load(activity).size();
        loadedFor = today;
        load();
        if (picks.isEmpty()) {
            setVisibility(GONE);
            return;
        }
        at = Math.floorMod(keep, picks.size());
        bind();
        setVisibility(VISIBLE);
    }

    /** Home came back: reads today's picks when the day changed, and moves on to the next one. */
    void next() {
        String today = LocalDate.now().toString() + "/" + DailyMoods.load(activity).size() + "/" + FreshPicks.load(activity).size();
        if (!today.equals(loadedFor)) {
            loadedFor = today;
            load();
        }
        if (picks.isEmpty()) {
            setVisibility(GONE);
            return;
        }
        SharedPreferences p = activity.getSharedPreferences("tonight", Context.MODE_PRIVATE);
        at = Math.floorMod(p.getInt("at", -1) + 1, picks.size());
        p.edit().putInt("at", at).apply();
        bind();
        setVisibility(VISIBLE);
    }

    /** Today's moods first, a title from each in turn, then this week's fresh picks; the order is the day's own. */
    private void load() {
        picks.clear();
        PackageManager pm = activity.getPackageManager();
        List<List<Pick>> lanes = new ArrayList<>();
        for (JSONObject m : DailyMoods.load(activity)) {
            List<Pick> lane = new ArrayList<>();
            JSONArray ts = m.optJSONArray("titles");
            for (int i = 0; ts != null && i < ts.length(); i++) {
                JSONObject t = ts.optJSONObject(i);
                if (installed(pm, t.optString("package"))) {
                    lane.add(new Pick(t.optString("key"), t.optString("title"), t.optString("package"), t.optString("link"), m.optString("name")));
                }
            }
            lanes.add(lane);
        }
        List<Pick> fresh = new ArrayList<>();
        String freshName = activity.getString(R.string.mood_fresh);
        for (Map.Entry<String, JSONObject> f : FreshPicks.load(activity).entrySet()) {
            JSONObject t = f.getValue();
            if (installed(pm, t.optString("package"))) {
                fresh.add(new Pick(f.getKey(), t.optString("title"), t.optString("package"), t.optString("link"), freshName));
            }
        }
        lanes.add(fresh);
        Random day = new Random(LocalDate.now().toEpochDay());
        for (List<Pick> lane : lanes) Collections.shuffle(lane, day);
        for (int i = 0; ; i++) {
            boolean any = false;
            for (List<Pick> lane : lanes) {
                if (i < lane.size()) {
                    picks.add(lane.get(i));
                    any = true;
                }
            }
            if (!any) break;
        }
    }

    private static boolean installed(PackageManager pm, String pkg) {
        try {
            pm.getApplicationInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void bind() {
        Pick p = picks.get(at);
        poster.setImageBitmap(image(p.key));
        kicker.setText(activity.getString(R.string.tonight_kicker, p.mood));
        title.setText(p.title);
        JSONObject info = FreshPicks.info(activity, p.key);
        List<String> bits = new ArrayList<>();
        if (info != null) {
            if (info.has("imdb")) bits.add("IMDb " + info.optDouble("imdb"));
            if (info.has("year")) bits.add(String.valueOf(info.optInt("year")));
            String kind = info.optString("kind", "");
            if (!kind.isEmpty()) bits.add(kind);
            JSONArray g = info.optJSONArray("genres");
            if (g != null && g.length() > 0) bits.add(g.optString(0));
        }
        try {
            bits.add(activity.getPackageManager().getApplicationLabel(activity.getPackageManager().getApplicationInfo(p.pkg, 0)).toString());
        } catch (Exception ignored) {
        }
        meta.setText(TextUtils.join("  ·  ", bits));
        hint.setText(activity.getString(R.string.tonight_hint, at + 1, picks.size()));
    }

    /** Left or Right: the pick before or after, sliding in from that side. */
    private void flip(int dir) {
        if (picks.size() < 2) return;
        at = Math.floorMod(at + dir, picks.size());
        activity.getSharedPreferences("tonight", Context.MODE_PRIVATE).edit().putInt("at", at).apply();
        View[] parts = {poster, title, meta};
        for (View v : parts) {
            v.animate().cancel();
            v.setTranslationX(dir * dp(18));
            v.setAlpha(0f);
            v.animate().translationX(0).alpha(1f).setDuration(220).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
        bind();
        host.onPickScene(picks.get(at).key);
    }

    private void open() {
        Pick p = picks.get(at);
        String link = p.link.replace("www.netflix.com/title/", "www.netflix.com/watch/");
        ContinueStore.add(activity, p.key, p.title, p.pkg, link);
        SleepService.opened(p.pkg, link);
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(p.pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Intent app = activity.getPackageManager().getLeanbackLaunchIntentForPackage(p.pkg);
            if (app != null) activity.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else Toast.makeText(activity, activity.getString(R.string.cant_open, p.title), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (!isFocused() || picks.isEmpty()) return super.dispatchKeyEvent(event);
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                // The card sits on the screen's left edge: Left opens Discover, like everywhere on that edge.
                // Right steps through the picks (it wraps round).
                if (down && event.getRepeatCount() == 0) host.onPickLeft();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (down) flip(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (down) host.onPickDown();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (down) host.onPickUp();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (!down && !event.isCanceled()) open();
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    private Bitmap image(String key) {
        try (InputStream in = FreshPicks.open(activity, "posters", key)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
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

    private LayoutParams top(int dpTop) {
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(dpTop);
        return lp;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
