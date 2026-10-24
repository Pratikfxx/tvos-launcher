package com.gathin.tvhome;

import android.app.Activity;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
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

import java.util.List;

/**
 * minimal_home's match-day card: while a followed cricket match is live (StatusLines), a card above the dock with
 * both teams, the batting side brighter, the state of play and "Watch on JioHotstar". OK opens the app that streams
 * it. It takes the tagline's place on the left; the now-playing card keeps the right.
 */
final class MatchCard extends FrameLayout {

    interface Host {
        void onMatchCardDown();
        void onMatchCardRight();
        /** Up: to the card above (Tonight's pick) when there is one; false lets focus move as usual. */
        boolean onMatchCardUp();
        /** Left: the screen's left edge, which opens Discover. */
        void onMatchCardLeft();
        void onMatchCardShown(boolean shown);
        /** True while the grid or the deck covers the dock's page: the card stays faded out. */
        boolean cardsCovered();
    }

    static final class Team {
        final String abbr, name, score;
        final boolean batting;

        Team(String abbr, String name, String score, boolean batting) {
            this.abbr = abbr;
            this.name = name;
            this.score = score;
            this.batting = batting;
        }
    }

    static final class Match {
        final String kicker, summary;
        final List<Team> teams;

        /** A break's name ("Stumps  ·  Day 1") while nobody is playing; null when play is live. */
        String paused;

        Match(String kicker, String summary, List<Team> teams) {
            this.kicker = kicker;
            this.summary = summary;
            this.teams = teams;
        }
    }

    private static final String WATCH_PACKAGE = "in.startv.hotstar";

    private final Activity activity;
    private final Host host;
    private final float density;
    private final TextView kicker, summary, watch;
    private final View dot;
    private final LinearLayout rows, column;
    /** Unselected the card is one line ("LIVE · IND 145/3 (18.2 ov) · AUS"); selected it opens up to the full card. */
    private String fullKicker = "", compactLine = "";
    private boolean expanded;
    /**
     * Match-day mode (match_day): while play is live the card stays open to a medium scorecard (both teams'
     * scores) even unselected; selected it opens fully. At a break it is one line again.
     */
    private boolean matchDayOn, matchDay;

    void setMatchDayMode(boolean on) {
        matchDayOn = on;
    }

    MatchCard(Activity activity, Host host) {
        super(activity);
        this.activity = activity;
        this.host = host;
        density = getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x8C0A0A0C);
        bg.setCornerRadius(dp(18));
        bg.setStroke(Math.max(1, dp(1) / 2), 0x1FFFFFFF);
        setBackground(bg);
        setPadding(dp(18), dp(14), dp(18), dp(14));
        setFocusable(true);
        setFocusableInTouchMode(true);
        setDefaultFocusHighlightEnabled(false);
        setVisibility(GONE);

        column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        addView(column, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        column.addView(top);
        dot = new View(activity);
        GradientDrawable red = new GradientDrawable();
        red.setShape(GradientDrawable.OVAL);
        red.setColor(0xFFFF3B3B);
        dot.setBackground(red);
        top.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        kicker = label(11, 0xB3FFFFFF, R.font.outfit_medium);
        kicker.setLetterSpacing(0.16f);
        kicker.setAllCaps(true);
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        klp.setMarginStart(dp(8));
        top.addView(kicker, klp);

        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(8);
        column.addView(rows, rlp);

        summary = label(13, 0x99FFFFFF, R.font.outfit_regular);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6);
        column.addView(summary, slp);

        watch = label(13, 0xFFFFFFFF, R.font.outfit_medium);
        watch.setText(R.string.match_watch);
        watch.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_watch_hotstar, 0, 0, 0);
        watch.setCompoundDrawablePadding(dp(8));
        watch.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(12);
        column.addView(watch, wlp);

        setOnFocusChangeListener((v, focused) -> {
            setExpanded(focused);
            bg.setStroke(Math.max(1, dp(1) / 2), focused ? 0x80FFFFFF : 0x1FFFFFFF);
        });
        setPivotX(0);
        setExpanded(false);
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

    /** Shows this match, or hides the card for null. */
    void show(Match m) {
        if (m == null) {
            if (getVisibility() == VISIBLE) {
                boolean hadFocus = hasFocus();
                animate().alpha(0f).setDuration(220).withEndAction(() -> {
                    setVisibility(GONE);
                    dot.animate().cancel();
                    host.onMatchCardShown(false);
                }).start();
                if (hadFocus) host.onMatchCardDown();
            }
            return;
        }
        fullKicker = m.kicker;
        matchDay = matchDayOn && m.paused == null;
        // At a break the card says so ("Stumps · Day 1") with a grey dot; "Live" and the red dot only while play is on.
        StringBuilder line = new StringBuilder(m.paused != null ? m.paused : activity.getString(R.string.match_live));
        ((GradientDrawable) dot.getBackground()).setColor(m.paused != null ? 0xFF8A8A8E : 0xFFFF3B3B);
        for (Team t : m.teams) {
            line.append("  \u00B7  ").append(t.abbr);
            if (!TextUtils.isEmpty(t.score)) line.append(' ').append(t.score.replace("  ", " "));
        }
        compactLine = line.toString();
        summary.setText(m.summary == null ? "" : m.summary);
        summary.setVisibility(!expanded || TextUtils.isEmpty(m.summary) ? GONE : VISIBLE);
        rows.removeAllViews();
        for (Team t : m.teams) {
            LinearLayout row = new LinearLayout(activity);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int color = t.batting ? 0xFFFFFFFF : 0x99FFFFFF;
            TextView abbr = label(24, color, R.font.outfit_regular);
            abbr.setText(t.abbr);
            row.addView(abbr, new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView score = label(24, color, R.font.outfit_light);
            score.setText(TextUtils.isEmpty(t.score) ? activity.getString(R.string.match_yet_to_bat) : t.score);
            if (TextUtils.isEmpty(t.score)) score.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            row.addView(score, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            rows.addView(row, lp);
        }
        setExpanded(hasFocus());   // match-day's medium card, or one line, for the new score
        if (getVisibility() != VISIBLE) {
            setAlpha(0f);
            setVisibility(VISIBLE);
            animate().alpha(host.cardsCovered() ? 0f : 1f).setDuration(300).start();
            pulse();
            host.onMatchCardShown(true);
        }
    }

    /** One line when not selected; the teams, the state of play and "Watch on JioHotstar" when selected. */
    private void setExpanded(boolean on) {
        boolean was = expanded;
        expanded = on;
        boolean medium = !on && matchDay;
        boolean open = on || medium;
        kicker.setText(open ? fullKicker : compactLine);
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, open ? 11 : 13);
        kicker.setAllCaps(open);
        kicker.setLetterSpacing(open ? 0.16f : 0.02f);
        kicker.setTextColor(open ? 0xB3FFFFFF : 0xE6FFFFFF);
        rows.setVisibility(open ? VISIBLE : GONE);
        // The medium card keeps the scores a size smaller, so it fits under the clock's weather lines.
        for (int i = 0; i < rows.getChildCount(); i++) {
            ViewGroup row = (ViewGroup) rows.getChildAt(i);
            for (int k = 0; k < row.getChildCount(); k++) {
                TextView t = (TextView) row.getChildAt(k);
                if (t.getTextSize() > dp(16)) t.setTextSize(TypedValue.COMPLEX_UNIT_SP, on ? 24 : 18);
            }
        }
        watch.setVisibility(on ? VISIBLE : GONE);
        summary.setVisibility(on && !TextUtils.isEmpty(summary.getText()) ? VISIBLE : GONE);
        ViewGroup.LayoutParams lp = column.getLayoutParams();
        lp.width = on ? dp(380) : medium ? dp(300) : ViewGroup.LayoutParams.WRAP_CONTENT;
        column.setLayoutParams(lp);
        setPadding(dp(open ? 18 : 14), dp(open ? 12 : 9), dp(open ? 18 : 16), dp(open ? 12 : 9));
        if (on && !was) {
            setAlpha(0.6f);
            animate().alpha(1f).setDuration(200).start();
        }
    }

    /**
     * The red dot blinks twice when the card appears, then stays lit. An endless pulse redraws the screen sixty times
     * a second for as long as a match lasts, which on a 1 GB TV costs a third of the CPU while Home sits idle.
     */
    private void pulse() {
        dot.setAlpha(1f);
        dot.animate().alpha(0.25f).setDuration(450).withEndAction(() ->
                dot.animate().alpha(1f).setDuration(450).withEndAction(() ->
                        dot.animate().alpha(0.25f).setDuration(450).withEndAction(() ->
                                dot.animate().alpha(1f).setDuration(450).start()).start()).start()).start();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (!down) openWatch();
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) { if (down) host.onMatchCardDown(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { if (down) host.onMatchCardRight(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) { if (down) host.onMatchCardLeft(); return true; }
        if (code == KeyEvent.KEYCODE_DPAD_UP && down && host.onMatchCardUp()) return true;
        return super.dispatchKeyEvent(event);
    }

    private void openWatch() {
        Intent i = activity.getPackageManager().getLeanbackLaunchIntentForPackage(WATCH_PACKAGE);
        if (i == null) i = activity.getPackageManager().getLaunchIntentForPackage(WATCH_PACKAGE);
        if (i != null) activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private int dp(float v) {
        return Math.round(v * density);
    }
}
