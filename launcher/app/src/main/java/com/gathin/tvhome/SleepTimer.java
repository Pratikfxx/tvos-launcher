package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.widget.Toast;

/**
 * minimal_home's sleep timer: hold Settings on Home, pick 30, 60 or 90 minutes, and the TV goes to sleep then,
 * whatever app is on screen. A minute before, a short notice says so. The end time is kept in preferences and the
 * alarms with the system, so the timer survives the launcher being closed while you watch.
 */
public final class SleepTimer extends BroadcastReceiver {

    private static final String PREFS = "sleep_timer", END = "end_elapsed";
    private static final String ACTION_WARN = "com.gathin.tvhome.SLEEP_WARN", ACTION_SLEEP = "com.gathin.tvhome.SLEEP_NOW";

    /** Starts (or replaces) the timer; 0 minutes turns it off. */
    static void set(Context ctx, int minutes) {
        AlarmManager alarms = ctx.getSystemService(AlarmManager.class);
        alarms.cancel(pending(ctx, ACTION_WARN));
        alarms.cancel(pending(ctx, ACTION_SLEEP));
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (minutes <= 0) {
            p.edit().remove(END).apply();
            return;
        }
        long end = SystemClock.elapsedRealtime() + minutes * 60_000L;
        p.edit().putLong(END, end).apply();
        schedule(alarms, end - 60_000L, pending(ctx, ACTION_WARN));
        schedule(alarms, end, pending(ctx, ACTION_SLEEP));
    }

    /** Exact where Android allows it without asking (Android 11 and older); otherwise within a minute of the time. */
    private static void schedule(AlarmManager alarms, long at, PendingIntent what) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, what);
        } else {
            alarms.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, 60_000L, what);
        }
    }

    /** Whole minutes left, rounded up, or 0 when no timer runs. */
    static int minutesLeft(Context ctx) {
        long end = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(END, 0);
        long left = end - SystemClock.elapsedRealtime();
        return end == 0 || left <= 0 ? 0 : (int) ((left + 59_999L) / 60_000L);
    }

    private static PendingIntent pending(Context ctx, String action) {
        Intent i = new Intent(ctx, SleepTimer.class).setAction(action);
        return PendingIntent.getBroadcast(ctx, action.hashCode(), i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (ACTION_WARN.equals(intent.getAction())) {
            Toast.makeText(ctx, R.string.sleep_warning, Toast.LENGTH_LONG).show();
        } else if (ACTION_SLEEP.equals(intent.getAction())) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(END).apply();
            if (!SleepService.sleepNow()) {
                Toast.makeText(ctx, R.string.sleep_needs_service, Toast.LENGTH_LONG).show();
            }
        }
    }
}
