package com.gathin.tvhome;

import android.content.Context;

import java.time.LocalTime;

/**
 * minimal_home's look, like a phone's appearance switch: Mono (the black-and-white Home: white logos, grey glow,
 * the theme's wallpaper), Colour (logos in their brand colours, full-colour glow and scenes, and Tonight's pick as a
 * live wallpaper) or Auto (Colour from 6 in the morning until 7 in the evening, Mono after). Kept in the launcher's
 * preferences; the profile panel's Appearance row steps through them.
 */
final class Appearance {

    static final String MONO = "mono", COLOUR = "colour", AUTO = "auto";

    private Appearance() {
    }

    static String get(Context ctx) {
        return ctx.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString("mode", MONO);
    }

    /** The next mode in the panel's order: Mono, Colour, Auto. */
    static String next(Context ctx) {
        String now = get(ctx);
        String next = MONO.equals(now) ? COLOUR : COLOUR.equals(now) ? AUTO : MONO;
        ctx.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("mode", next).apply();
        return next;
    }

    /** True when Home should be in colour right now. */
    static boolean colour(Context ctx) {
        String mode = get(ctx);
        if (COLOUR.equals(mode)) return true;
        if (!AUTO.equals(mode)) return false;
        int hour = LocalTime.now().getHour();
        return hour >= 6 && hour < 19;
    }

    static int label(String mode) {
        return COLOUR.equals(mode) ? R.string.appearance_colour : AUTO.equals(mode) ? R.string.appearance_auto : R.string.appearance_mono;
    }
}
