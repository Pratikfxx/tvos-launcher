package com.gathin.tvhome;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * minimal_home's nightly cleanup (nightly_cleanup): at about 4 in the morning, the apps sitting in the background
 * (streaming apps, the Play Store) are let go with killBackgroundProcesses, which never touches what is on screen
 * or playing, and the launcher drops its own cached picks. On a 1 GB TV that keeps the next day's first app switches
 * from swapping. Google Play services and the system are left alone.
 */
public final class NightlyCleanup extends BroadcastReceiver {

    private static final String ACTION = "com.gathin.tvhome.NIGHTLY_CLEANUP";

    /** Home sets the daily alarm (once is enough; setting it again only replaces it). */
    static void arm(Context ctx) {
        AlarmManager alarms = ctx.getSystemService(AlarmManager.class);
        if (alarms == null) return;
        LocalDateTime next = LocalDateTime.now().withHour(4).withMinute(0).withSecond(0).withNano(0);
        if (!next.isAfter(LocalDateTime.now())) next = next.plusDays(1);
        long at = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        Intent i = new Intent(ctx, NightlyCleanup.class).setAction(ACTION);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 11, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        alarms.setInexactRepeating(AlarmManager.RTC_WAKEUP, at, AlarmManager.INTERVAL_DAY, pi);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        new Thread(() -> {
            try {
                clean(app);
            } finally {
                result.finish();
            }
        }, "nightly-cleanup").start();
    }

    static int clean(Context ctx) {
        ActivityManager am = ctx.getSystemService(ActivityManager.class);
        PackageManager pm = ctx.getPackageManager();
        int n = 0;
        for (ApplicationInfo info : pm.getInstalledApplications(0)) {
            boolean user = (info.flags & ApplicationInfo.FLAG_SYSTEM) == 0 || (info.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            boolean store = "com.android.vending".equals(info.packageName);
            if (!(user || store) || ctx.getPackageName().equals(info.packageName)) continue;
            if (info.packageName.startsWith("com.google.android.gms") || info.packageName.equals("com.google.android.katniss")) continue;
            am.killBackgroundProcesses(info.packageName);
            n++;
        }
        FreshPicks.dropCache();
        DailyMoods.dropCache();
        return n;
    }
}
