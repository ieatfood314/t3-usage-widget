# T3 Usage widget

A Nothing-OS-styled Android home-screen widget (2x3) showing the Claude / Codex / Antigravity
subscription limits that T3 Code knows about. It replaces the stock T3 Code "Subscription usage"
widget without forking or modifying the T3 Code app, so Play Store updates keep flowing.

## How the data flows

```
T3 server (nas, t3code.service)
  └─ writes ~/.t3/caches/{claudeAgent,codex}.json  (re-probed every 5 min while a T3 client is connected)
      └─ systemd --user: t3-usage-export.path / .timer → ~/.local/bin/t3-usage-export
          └─ ~/.local/share/t3-usage/usage.json
              └─ tailscale serve --https=10000 (tailnet only)
                  └─ phone: this app fetches https://<nas>.<tailnet>.ts.net:10000/usage.json
                      every 15 min (JobScheduler), on widget taps, and on launcher updates
```

The widget shows T3's `checkedAt` time in the footer ("AS OF 9:24"). A red `!` there means the
phone's last fetch failed (Tailscale down, NAS asleep...). Percentages default to **% left** (with
a `% LEFT / % USED` toggle in the settings app); bar and number turn red at 85 % used ("almost
out"). When a window includes `windowDurationMins` alongside `resetsAt`, a taller column of dots on
the bar marks where even usage over the window would sit, paired with `AHEAD` (in red), `ON PACE`,
or `UNDER`. Windows whose reset time has passed are shown as 0 % used / "RESET" until T3 re-probes.
The "RESETS 2H 37M" countdowns are recomputed locally about once a minute (an inexact, non-wakeup
`AlarmManager` repeat that only runs while the phone is awake), so they keep ticking with no T3
client connected.

Tap the widget body → opens T3 Code's usage screen (`t3code://settings/usage?tab=limits`) and
schedules fetches (T3 itself re-probes when it comes to the foreground). Tap the bottom strip →
refresh in place. The launcher icon opens a small settings/diagnostics screen (URL, `% left / % used`
toggle, last fetch, last error, widget sizes, and live theme diagnostics).

## Rendering and theming

`UsageRenderer` draws two `ALPHA_8` masks (mono + red) which the launcher tints via
`android:tint`, so the widget follows the system light/dark theme without re-rendering. Fonts are
Nothing's own from `/system/fonts` (`Ndot-57`, `NDot57Caps`, `LetteraMonoLL`), with a monospace
fallback on other phones.

Layout is specified in dp and scaled to whatever size the launcher reports (`OPTION_APPWIDGET_SIZES`):
- When every provider fits on one screen (e.g. stretched taller), it renders as a single static view.
- When limits overflow the widget height, it becomes a continuous scrollable `ListView` (one header
  per provider, an auto-hiding thin scrollbar, a pinned footer, and clean whole-row viewport cuts).

On Nothing OS 5.0, `NothingTheme` matches the launcher's **Classic**, **Dynamic** color, and
**Translucent** ("Lucent") widget styles automatically with Nothing's `20dp` card radius:
- Solid modes (Classic and Dynamic) resolve the system's global `system_neutral1_50` /
  `system_neutral1_900` surface colors so the card matches Nothing's own widgets without being
  overridden by local wallpaper extraction.
- Translucent mode (`nt_theme_style = 2`) reads Nothing's optional
  `com.nothing.dynamiccolor:color/container_frosted_backdrop` token with an unblurred contrast floor.
- `RefreshJob` watches `nt_theme_style` and `theme_customization_overlay_packages` via
  `JobScheduler` `TriggerContentUri` so theme and color switches apply automatically.

## Building

Self-contained toolchain in `~/.local/android-toolchain` (JDK 17, Gradle 8.11.1, SDK 35), no root.
The published APK has no URL baked in: install it, open **T3 Usage** from the launcher and paste
your `usage.json` address. To bake one into your own build, add `defaultUrl=https://...` to
`local.properties` (gitignored).

```
./build.sh        # → app/build/outputs/apk/release/app-release.apk (signed with ~/.config/t3usage/release.jks)
./install.sh      # adb over wireless debugging if connected (hadb), else Termux + installer prompt
```

GitHub Actions (`.github/workflows/build.yml`) also runs the Robolectric unit tests
(`gradle testDebugUnitTest`), exports dark/light widget preview PNGs, and builds the APK on every
push and pull request.

`hadb` = `~/.local/bin/hadb`, adb pinned to the phone's Tailscale IP:port. Re-pair with
`adb pair <ip:port> <code>` if the phone forgets it. Debug hooks (adb):

```
hadb shell am start -n ca.heeney.t3usage/.SettingsActivity --activity-clear-task --ez refresh true
hadb shell am start -n ca.heeney.t3usage/.SettingsActivity --activity-clear-task --ei preview_w 177 --ei preview_h 282
```

The preview lands in `Download/` on the phone as a PNG.
