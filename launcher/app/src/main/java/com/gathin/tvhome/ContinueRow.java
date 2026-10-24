package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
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
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.util.List;

/**
 * minimal_home's Continue row on Home: the last titles opened from the launcher (ContinueStore) as small scenes above
 * the dock on the right, Up from the dock's right half. OK sends the title to its app again. It sits where the
 * now-playing card sits and steps aside while that card shows. Rebuilt only when Home comes back, never animated idle.
 */
final class ContinueRow extends LinearLayout {

    interface Host {
        void onContinueDown();

        void onContinueUp();

        /** Left from the first title: the card on the left, if one shows. */
        void onContinueLeft();
    }

    private final Activity activity;
    private final Host host;
    private final float density;
    private final LinearLayout strip;
    private String shownKeys = "";
    /** dp around the titles for the focus growth. */
    static final int PAD = 10;

    ContinueRow(Activity activity, Host host) {
        super(activity);
        this.activity = activity;
        this.host = host;
        density = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);
        setGravity(Gravity.END);
        setClipChildren(false);
        setClipToPadding(false);
        // Home's root clips each card to its own bounds, so room for a focused title to grow (1.1x) and its ring
        // has to be inside this view: PAD on every side, taken back out of the margins MainActivity gives it.
        setPadding(dp(PAD), dp(PAD), dp(PAD), dp(PAD));
        setVisibility(GONE);
        TextView head = new TextView(activity);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        head.setTextColor(0x99FFFFFF);
        head.setTypeface(getResources().getFont(R.font.outfit_medium));
        head.setAllCaps(true);
        head.setLetterSpacing(0.2f);
        head.setIncludeFontPadding(false);
        head.setText(R.string.discover_continue);
        addView(head);
        strip = new LinearLayout(activity);
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        LayoutParams sl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = dp(8);
        addView(strip, sl);
    }

    boolean hasTitles() {
        return strip.getChildCount() > 0;
    }

    /** Reads the store again; rebuilds the strip only when the titles changed. */
    void refresh() {
        List<ContinueStore.Item> items = ContinueStore.load(activity);
        StringBuilder keys = new StringBuilder();
        for (ContinueStore.Item it : items) keys.append(it.key).append('|');
        keys.append(Appearance.colour(activity));
        if (keys.toString().equals(shownKeys)) return;
        shownKeys = keys.toString();
        strip.removeAllViews();
        // Titles whose pictures are gone are looked up once by name; the row is rebuilt when they arrive.
        for (ContinueStore.Item it : items) {
            // Colour wants the colour scene: a title with only its black-and-white backdrop is looked up too.
            if (scene(it.key) != null && (!Appearance.colour(activity) || FreshPicks.hasScene(activity, it.key))) continue;
            android.content.Context app = activity.getApplicationContext();
            new Thread(() -> {
                if (FreshPicks.fetchKept(app, it.key, it.title)) {
                    post(() -> {
                        shownKeys = "";
                        refresh();
                    });
                }
            }, "continue-art").start();
        }
        int w = dp(112), h = dp(63);
        for (ContinueStore.Item it : items) {
            FrameLayout cell = new FrameLayout(activity);
            cell.setFocusable(true);
            cell.setDefaultFocusHighlightEnabled(false);
            ImageView pic = new ImageView(activity);
            pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
            pic.setImageBitmap(scene(it.key));
            GradientDrawable round = new GradientDrawable();
            round.setColor(0xFF1A1A1E);
            round.setCornerRadius(dp(9));
            pic.setBackground(round);
            pic.setClipToOutline(true);
            cell.addView(pic, new FrameLayout.LayoutParams(w, h));
            View fade = new View(activity);
            GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xCC000000, 0x00000000});
            g.setCornerRadius(dp(9));
            fade.setBackground(g);
            cell.addView(fade, new FrameLayout.LayoutParams(w, h / 2, Gravity.BOTTOM));
            TextView name = new TextView(activity);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            name.setTextColor(0xFFFFFFFF);
            name.setTypeface(getResources().getFont(R.font.outfit_medium));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setIncludeFontPadding(false);
            name.setText(it.title);
            FrameLayout.LayoutParams nl = new FrameLayout.LayoutParams(w - dp(12), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
            nl.leftMargin = dp(6);
            nl.bottomMargin = dp(5);
            cell.addView(name, nl);
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(dp(9));
            ring.setStroke(Math.max(1, dp(1.5f)), 0x00FFFFFF);
            cell.setForeground(ring);
            cell.setOnFocusChangeListener((v, focused) -> {
                ring.setStroke(Math.max(1, dp(1.5f)), focused ? 0xE6FFFFFF : 0x00FFFFFF);
                v.animate().scaleX(focused ? 1.1f : 1f).scaleY(focused ? 1.1f : 1f).setDuration(170)
                        .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            });
            cell.setOnClickListener(v -> open(it));
            LayoutParams clp = new LayoutParams(w, h);
            clp.setMarginStart(dp(12));
            strip.addView(cell, clp);
        }
    }

    void focusFirst() {
        if (strip.getChildCount() > 0) strip.getChildAt(0).requestFocus();
    }

    private void open(ContinueStore.Item it) {
        ContinueStore.add(activity, it.key, it.title, it.pkg, it.link);
        SleepService.opened(it.pkg, it.link);
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(it.link)).setPackage(it.pkg)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            Intent app = activity.getPackageManager().getLeanbackLaunchIntentForPackage(it.pkg);
            if (app != null) activity.startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    private Bitmap scene(String key) {
        // Appearance Colour shows the scene in colour; Mono keeps the black-and-white one.
        try (InputStream in = FreshPicks.open(activity, Appearance.colour(activity) ? "scenes" : "backdrops", key)) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 4;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        View f = activity.getCurrentFocus();
        int i = f == null ? -1 : strip.indexOfChild(f);
        if (i >= 0 && event.getAction() == KeyEvent.ACTION_DOWN) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    host.onContinueDown();
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    host.onContinueUp();
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (i == 0) {
                        host.onContinueLeft();
                        return true;
                    }
                    strip.getChildAt(i - 1).requestFocus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (i < strip.getChildCount() - 1) strip.getChildAt(i + 1).requestFocus();
                    return true;
                default:
                    break;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
