package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.provider.Settings;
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

import java.io.File;

/**
 * minimal_home's profile panel: the avatar at the top right opens a dark sheet from the right edge, in Home's own
 * style, with the owner's picture and name and the settings a TV owner reaches for: picture, sound, network,
 * Bluetooth, inputs, the sleep timer, apps, Home screen settings and all of the TV's settings. Android's own
 * settings screens belong to the TV maker and cannot be restyled; this panel is the styled way into them.
 */
final class ProfilePanel extends FrameLayout {

    interface Host {
        void onPanelInputs();
        void onPanelLauncherSettings();
        void onPanelClosed();
        /** The Appearance row changed Mono, Colour or Auto. */
        void onAppearanceChanged();
    }

    private final Activity activity;
    private final Host host;
    private final float density;
    private final LinearLayout sheet, rows;
    private TextView sleepValue, appearanceValue;
    private boolean open;

    ProfilePanel(Activity activity, Host host, String name) {
        super(activity);
        this.activity = activity;
        this.host = host;
        density = getResources().getDisplayMetrics().density;
        setVisibility(GONE);
        setBackgroundColor(0x66000000);
        setClickable(true);

        sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xF20B0B0E, 0xFA060608});
        sheet.setBackground(bg);
        sheet.setPadding(dp(36), dp(40), dp(36), dp(24));
        addView(sheet, new LayoutParams(dp(380), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));

        TextView heading = label(28, 0xFFFFFFFF, R.font.outfit_light);
        heading.setText(R.string.panel_title);
        sheet.addView(heading);

        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(28);
        sheet.addView(rows, rlp);

        // Each row goes to its own page of the TV's Settings. Android TV firmware often leaves out the standard
        // display and Bluetooth actions, so the TV Settings app's own pages are tried first.
        row(R.drawable.ic_picture, R.string.panel_picture, () -> openFirst(
                new Intent("com.android.settings.PICTURE_SETTINGS"), new Intent(Settings.ACTION_DISPLAY_SETTINGS)));
        row(R.drawable.ic_sound, R.string.panel_sound, () -> openSystem(Settings.ACTION_SOUND_SETTINGS));
        row(R.drawable.ic_wifi, R.string.panel_network, () -> openSystem(Settings.ACTION_WIFI_SETTINGS));
        row(R.drawable.ic_bluetooth, R.string.panel_bluetooth, () -> openFirst(
                new Intent(Settings.ACTION_BLUETOOTH_SETTINGS),
                new Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.accessories.AddAccessoryActivity")));
        row(R.drawable.ic_input_arrow, R.string.panel_inputs, () -> { close(); host.onPanelInputs(); });
        sleepValue = row(R.drawable.ic_sleep, R.string.panel_sleep, this::nextSleep);
        row(R.drawable.ic_apps, R.string.panel_apps, () -> openSystem(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS));
        appearanceValue = row(R.drawable.ic_picture, R.string.panel_appearance, () -> {
            Appearance.next(activity);
            showAppearance();
            host.onAppearanceChanged();
        });
        row(R.drawable.ic_home_settings, R.string.panel_home, () -> { close(); host.onPanelLauncherSettings(); });
        row(R.drawable.ic_settings, R.string.panel_all, () -> openSystem(Settings.ACTION_SETTINGS));
        setOnClickListener(v -> close());
    }

    /** One row: icon, title, an optional value on the right; it returns that value's view. */
    private TextView row(int icon, int title, Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.setFocusable(true);
        row.setDefaultFocusHighlightEnabled(false);
        GradientDrawable focusBg = new GradientDrawable();
        focusBg.setCornerRadius(dp(12));
        focusBg.setColor(0x00FFFFFF);
        row.setBackground(focusBg);
        ImageView i = new ImageView(activity);
        i.setImageResource(icon);
        i.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        i.setAlpha(0.75f);
        row.addView(i, new LinearLayout.LayoutParams(dp(20), dp(20)));
        TextView t = label(16, 0xD9FFFFFF, R.font.outfit_regular);
        t.setText(title);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginStart(dp(16));
        row.addView(t, tlp);
        TextView value = label(14, 0x80FFFFFF, R.font.outfit_regular);
        row.addView(value);
        row.setOnFocusChangeListener((v, focused) -> {
            focusBg.setColor(focused ? 0x1AFFFFFF : 0x00FFFFFF);
            t.setTextColor(focused ? 0xFFFFFFFF : 0xD9FFFFFF);
            i.setAlpha(focused ? 1f : 0.75f);
            v.animate().scaleX(focused ? 1.03f : 1f).scaleY(focused ? 1.03f : 1f).setDuration(160)
                    .setInterpolator(new DecelerateInterpolator(1.5f)).start();
        });
        row.setPivotX(0);
        row.setOnClickListener(v -> action.run());
        rows.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return value;
    }

    /** OK on Sleep timer steps through off, 30, 60 and 90 minutes. */
    private void nextSleep() {
        int left = SleepTimer.minutesLeft(activity);
        int next = left == 0 ? 30 : left <= 30 ? 60 : left <= 60 ? 90 : 0;
        SleepTimer.set(activity, next);
        showSleep();
        if (next > 0 && !SleepService.isOn()) {
            android.widget.Toast.makeText(activity, R.string.sleep_needs_service, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void showAppearance() {
        appearanceValue.setText(Appearance.label(Appearance.get(activity)));
    }

    private void showSleep() {
        int left = SleepTimer.minutesLeft(activity);
        sleepValue.setText(left > 0 ? activity.getString(R.string.sleep_left, left) : activity.getString(R.string.panel_off));
    }

    /** The first of these the TV can open; the TV's main Settings when none of them can. */
    private void openFirst(Intent... candidates) {
        close();
        for (Intent i : candidates) {
            if (i.resolveActivity(activity.getPackageManager()) == null) continue;
            try {
                activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            } catch (Exception ignored) {
                // not exported or refused: try the next one
            }
        }
        activity.startActivity(SystemSettings.intent(activity, Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void openSystem(String action) {
        close();
        try {
            activity.startActivity(SystemSettings.intent(activity, action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            activity.startActivity(SystemSettings.intent(activity, Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
    }

    boolean isOpen() {
        return open;
    }

    void show() {
        open = true;
        showSleep();
        showAppearance();
        setVisibility(VISIBLE);
        setAlpha(0f);
        animate().alpha(1f).setDuration(200).start();
        sheet.setTranslationX(dp(380));
        sheet.animate().translationX(0).setDuration(260).setInterpolator(new DecelerateInterpolator(2f)).start();
        rows.getChildAt(0).requestFocus();
    }

    void close() {
        if (!open) return;
        open = false;
        sheet.animate().translationX(dp(380)).setDuration(200).start();
        animate().alpha(0f).setDuration(200).withEndAction(() -> setVisibility(GONE)).start();
        host.onPanelClosed();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.getAction() == KeyEvent.ACTION_UP) close();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
        View f = activity.getCurrentFocus();
        if (event.getAction() == KeyEvent.ACTION_DOWN && f != null && f.getParent() == rows) {
            int at = rows.indexOfChild(f);
            if (code == KeyEvent.KEYCODE_DPAD_UP && at == 0) return true;
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && at == rows.getChildCount() - 1) return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private int dp(float v) {
        return Math.round(v * density);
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

    /**
     * The owner's avatar, a circle of sizeDp: the theme's profile.jpg when there is one, else the first letter of
     * profile_name, else a plain person outline.
     */
    static Drawable avatar(Activity activity, String name, int sizeDp) {
        float d = activity.getResources().getDisplayMetrics().density;
        int size = Math.round(sizeDp * d);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        File photo = new File(activity.getExternalFilesDir(null), "profile.jpg");
        Bitmap src = photo.isFile() ? BitmapFactory.decodeFile(photo.getPath()) : null;
        if (src != null) {
            float scale = Math.max(size / (float) src.getWidth(), size / (float) src.getHeight());
            BitmapShader shader = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(scale, scale);
            m.postTranslate((size - src.getWidth() * scale) / 2f, (size - src.getHeight() * scale) / 2f);
            shader.setLocalMatrix(m);
            p.setShader(shader);
            c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        } else {
            p.setColor(0xFF2A2A30);
            c.drawCircle(size / 2f, size / 2f, size / 2f, p);
            p.setColor(Color.WHITE);
            if (!TextUtils.isEmpty(name)) {
                p.setTextAlign(Paint.Align.CENTER);
                p.setTextSize(size * 0.44f);
                p.setTypeface(activity.getResources().getFont(R.font.outfit_regular));
                Paint.FontMetrics fm = p.getFontMetrics();
                c.drawText(name.substring(0, 1).toUpperCase(), size / 2f, size / 2f - (fm.ascent + fm.descent) / 2f, p);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(size * 0.06f);
                c.drawCircle(size / 2f, size * 0.4f, size * 0.15f, p);
                android.graphics.RectF body = new android.graphics.RectF(size * 0.24f, size * 0.62f, size * 0.76f, size * 1.05f);
                c.drawArc(body, 180, 180, false, p);
            }
        }
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, d));
        p.setColor(0x40FFFFFF);
        c.drawCircle(size / 2f, size / 2f, size / 2f - d / 2f, p);
        return new BitmapDrawable(activity.getResources(), out);
    }
}
