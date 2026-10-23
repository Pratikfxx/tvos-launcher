# TV OS — handoff

OnePlus TV (D00 "Dubai", Android TV 11, 1280x720, 0.9 GB RAM) at <tv ip>:5555, ADB over Wi-Fi left on by the owner's choice.
Repo: `cleanyourtv/` (fork of github.com/Gathin23/cleanyourtv), branch `oneplus-home-cleanup`, all work uncommitted.

## Rules from the owner
- Ask before using Codex; if used: latest model (`~/.codex/models_cache.json`), medium effort.
- Light testing only: build, one quick look, push. Owner tests on the TV.
- Speed first: nothing may animate or redraw while Home sits idle (an endless pulse once cost 29% CPU).
- Don't disturb the TV while someone watches; push when the owner says.

## Build / push
```bash
cd cleanyourtv/launcher && JAVA_HOME=/opt/homebrew/opt/openjdk@17 TV_HOST=<tv ip> ./build-and-install.sh
cd .. && TV_HOST=<tv ip> tools/theme.sh themes/doom
```
Venv: `cleanyourtv/tools/venv` (adb-shell, pillow). Emulator preview AVD: `TV_Preview` (1280x720).
Previews via theme keys: `mood_preview`, `now_playing_preview`, `discover_preview` (never in themes/doom).

## On the TV now
minimal_home launcher (config.xml), throne wallpaper (themes/doom, day.jpg everywhere), dock YouTube/Netflix/JioHotstar/Crunchyroll/Apple TV with white vector logos, white cut-out logos for the grid, frosted glass on focus, gear opens ProfilePanel, YouTube Music widget top right, compact MatchCard (India sides live via ESPN), NowPlayingCard, StatusLines (cricket), sleep timer (needs Accessibility: "Home screen helper"), now playing (needs Notification access), mood deck with Fresh this week (JustWatch weekly), idle fade 10 min, profile-picker re-send (SleepService).

## Built, NOT pushed yet
- MatchCard dot no longer pulses forever (CPU fix) — push first, re-measure idle CPU (`top`, `dumpsys gfxinfo`).
- DiscoverPage (Left from first dock app): greeting, festival countdown, weather, Continue watching, Fresh this week, Google News headlines, festival/trending/season background; morning auto-open once a day 6–12.
- Parallax wallpaper on focus moves, calmer glow (blend toward grey).
- Mood deck redesign: dark glass card with mood-colour corner light and rim, 4-poster fan, subtitle, mood dots, key chips. Not yet looked at on the emulator.

## Open ideas
Kids mode, reminders line, seasonal wallpapers, Continue row on Home itself.
