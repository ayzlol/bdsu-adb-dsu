# bDSU 1.7.2 — Release Notes

**bDSU** is an Android app that installs GSI (Generic System Image) ROMs through DSU (Dynamic System Updates): pick a ROM from the catalog or a local file, and bDSU verifies, packages and hands it to the system DSU service. Shizuku provides shell access, with optional root as an alternative.

- **App name:** bDSU
- **Package:** `com.ayzlol.bdsu`
- **Version:** 1.7.2 (versionCode 127)
- **Min SDK:** 29 (Android 10)
- **Target SDK:** 34
- **Website:** [ayzlol.github.io/bdsu-adb-dsu](https://ayzlol.github.io/bdsu-adb-dsu/)
- **Source:** [github.com/ayzlol/bdsu-adb-dsu](https://github.com/ayzlol/bdsu-adb-dsu)

---

## What's new in 1.7.2

1.7.2 is a polish release over 1.6.2: theme-matched status icons, a manual update check in Settings, a handful of reliability fixes and a smaller APK.

### Theme-matched status icons

Five 24dp Material Icons vectors were added (`ic_lock_24`, `ic_lock_open_24`, `ic_info_24`, `ic_warning_24`, `ic_check_circle_24`) and join the existing `ic_android` glyph. They are tinted at runtime with `MaterialTheme.colorScheme`, so they follow Material You, MIUIX and Frosted in both light and dark themes.

- **Debug device card:** icon rows for model (info), bootloader (lock / lock-open / warning with primary or error tint) and GSI state (Android icon).
- **Root/Shizuku connection card:** a check-circle when connected or a warning when not, in the matching tint.
- **Device Information card** (renamed from "Debug & Diagnostics"): the `[WARN]` / `[INFO]` text prefixes are gone. A check-circle row confirms the active shell is ready ("Root shell active — DSU install ready" / "Shizuku ready — DSU install ready"), potential issues get a warning icon with error tint, and neutral notes get an info icon. The old debug-only note above the card was removed.

### Update check and Settings

- The **Settings gear** shows a small primary dot and is announced as "Settings — update available" when a newer release is published.
- A manual **Check for updates** row (with a Check button) shows "Checking GitHub…", then "Update X available" or "Up to date • 1.7.2". It calls `checkForUpdate(context, force = true)` so it bypasses the 12-hour cache, while sharing the quiet check, the one-notification-per-version rule and `publishUpdateInfo()`.
- When an update is waiting, the version row in Settings gets a `primaryContainer` highlight, an "Update available" pill and a filled **Open** button; the row carries `Role.Button` semantics for TalkBack.
- The update notification title is now **"New update available!"** instead of "bDSU update available".

### Reliability fixes

- **Shell commands can no longer hang the app.** Cancelling or timing out `Shell.run()` interrupts the watchdog, destroys the child and closes all stdio pipes (`closeProcessStreams`). `copyToFile()` closes the pipes and joins its drain thread with a 1-second cap in `finally`; `Shell.Sink.finish()` / `abort()` do the same through `stopDrain()`.
- **Wake lock:** `BdsuWorkService.acquireWakeLock()` and `onDestroy()` are synchronized; a held lock is never overwritten and an expired reference is dropped and re-acquired.
- **Download card resets cleanly:** `downloadStarted` is reset on timeout, cancellation, a missing download, failed downloads, verification failure, cleanup failure and unexpected monitor errors, so the progress card cannot stay stuck on an old download.
- **Dead code removed:** the unused `debugDetails` state and its assignments are gone.
- **Notification permission on Android 13+** is no longer requested at launch. It is asked once, right before the first download or install, and the action continues whatever the answer.

### Smaller APK

- Signed APK: **1,922,563 bytes** vs 2,109,069 bytes for the GitHub 1.6.2 release APK — **186,506 bytes (≈182 KB, 8.8%) smaller**.
- `android.enableR8.fullMode=true` in `gradle.properties`.
- The broad `-keep class org.tukaani.xz.** { *; }` rule was removed from `proguard-rules.pro`; `-dontwarn org.tukaani.**` remains, and unused XZ classes are stripped.
- `easter_egg.png` (76,887 bytes) converted to `easter_egg.webp` (11,386 bytes).
- `resourceConfigurations += "en"` drops unused translations bundled by AndroidX, and `kotlin-tooling-metadata.json` is excluded from packaging.
- The machine-specific `org.gradle.java.home` override was dropped from `gradle.properties`, so the build uses the JDK that runs Gradle.

### Code changes in 1.7.2

| Area | Change |
|------|--------|
| `app/src/main/java/com/bdsu/app/MainActivity.kt` | `DeviceInfoRow` and theme-tinted icon rows in the device, Root/Shizuku and Device Information cards; "Debug & Diagnostics" renamed to "Device Information" and the debug note removed; `closeProcessStreams`, bounded `copyToFile` drain join and `Shell.Sink.stopDrain`; synchronized `acquireWakeLock`/`onDestroy`; `downloadStarted` resets; `debugDetails` removed; contextual `POST_NOTIFICATIONS` request; `checkForUpdate(force)`, `publishUpdateInfo()`, Settings "Check for updates" row, version-row highlight/pill/button and `Role.Button`, gear update dot; "New update available!" notification title; 1.7.2 header note. |
| `app/src/main/res/drawable/ic_lock_24.xml`, `ic_lock_open_24.xml`, `ic_info_24.xml`, `ic_warning_24.xml`, `ic_check_circle_24.xml` | New 24dp Material Icons vectors (Apache-2.0). |
| `app/src/main/res/drawable/easter_egg.png` → `easter_egg.webp` | Converted to WebP; PNG removed. |
| `gradle.properties` | Added `android.enableR8.fullMode=true`; dropped `org.gradle.java.home`. |
| `app/proguard-rules.pro` | Removed the `org.tukaani.xz.**` keep rule; kept `-dontwarn org.tukaani.**`. |
| `app/build.gradle.kts` | `versionCode` 127, `versionName` "1.7.2"; `resourceConfigurations += "en"`; `kotlin-tooling-metadata.json` packaging exclude. |
| Docs and metadata | README, RELEASE_NOTES, USER_GUIDE, SOURCE_CODE_GUIDE, BUILDING, MODIFICATIONS, THIRD_PARTY_NOTICES, `release/README.md`, fastlane metadata/changelog/screenshots, the website and 1.7.2 screenshots. |

### Signing key change — read before updating

1.7.2 is signed with a **new release key**. The certificate is:

- DN: `CN=bDSU, OU=Dev, O=bDSU, L=Istanbul, ST=Istanbul, C=TR`
- Certificate SHA-256: `0a3a890e3f9a884f3500275a4b9bf7c2a8a6a0719c7560ee4a776ae481931fb5`

Because Android requires the same signing certificate for in-place updates, **1.7.2 cannot be installed over 1.5.0–1.6.2**. Uninstall the old bDSU first, then install 1.7.2. Uninstalling removes the app's staged files, but not ROM files you saved to shared storage or your own Download folder.

---

## Earlier releases

- **1.6.2** — Filled white catalog Download button; included the 1.6.1 public-Download payload staging hotfix.
- **1.6.0 – 1.6.1** — Remote ETag-cached ROM catalog, "You're running a GSI" mode, Android 17 entries, three theme presets and the public-Download staging fix.
- **1.5.0** — Optional root (Magisk/KernelSU/APatch), Shizuku-first install logic, staged-image cleanup and the hidden easter egg in Settings.
- Full notes for earlier releases are on the [GitHub Releases](https://github.com/ayzlol/bdsu-adb-dsu/releases) page and in [`MODIFICATIONS.txt`](MODIFICATIONS.txt).

---

## Installation

1. Download `bDSU-1.7.2.apk` from this release.
2. Allow installs from your browser/file manager if prompted.
3. Install and open bDSU.
4. Connect Shizuku, or enable root and approve the request in your root manager.
5. Pick a catalog ROM or a local `.img`, `.img.xz` or `.img.gz`, choose userdata, and let bDSU prepare and launch the DSU installer.
6. Confirm the install in the system DSU dialog and reboot.

### Upgrade note

Uninstall bDSU 1.5.0–1.6.2 before installing 1.7.2 (new signing key; see above). Builds older than 1.5.0 also used a different key.

---

## Requirements

- Android 10 (API 29) or newer.
- Shizuku running with permission granted, **or** root from Magisk, KernelSU or APatch.
- An **unlocked bootloader** (required by DSU itself).
- Enough free space for the staged image and the userdata image.

---

## Signing

- Keystore: project release keystore (not shipped in the source tree).
- Certificate DN: `CN=bDSU, OU=Dev, O=bDSU, L=Istanbul, ST=Istanbul, C=TR`
- Certificate SHA-256: `0a3a890e3f9a884f3500275a4b9bf7c2a8a6a0719c7560ee4a776ae481931fb5`
- APK SHA-256: `968815074e2a29e29bcb090d52d3a80be7f4a74cc005f29e1f8bd66956af518d`

Verify the download with:

```bash
apksigner verify --print-certs bDSU-1.7.2.apk
```

---

## Notes

- bDSU is a hobby project. AI was used as a development aid, and the paths it ships are exercised on real devices.
- DSU is safer than flashing, but it is not risk-free. The author assumes no responsibility for damage or data loss.
- bDSU is free software under GPL-3.0-or-later. Modified builds are welcome; keep the same license, share the source and link back to the repository.

Wishing you a smooth install. :]
