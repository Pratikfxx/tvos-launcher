package com.gathin.tvhome;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * minimal_home's rich clock (rich_clock): under the big time, the date and the next festival, the weather (icon,
 * temperature, condition, feels-like, high and low, chance of rain) and a row of chips for the air quality (US AQI,
 * coloured by level), humidity and the next sunrise or sunset. Filled from Open-Meteo by MainActivity at most every
 * 30 minutes while Home shows; it never animates.
 */
final class ClockPanel extends LinearLayout {

    private final float density;
    private final TextView date, temp, condition, range, night;
    private final ImageView icon;
    private final LinearLayout chips, weatherRow;

    ClockPanel(Context ctx) {
        super(ctx);
        density = getResources().getDisplayMetrics().density;
        setOrientation(VERTICAL);

        date = label(14, 0xCCFFFFFF, R.font.outfit_regular);
        addView(date, top(2));

        weatherRow = new LinearLayout(ctx);
        weatherRow.setGravity(Gravity.CENTER_VERTICAL);
        weatherRow.setVisibility(GONE);
        addView(weatherRow, top(9));
        icon = new ImageView(ctx);
        icon.setAlpha(0.9f);
        weatherRow.addView(icon, new LayoutParams(dp(26), dp(26)));
        temp = label(27, 0xFFFFFFFF, R.font.outfit_light);
        LayoutParams tl = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.setMarginStart(dp(8));
        weatherRow.addView(temp, tl);
        LinearLayout lines = new LinearLayout(ctx);
        lines.setOrientation(VERTICAL);
        LayoutParams ll = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ll.setMarginStart(dp(13));
        weatherRow.addView(lines, ll);
        condition = label(12, 0xE6FFFFFF, R.font.outfit_medium);
        lines.addView(condition);
        range = label(11, 0xB3FFFFFF, R.font.outfit_regular);
        lines.addView(range, top(5));

        chips = new LinearLayout(ctx);
        addView(chips, top(14));
        night = label(12, 0xB3C8B8FF, R.font.outfit_medium);
        night.setVisibility(GONE);
        addView(night, top(10));
        showDate();
    }

    /** Night mode's line under the weather, or none. */
    void setNight(String line) {
        night.setText(line == null ? "" : line);
        night.setVisibility(line == null ? GONE : VISIBLE);
    }

    /** The date, and the next festival within six weeks. Called on every fill and when Home comes back. */
    void showDate() {
        LocalDate today = LocalDate.now();
        String when = today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.getDefault()));
        String next = DiscoverPage.Festivals.countdown(today);
        date.setText(next == null ? when : when + "  ·  " + next);
    }

    /** forecast: Open-Meteo's answer (current and daily); air: its air-quality answer, or null. */
    void fill(JSONObject forecast, JSONObject air) {
        showDate();
        try {
            JSONObject cur = forecast.getJSONObject("current");
            JSONObject day = forecast.getJSONObject("daily");
            int code = cur.getInt("weather_code");
            icon.setImageResource(icon(code));
            // Appearance Colour: the weather icon in the weather's colour; Mono keeps it white.
            if (Appearance.colour(getContext())) icon.setColorFilter(tint(code));
            else icon.clearColorFilter();
            temp.setText(Math.round(cur.getDouble("temperature_2m")) + "°");
            long hi = Math.round(day.getJSONArray("temperature_2m_max").getDouble(0));
            long lo = Math.round(day.getJSONArray("temperature_2m_min").getDouble(0));
            int rain = day.getJSONArray("precipitation_probability_max").optInt(0, 0);
            // Two lines beside the temperature, so the panel stays short above Tonight's pick and the match card:
            // the weather, then the air (its dot in the level's colour), humidity and the sun.
            condition.setText(describe(code) + "  ·  Feels " + Math.round(cur.optDouble("apparent_temperature", cur.getDouble("temperature_2m")))
                    + "°  ·  H " + hi + "°  L " + lo + "°  ·  Rain " + rain + "%");
            List<String> more = new ArrayList<>();
            range.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, null, null);
            if (air != null && air.optJSONObject("current") != null && air.getJSONObject("current").has("us_aqi")) {
                int aqi = air.getJSONObject("current").getInt("us_aqi");
                more.add("AQI " + aqi + " " + aqiLabel(aqi));
                GradientDrawable dot = new GradientDrawable();
                dot.setShape(GradientDrawable.OVAL);
                dot.setColor(aqiColor(aqi));
                dot.setSize(dp(7), dp(7));
                range.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
                range.setCompoundDrawablePadding(dp(6));
            }
            if (cur.has("relative_humidity_2m")) more.add("Humidity " + cur.getInt("relative_humidity_2m") + "%");
            String sun = sun(day);
            if (sun != null) more.add(sun);
            range.setText(TextUtils.join("  ·  ", more));
            weatherRow.setVisibility(VISIBLE);
            chips.setVisibility(GONE);
        } catch (Exception ignored) {
        }
    }

    /** "Sunset 6:02 PM" before sunset, else "Sunrise 6:35 AM" (today's, or tomorrow's when it is given). */
    private static String sun(JSONObject day) {
        try {
            LocalTime now = LocalTime.now();
            LocalTime rise = LocalTime.parse(day.getJSONArray("sunrise").getString(0).substring(11));
            LocalTime set = LocalTime.parse(day.getJSONArray("sunset").getString(0).substring(11));
            DateTimeFormatter f = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault());
            if (now.isBefore(rise)) return "Sunrise " + rise.format(f);
            if (now.isBefore(set)) return "Sunset " + set.format(f);
            if (day.getJSONArray("sunrise").length() > 1) {
                return "Sunrise " + LocalTime.parse(day.getJSONArray("sunrise").getString(1).substring(11)).format(f);
            }
            return "Sunrise " + rise.format(f);
        } catch (Exception e) {
            return null;
        }
    }

    private void chip(String text, int dotColor) {
        TextView t = label(13, 0xE6FFFFFF, R.font.outfit_medium);
        t.setText(text);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        bg.setColor(0x26000000 | 0x1A1A1A);
        bg.setStroke(Math.max(1, dp(1) / 2), 0x26FFFFFF);
        t.setBackground(bg);
        if (dotColor != 0) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(dotColor);
            dot.setSize(dp(8), dp(8));
            t.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
            t.setCompoundDrawablePadding(dp(8));
        }
        LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(8));
        chips.addView(t, lp);
    }

    static String aqiLabel(int aqi) {
        if (aqi <= 50) return "Good";
        if (aqi <= 100) return "Moderate";
        if (aqi <= 150) return "Unhealthy for some";
        if (aqi <= 200) return "Unhealthy";
        if (aqi <= 300) return "Very unhealthy";
        return "Hazardous";
    }

    static int aqiColor(int aqi) {
        if (aqi <= 50) return 0xFF4CD964;
        if (aqi <= 100) return 0xFFFFD60A;
        if (aqi <= 150) return 0xFFFF9F0A;
        if (aqi <= 200) return 0xFFFF453A;
        if (aqi <= 300) return 0xFFBF5AF2;
        return 0xFFA0153E;
    }

    /** WMO weather code in a few words. */
    static String describe(int code) {
        if (code == 0) return "Clear";
        if (code == 1) return "Mostly clear";
        if (code == 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code == 45 || code == 48) return "Fog";
        if (code >= 51 && code <= 57) return "Drizzle";
        if (code >= 61 && code <= 67) return "Rain";
        if (code >= 71 && code <= 77) return "Snow";
        if (code >= 80 && code <= 82) return "Showers";
        if (code >= 95) return "Thunderstorm";
        return "Cloudy";
    }

    private static int tint(int code) {
        if (code <= 1) return 0xFFFFD25A;                                   // sun
        if (code <= 3 || code == 45 || code == 48) return 0xFFC9D3E0;        // cloud, fog
        if (code >= 95) return 0xFFB79CFF;                                  // storm
        return 0xFF7CC4FF;                                                  // rain, drizzle, snow
    }

    private static int icon(int code) {
        if (code == 0) return R.drawable.ic_wx_clear;
        if (code <= 2) return R.drawable.ic_wx_partly;
        if (code == 3) return R.drawable.ic_wx_cloud;
        if (code == 45 || code == 48) return R.drawable.ic_wx_fog;
        if (code >= 95) return R.drawable.ic_wx_storm;
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return R.drawable.ic_wx_rain;
        return R.drawable.ic_wx_cloud;
    }

    private TextView label(float sp, int color, int font) {
        TextView t = new TextView(getContext());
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
