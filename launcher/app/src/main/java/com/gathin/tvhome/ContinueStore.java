package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** minimal_home's Continue row: the last three shows the mood deck opened, newest first. */
final class ContinueStore {

    static final int KEEP = 3;

    static final class Item {
        final String key, title, pkg, link;

        Item(String key, String title, String pkg, String link) {
            this.key = key;
            this.title = title;
            this.pkg = pkg;
            this.link = link;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("continue", Context.MODE_PRIVATE);
    }

    static void add(Context ctx, String key, String title, String pkg, String link) {
        List<Item> items = load(ctx);
        for (int i = items.size() - 1; i >= 0; i--) if (items.get(i).key.equals(key)) items.remove(i);
        items.add(0, new Item(key, title, pkg, link));
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; i < Math.min(KEEP, items.size()); i++) {
                Item it = items.get(i);
                out.put(new JSONObject().put("key", it.key).put("title", it.title).put("pkg", it.pkg).put("link", it.link));
            }
        } catch (Exception ignored) {
        }
        prefs(ctx).edit().putString("items", out.toString()).apply();
        // Its pictures outlive this week's and today's sets, so the row keeps showing the right ones.
        List<String> shown = new ArrayList<>();
        for (int i = 0; i < Math.min(KEEP, items.size()); i++) shown.add(items.get(i).key);
        new Thread(() -> FreshPicks.keep(ctx.getApplicationContext(), key, shown), "continue-keep").start();
    }

    /**
     * Fresh and daily picks used to be keyed by their place in the set ("fresh-3", "daily-12"), and a new set gave
     * those keys other titles' pictures. Such a key becomes the title's own key (FreshPicks.keyFor).
     */
    static String rekey(String key, String title) {
        for (String prefix : new String[]{FreshPicks.PREFIX, DailyMoods.PREFIX}) {
            if (key.startsWith(prefix) && key.substring(prefix.length()).matches("\\d{1,2}")) return FreshPicks.keyFor(prefix, title);
        }
        return key;
    }

    static List<Item> load(Context ctx) {
        List<Item> items = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(ctx).getString("items", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                items.add(new Item(rekey(o.getString("key"), o.getString("title")), o.getString("title"), o.getString("pkg"), o.getString("link")));
            }
        } catch (Exception ignored) {
        }
        return items;
    }
}
