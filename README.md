# bDSU — a DSU installer in your pocket :3

**bDSU** is a small Android app that installs GSI (Generic System Image) ROMs through DSU (Dynamic System Updates) without needing a computer. Pick a ROM from the built-in catalog or point it at a local `.img` / `.img.xz` / `.img.gz` file; bDSU verifies it, packages it and hands it to the system DSU service. Reboot and your GSI comes up — and a single reboot takes you back to stock whenever you want :)

> **Note:** Every downloaded ROM is checked with **SHA-256** before it is installed, so you can sit back and relax :]

Current version: **1.7.2** (versionCode 127) • Minimum Android 10 (API 29) • Package: `com.ayzlol.bdsu`

## Screenshots :o

Taken on 1.7.2 and stored in `screenshots/`:

| Main screen | GSI ROM catalog | Settings |
|---|---|---|
| <img src="screenshots/ana%20gorunum.png" width="230" alt="bDSU main screen: root connection card, download folder, icon-led Debug device card and local ROM picker"> | <img src="screenshots/gsi%20katalog.png" width="230" alt="bDSU GSI ROM catalog: 31 builds across 11 ROM families"> | <img src="screenshots/ayarlar.png" width="230" alt="bDSU settings: version 1.7.2, update check, root switch and themes"> |

- **Main screen (`ana gorunum.png`)** — Root connection card (connected, with a check-circle icon and no Shizuku needed), ROM download folder, the icon-led "Debug device" card and the local ROM picker.
- **GSI ROM catalog (`gsi katalog.png`)** — 31 builds across 11 ROM families from the remote catalog; tap a family to expand or collapse it.
- **Settings (`ayarlar.png`)** — Current version 1.7.2, the "Check for updates" row, the root switch, Wi-Fi-only downloads and the theme choices (Material You, MIUIX, Frosted).

## What's new in 1.7.2? :D

This release is a polish pass over 1.6.2: theme-matched status icons where you look the most, a few annoying hangs fixed in the background, a handier update check and a noticeably smaller APK. Let's walk through it :]

### Status icons that follow your theme
- Five new Material Icons vectors: `ic_lock_24`, `ic_lock_open_24`, `ic_info_24`, `ic_warning_24` and `ic_check_circle_24` (plus the existing `ic_android`). All of them are tinted with `MaterialTheme.colorScheme`, so they sit nicely in Material You, MIUIX and Frosted, in both dark and light themes.
- **"Debug device" card** is now icon-led: an info icon for the model row, a lock / lock-open / warning icon for the bootloader (locked → `primary`, unlocked → `error`, broken/rollback → warning) and the Android icon for the GSI/stock state.
- **Root/Shizuku connection card** shows a check-circle (connected) or warning (not connected) icon next to the status text, with the matching tint.
- **"Device Information" card** (renamed from "Debug & Diagnostics", and the old debug-only note is gone) swapped the `[WARN]` / `[INFO]` text prefixes for icon rows: a check-circle when the shell is ready ("Root shell active — DSU install ready" / "Shizuku ready — DSU install ready"), warning icons with error tint for potential issues, and info icons for the neutral notes.

### Update check and Settings polish
- The **Settings gear** now shows a small `primary` dot and announces "Settings — update available" when a newer release is out.
- A manual **"Check for updates"** row in Settings with a Check button: it shows "Checking GitHub…", then "Update X available" or "Up to date • 1.7.2". The manual check calls `checkForUpdate(context, force = true)`, bypassing the 12-hour cache, while still sharing the quiet check, the one-notification-per-version rule and the `publishUpdateInfo()` path.
- When an update is waiting, the **version row** in Settings gets a `primaryContainer` highlight and an "Update available" pill; its "Open" action is now a filled button. The row also carries `Role.Button` semantics for TalkBack.
- The update notification title is now **"New update available!"** instead of the old flat "bDSU update available".

### Reliability fixes under the hood
- **No more stuck shell commands:** when `Shell.run()` is cancelled or hits its watchdog, the child is killed and all stdio pipes are closed (`closeProcessStreams`). `copyToFile()` closes the pipes and joins the drain thread with a 1-second cap in its `finally` block, and `Shell.Sink.finish()`/`abort()` do the same through `stopDrain()`. Waiting forever on "Preparing DSU..." is history :]
- **Wake lock:** `BdsuWorkService.acquireWakeLock()` and `onDestroy()` are synchronized; a held lock is never overwritten and an expired reference is dropped and re-acquired cleanly.
- **Download card no longer sticks:** `downloadStarted` is reset on timeout, cancellation, a missing download, failed downloads, verification failure, cleanup failure and unexpected monitor errors. The progress card stops showing an old download.
- **Dead code removed:** the unused `debugDetails` state and all of its assignments are gone.

### Notification permission asked when it makes sense
- On Android 13+, `POST_NOTIFICATIONS` is no longer requested when the app opens. It is asked once, right before your first download or install, so the prompt has a visible reason. Whatever you answer, the download or install still runs; the prompt is shown at most once per session.

### Smaller APK :p
- Compared with the GitHub 1.6.2 release APK (2,109,069 bytes), the signed 1.7.2 APK is **1,922,563 bytes** — **186,506 bytes (≈182 KB, 8.8%) smaller** :D
- `android.enableR8.fullMode=true` is enabled in `gradle.properties`.
- The broad `-keep class org.tukaani.xz.** { *; }` rule is gone from `proguard-rules.pro` (`-dontwarn org.tukaani.**` stays), so unused XZ classes get stripped.
- `easter_egg.png` (76,887 bytes) became `easter_egg.webp` (11,386 bytes).
- `resourceConfigurations += "en"` drops unused translations bundled by AndroidX, and `kotlin-tooling-metadata.json` is excluded from packaging.

## How to use it :)

1. Grab the APK from [GitHub Releases](https://github.com/ayzlol/bdsu-adb-dsu/releases) and install it (Android 10 or newer).
   - **Coming from 1.5.0–1.6.2?** 1.7.2 is signed with a new release key, so Android won't install it on top of the old app. Uninstall the old bDSU first — your downloaded ROM files in shared storage / Download are not touched.
2. Connect Shizuku or turn on root (Settings → "Use root when available"); either one is enough.
3. Pick a GSI from the catalog or select a local file, and choose the folder where ROMs should be saved.
4. Tap "Install into DSU", confirm the system dialog and enjoy your GSI after the reboot :d To go back, use "Reboot to stock" or a normal reboot — DSU is not permanent and nothing gets flashed.

## Quick notes on earlier releases

- **1.6.2** — The catalog's download confirmation button became filled white with ink text so it stays readable in every theme.
- **1.6.0 – 1.6.1** — Remote ROM catalog (ETag-cached), "You're running a GSI" mode, Android 17 entries, three themes, and the hotfix that moved DSU payload staging back to public `Download`.
- **1.5.0** — Optional root support (Magisk/KernelSU/APatch), Shizuku-first install logic and the hidden easter egg in Settings.
- **1.4.1 and earlier** — See [`MODIFICATIONS.txt`](MODIFICATIONS.txt) and the [GitHub Releases](https://github.com/ayzlol/bdsu-adb-dsu/releases) page.

## License and changed files

bDSU is distributed under the **GNU General Public License v3 or later (GPL-3.0-or-later)**. The full license text lives in [`LICENSE`](LICENSE); third-party components and their licenses are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

- Original project: **bDSU - Android DSU sideloader**, Copyright (C) 2025-2026 unfayd and ayzlol (the_pan), SPDX-License-Identifier: GPL-3.0-or-later.
- The 1.7.2 modifications are released under the same GPL-3.0-or-later terms and add no extra warranty.
- As required by GPL-3.0 section 5(a), the modification notice is kept in [`MODIFICATIONS.txt`](MODIFICATIONS.txt).

### Files changed in 1.7.2 (relative to 1.6.2)

| File | What changed |
|---|---|
| `app/src/main/java/com/bdsu/app/MainActivity.kt` | Theme-matched status icons and the `DeviceInfoRow` helper; icon rows in the "Debug device", "Device Information" and Root/Shizuku cards; "Debug & Diagnostics" renamed to "Device Information"; Settings version-row badge and `Role.Button`; gear update dot; manual "Check for updates" row with `checkForUpdate(force = true)` and `publishUpdateInfo()`; "New update available!" notification title; contextual notification permission; `Shell.run`/`copyToFile`/`Sink` stream cleanup; synchronized wake lock; `downloadStarted` resets; `debugDetails` removal. The GPL header keeps the original copyright and adds the 1.7.2 modification note. |
| `app/src/main/res/drawable/ic_lock_24.xml`, `ic_lock_open_24.xml`, `ic_info_24.xml`, `ic_warning_24.xml`, `ic_check_circle_24.xml` | New 24dp Material Icons vectors (Apache-2.0, Google Material Icons); `#FFFFFFFF` fill, tinted at runtime with `MaterialTheme.colorScheme`. |
| `app/src/main/res/drawable/easter_egg.png` → `easter_egg.webp` | Converted to WebP (76,887 → 11,386 bytes); the PNG was removed. |
| `gradle.properties` | Added `android.enableR8.fullMode=true`; dropped the machine-specific `org.gradle.java.home` override. |
| `app/proguard-rules.pro` | Removed the broad `org.tukaani.xz.**` keep rule; kept `-dontwarn org.tukaani.**`. |
| `app/build.gradle.kts` | `versionCode` 126 → 127, `versionName` 1.6.2 → 1.7.2; `resourceConfigurations += "en"`; excluded `kotlin-tooling-metadata.json`. |
| `README.md`, `RELEASE_NOTES.md`, `USER_GUIDE.md`, `SOURCE_CODE_GUIDE.md`, `BUILDING.md`, `release/README.md` | 1.7.2 overview, release notes, usage and source guides refreshed for the new icons, update check and themes. |
| `MODIFICATIONS.txt` | Extended with the 1.7.2 modification notice. |
| `THIRD_PARTY_NOTICES.md` | Added the Material Icons (Apache-2.0) notice. |
| `screenshots/ana gorunum.png`, `screenshots/ayarlar.png`, `screenshots/gsi katalog.png`, `screenshots/README.md` | 1.7.2 screenshots and the updated gallery. |
| `fastlane/metadata/android/en-US/` | 31-build description, 127 changelog and 1.7.2 phone screenshots. |
| `website/index.html`, `website/assets/01-main-screen.jpg`, `02-gsi-rom-catalog.jpg`, `03-settings.jpg`, `website/DESIGN.md` | Landing page refreshed for 1.7.2, 31 builds and the new screenshots. |

All changes stay under the same license; the complete source lives in this repository and on [GitHub](https://github.com/ayzlol/bdsu-adb-dsu).

## Thanks :]

- Huge thanks to the **Shizuku** team; bDSU uses Shizuku for shell access, with optional root as an alternative :3
- Thanks to **unfayd** for code help and testing, and for being the best friend ever :d
- Thanks to **Google Material Icons** for the status icons (Apache-2.0).
- And thanks to everyone who tries the app and sends feedback :)

## A few notes & disclaimer

bDSU is a hobby project. Full transparency: I used AI to help build it, but I put a lot of effort into testing DSU setups, downloads and features directly on my own devices.

If you like the project, a star or a share would mean a lot :] You are totally free to fork, modify and customize it (as long as it is not for malicious use). If you publish a modified build, please keep it under the GPL, share the source and link back to this repo :p

- DSU requires an **unlocked bootloader**.
- DSU is safer than regular flashing, but please proceed with caution. **I assume no responsibility for any potential issues or damages.** The app is provided "as is", with the warranty disclaimer of the GPL.

Best of luck, hope your GSI boots on the first try :dddd
