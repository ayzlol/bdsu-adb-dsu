# bDSU 1.6.2 — Release Notes

**bDSU** is an Android app that makes installing a GSI ROM through DSU (Dynamic System Updates) simple: pick a ROM from the catalog or a local file, let bDSU verify, package and hand it to the system DSU service, then reboot into it. Shizuku provides the shell access, with optional root as an alternative.

- **App name:** bDSU
- **Package:** `com.ayzlol.bdsu`
- **Version:** 1.6.2 (versionCode 126)
- **Min SDK:** 29 (Android 10)
- **Target SDK:** 34
- **Website:** [ayzlol.github.io/bdsu-adb-dsu](https://ayzlol.github.io/bdsu-adb-dsu/)
- **Source:** [github.com/ayzlol/bdsu-adb-dsu](https://github.com/ayzlol/bdsu-adb-dsu)

---

## What's new in 1.6.2

### The catalog Download button is white

In the ROM catalog, tapping a build opens the "Download ROM" sheet. Its
confirm button was a borderless `TextButton` whose label used `onPrimary` on the
dialog's surface. In the dark palettes that rendered as dark text on a dark
background, and in the light ones as white text on white — the one button that
starts a download was the hardest thing on the screen to read.

It is now a filled **white** button with ink text and a hairline outline, so it
stays legible in all three themes (Material You, MIUIX and Frosted) and on the
gray-white fallback. Only that button changed; the sheet, the catalog and every
other control are untouched.

### 1.6.1 hotfix included

#### Local images failed ~0.1 s after the DSU install started

1.6.0 staged the gzip payload in `/data/local/tmp`. That path is labelled
`shell_data_file`, and AOSP sepolicy contains an explicit rule:

```
neverallow system_app shell_data_file:dir  { no_w_dir_perms open search read };
neverallow system_app shell_data_file:file { open read ioctl lock };
```

`com.android.dynsystem` declares `android:sharedUserId="android.uid.system"`, so
its `InstallationAsyncTask` runs in the `system_app` domain. Its very first step,
`verifyAndPrepare()` → `new URL(mUrl).openStream()`, therefore hit `EACCES`, and
the system DSU notification reported **install failed** almost immediately. The
same `.img.xz` had installed fine on 1.4.1 and 1.5.0 because those releases
staged in public Download.

- **The payload is staged in public Download again** — the FUSE mount `app.te`
  grants to every appdomain (including `system_app`), and the location AOSP's
  own DSU instructions use. Both the documented flow and the two fast paths
  (local `.img.gz` copy and catalog `.xz → gzip`) now write there.
- **`gzip -t`, `chmod 644` and a best-effort `chown system:system`** still run
  before launch, so a root-created file with a restrictive umask is readable by
  uid 1000.
- **Real failure detection now looks at the right process.** The old check
  grepped `gsid` — which never sees the payload path, because the DSU app reads
  the file itself and streams it. bDSU now counts new
  `EACCES`/`Permission denied`/`open failed` lines that name this exact payload
  in the log, against a pre-launch baseline, so:
  - a genuine open failure is reported with its real reason instead of "started";
  - a stale line from an earlier attempt can never abort a later launch;
  - a launch the system accepted is never converted into a failure.
- **Old `/data/local/tmp` leftovers are still swept** on launch, so 1.6.0 users
  recover their disk space automatically.

### Code changes in 1.6.1

| Area | Change |
|------|--------|
| `MainActivity.kt` | Payload staging back to public Download in `launchDsuDocumentedFlow`, `copyLocalGzToDownload` and `stageDownloadAsGz`; `chown system:system` folded into the launch command; `payloadReadFailures()` baseline + reworked `confirmDsuLaunchStarted()` that watches the process that actually opens the payload. |
| `app/build.gradle.kts` | `versionCode 125`, `versionName "1.6.1"`. |
| Docs | README, RELEASE_NOTES, USER_GUIDE and SOURCE_CODE_GUIDE corrected to the public-Download requirement and the sepolicy root cause. |

### Code changes in 1.6.2

| Area | Change |
|------|--------|
| `MainActivity.kt` | The "Download ROM" confirm button is a filled white `Button` with `Color(0xFF1C1B1F)` content and a hairline outline instead of an `onPrimary`-labelled `TextButton`. |
| `app/build.gradle.kts` | `versionCode 126`, `versionName "1.6.2"`. |

### Remote ROM catalog

Everything from 1.6.0 is unchanged: the catalog is fetched from
`https://ayzlol.github.io/bdsu-adb-dsu/catalog.json` with ETag caching and
validation, so new GSIs still appear without an APK update.

---

## What was new in 1.6.0 (superseded by 1.6.2)

### Root-mode install fix (local `.img.xz`) — reverted

1.6.0 tried to fix a root-mode failure by moving the payload to
`/data/local/tmp`. The reasoning was that a payload written into public Download
by `su` is root-owned. The move was wrong: `/data/local/tmp` is unreadable to
`system_app` by policy, so it broke every backend on every device. 1.6.1 restored
public Download and fixes the ownership angle with `chmod 644` plus a best-effort
`chown system:system`.

- **The compressor is detached** from the `su` session (`setsid -w`, `nohup`
  fallback) so it cannot be killed mid-write. This part is kept.
- **Every package is verified before launch** with `gzip -t`, then `chmod 644`,
  plus `chown system:system` under root. This part is kept.
- **Automatic backend retry:** a failed launch is still retried once through the
  other backend (root ↔ Shizuku), reusing the already-verified package rather
  than recompressing.
- **Free-space preflight** now targets public Download and fails early with a
  clear message instead of dying halfway through a 5–15 minute compression.

### Remote ROM catalog

- The catalog is fetched from `https://ayzlol.github.io/bdsu-adb-dsu/catalog.json` with ETag caching, so new GSIs appear without an APK update.
- Every entry is validated before use: HTTPS `github.com/.../releases/download/...` only, a real 64-hex SHA-256, a positive byte size, and non-empty family/version/Android/architecture. Invalid entries are dropped, never installed.
- 64 KB body cap, 200-entry cap, last-good cache fallback, and the baked-in list when offline.
- The **Refresh ROM list** row shows whether the catalog is remote or built-in.

### You're running a GSI

- bDSU detects `ro.gsid.image_running` and shows a **You're running a GSI** card naming the build it launched.
- It explains that nothing was flashed and one reboot returns to stock, with a **Reboot to stock** action and confirmation.
- Staged images and old packages are cleaned up automatically after the DSU boots.

### Android 17 entries

- Added the verified **LineageOS 24.0 (Android 17)** Vanilla and GApps builds, with the exact byte sizes and SHA-256 values published on the upstream release. No pure-AOSP Android 17 GSI is published yet, so these are labelled LineageOS — not AOSP.

### Three themes (colours only)

- **Material You** (default on Android 12+), **MIUIX** (HyperOS-style white/ink with HyperOS blue), and **Frosted** (translucent panels over a blurred wash).
- On Android 10–11, or with **Use phone colors** off, the fallback is a neutral **gray-white paper** palette (`#FAFAFA` surfaces, `#1C1B1F` ink, muted slate-blue accent) instead of the old neon blue.
- Only colours/style change — the layout and menus are untouched.

### Code changes in 1.6.0

| Area | Change |
|------|--------|
| `MainActivity.kt` | `/data/local/tmp` staging (**reverted in 1.6.1**), `gzip -t` gate, `confirmDsuLaunchStarted()`, backend retry, `RomCatalogStore` + ETag client, `isGsiRunning()`/`cleanupAfterGsiBoot()`, `GsiRunningCard`, `ThemeStyle` + MIUIX/Frosted palettes. |
| `app/build.gradle.kts` | `versionCode 124`, `versionName "1.6.0"`. |
| `website/catalog.json` | New remote catalog, generated from the baked-in list (31 entries, schema 1). |
| `website/`, README | 1.6.0 copy, 31-build counts, gray-white fallback note, exact screenshot caption. |

---

## Previous release: 1.5.0

### Optional root support

- **A generic `su` backend joins Shizuku.** Magisk, KernelSU and APatch are all supported through the standard `su -c` contract, with no manager-specific flags or private APIs. bDSU only needs a uid-0 shell, not a modified mount namespace.
- **Root is opt-in at the point of use.** The **Use root when available** switch defaults to on, but `su` is never probed at app startup. The probe runs when you enable the switch or tap **Install into DSU**, with a 3-second watchdog. A missing, denied or timed-out root silently falls back to Shizuku.
- **Shizuku first.** If Shizuku is already connected with permission granted, no root probe happens at all, so a working Shizuku setup never sees a surprise root dialog mid-install. Root is only attempted when Shizuku is unavailable.
- **Live detection status.** Settings shows "Root detected (Magisk/KernelSU/APatch)", "Root not available — Shizuku will be used", "Off • Shizuku will be used" or "Checking for root…" instead of guessing.
- **Backend-aware diagnostics.** The debug panel now reports the active backend, the root switch state, the Shizuku status, binder liveness and permission.

### Staged-image cleanup

- **SD-card staging is covered.** Cleanup now scans every app-external Downloads directory returned by `getExternalFilesDirs()`, so images staged on a removable SD card are no longer left behind forever.
- **7-day automatic window.** Stale raw `.img` files are removed after 7 days (previously 24 hours), so an image used by a DSU verification dialog the user has not confirmed yet survives across launches.
- **Active install is protected.** The exact image a running install is about to hand to the DSU service is passed as `keep` and is never deleted by the sweep.
- **Manual clear.** Settings gains a **Clear staged images** row with the file count and total size. It only offers files older than 6 hours and is disabled while an install is running.

### Hidden easter egg

- **Four taps on the version row.** Tap **bDSU version** in Settings four times within 1.5 seconds to show a hidden cat photo overlay. Tap anywhere to dismiss; it also closes after 5 seconds.

### Marketing website

- **Standalone landing page.** `website/index.html` is a dependency-free page that opens from disk with no build step. It uses the real app screenshots and launcher icon, the ROM-family catalog, safety and requirement sections, and links to GitHub.

### Reliability and correctness fixes

- **Cancellation in the SD → internal copy loop.** The fallback copy now stops cleanly when the coroutine is cancelled instead of running to completion in the background.
- **gzip ISIZE fast-path guard.** The raw `.gz` size is compared against the 4 GiB modulo-2³² limit before trusting the ISIZE field; above that, bDSU falls back to streaming for progress instead of reporting a wrapped size. The limitation is documented in `XzSize.kt`.
- **Main-thread `getprop` removed.** Startup device information now uses `Build`/`DisplayMetrics` reads plus an IO `LaunchedEffect`, removing an ANR risk from a slow property service.
- **Explicit coroutines dependency.** `kotlinx-coroutines-android:1.7.3` is declared in `app/build.gradle.kts` instead of relying on a transitive version.
- **Conditional release signing.** The release `signingConfig` is wired only when a keystore is present, so builds without one still produce an unsigned APK instead of failing validation.
- **Notification throttle.** The ongoing DSU notification updates at most once per second while still showing live bytes, throughput and ETA.
- **Install-gate race fixed.** `startInstall(readyOverride = true)` skips a redundant backend check after a successful root probe, avoiding a double prompt.
- **Root switch cannot wedge.** The Settings probe resets its busy flag in a `finally` block, so rotation or process death during the `su` dialog cannot leave the toggle stuck.

### Code changes in this release

| Area | Change |
|------|--------|
| `MainActivity.kt` | `ShellMode`, `Backend`/`ShizukuBackend`/`RootBackend`, `probeRoot()`, `ensureReady()`, `ready()`, `PREF_USE_ROOT`; Root switch and status UI; easter egg; SD-aware cleanup with a 7-day window and `keep`; diagnostics; install gate; copy-loop cancellation; notification throttle. |
| `XzSize.kt` | gzip ISIZE modulo-2³² behavior documented and guarded at the call site. |
| `app/build.gradle.kts` | `versionCode 123`, `versionName "1.5.0"`; explicit coroutines dependency; release signing wired only when a keystore exists. |
| `website/` | New standalone landing page, design record and app assets. |
| Docs | README, USER_GUIDE, RELEASE_NOTES and MODIFICATIONS updated for optional root and 1.5.0. |

See [`MODIFICATIONS.txt`](MODIFICATIONS.txt) for the complete GPL-3.0-style change notice.

---

## Installation

1. Download `bDSU-1.6.2.apk` from this release.
2. Allow installs from your browser/file manager if prompted.
3. Install and open bDSU.
4. Connect Shizuku, or enable root and approve the request in your root manager.
5. Pick a catalog ROM or a local `.img`, `.img.xz` or `.img.gz`, choose userdata, and let bDSU prepare and launch the DSU installer.
6. Confirm the install in the system DSU dialog and reboot.

### Upgrade note

1.6.0, 1.6.1 and 1.6.2 are signed with the same key as 1.5.0, so 1.6.2 installs **in place** over 1.5.0, 1.6.0 or 1.6.1 and keeps your settings. Builds older than 1.5.0 used a different key: uninstall those first. Downloaded ROM files are not removed by uninstalling the app.

---

## Requirements

- Android 10 (API 29) or newer.
- Shizuku running with permission granted, **or** root from Magisk, KernelSU or APatch.
- An **unlocked bootloader** (required by DSU itself).
- Enough free space for the staged image and the userdata image.

---

## Signing

- Keystore: project release keystore (not shipped in the source tree).
- Certificate DN: `CN=ayaz, OU=Bdsu_, O=bdsu, L=., ST=., C=99`
- SHA-256: `8a9ad8ab1421d01d0063728849e057b740dda1239b0e31c3ed45cbb13dfc8aa8`

Verify the download with:

```bash
apksigner verify --print-certs bDSU-1.6.2.apk
```

---

## Notes

- bDSU is a hobby project. AI was used as a development aid; the paths it ships are exercised on real devices, and 1.6.2 restores the public-Download staging that shipped and worked in 1.5.0. The 1.6.0 failure was traced to AOSP's explicit `neverallow system_app shell_data_file` rule.
- DSU is safer than flashing, but it is not risk-free. The author assumes no responsibility for damage or data loss.
- Forks and modified builds are welcome; please credit the project and link back to the repository.

Wishing you a smooth install. :]
