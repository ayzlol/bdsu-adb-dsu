**bDSU** is an Android app for installing GSI ROMs through DSU (Dynamic System Updates). Pick a ROM from the built-in catalog or a local file, let bDSU verify and package it, then reboot into it. Shizuku provides the shell access; root is optional.

> 💡 **Note:** Downloads include automatic **hash verification** to guarantee file integrity!

## Screenshots

Screens Captured on a XIaomi Redmi Note 9 Pro running Android 17 (API 37) with bDSU 1.5.0 and with the ksu root *you can use without root*

| Main screen | GSI ROM catalog |
|---|---|
| <img src="screenshots/01-main-screen.jpg" width="240" alt="bDSU main screen with root connected"> | <img src="screenshots/02-gsi-rom-catalog.jpg" width="240" alt="bDSU GSI ROM catalog"> |

| Settings | Easter egg |
|---|---|
| <img src="screenshots/03-settings.jpg" width="240" alt="bDSU settings showing version 1.5.0 and optional root"> | <img src="screenshots/04-easter-egg.jpg" width="240" alt="bDSU hidden easter egg overlay"> |

More detail in [`screenshots/README.md`](screenshots/README.md).

### What's new in 1.6.2

#### ⚪ White Download button

* The **Download** button in the ROM catalog's download sheet is now filled white with ink text and a hairline outline. It used to be a borderless text button labelled with `onPrimary`, which made it dark-on-dark in the dark themes and white-on-white in the light ones. It is legible in all three themes now; nothing else in the sheet changed.

#### 🐞 Hotfix: installs no longer fail ~0.1 s after the DSU dialog appears

* **1.6.0 staged the payload in `/data/local/tmp`, which the DSU app cannot read.** That path is `shell_data_file`, and AOSP sepolicy has an explicit `neverallow system_app shell_data_file:file { open read ioctl lock }`. `com.android.dynsystem` runs as `android.uid.system` (`system_app`), so its first read failed with `EACCES` and the system reported **install failed** almost immediately. The payload is staged in **public Download** again — the FUSE mount `system_app` may read, and the location AOSP's DSU instructions use.
* **The compressor is detached from the `su` session** (`setsid -w`, with `nohup` fallback), so it can no longer be killed mid-write.
* **Every package is verified before launch** with `gzip -t`, then `chmod 644` (and a best-effort `chown system:system` under root).
* **Real failure detection now watches the process that actually opens the file.** bDSU counts new `EACCES`/`Permission denied`/`open failed` lines naming this exact payload, against a pre-launch baseline. A genuine rejection is reported with its real reason; a stale line or an accepted launch can never be turned into a false failure.
* **Automatic backend retry.** If a launch fails, bDSU retries once through the other backend (root ↔ Shizuku) and reuses the already-verified package.
* Everything from 1.6.0 — remote catalog, GSI-running mode, Android 17 entries, three themes — is unchanged.

#### Remote ROM catalog

* The catalog is now fetched from `https://ayzlol.github.io/bdsu-adb-dsu/catalog.json` with ETag caching, so new GSIs appear without an APK update.
* Every entry is validated before use: HTTPS `github.com/.../releases/download/...` only, a real 64-hex SHA-256, a positive byte size, and non-empty family/version/Android/architecture. Invalid entries are dropped, never installed.
* 64 KB body cap, 200-entry cap, last-good cache fallback, and the baked-in list when offline.
* New **Refresh ROM list** row shows whether the catalog is remote or built-in.

#### You're running a GSI

* bDSU detects `ro.gsid.image_running` and shows a **You're running a GSI** card naming the build it launched.
* Explains that nothing was flashed and one reboot returns to stock, with a **Reboot to stock** action and confirmation.
* Automatically cleans up staged images and old packages after the DSU boots.

####  Android 17 entries

* Added the verified **LineageOS 24.0 (Android 17)** Vanilla and GApps builds, with the exact byte sizes and SHA-256 values published on the upstream release.

####  Three themes (colours only)

* **Material You** (default on Android 12+), **MIUIX** (HyperOS-style white/ink + HyperOS blue), and **Frosted** (translucent panels over a blurred wash).
* On Android 10–11, or with **Use phone colors** off, the fallback is a neutral **gray-white paper** palette (`#FAFAFA`/`#1C1B1F`, muted slate-blue accent) instead of the old neon blue.
* Only colours/style change — the layout and menus are untouched.

### What's new in 1.5.0

#### New Features

* **Optional root support (all root managers).**  
  bDSU can now use a normal `su` shell instead of Shizuku. Magisk, KernelSU and APatch are all supported through the same generic `su -c` contract — no manager-specific flags or private APIs. The **Use root when available** switch in Settings defaults to **on**, but `su` is **never probed at app startup**. The probe runs only when you enable the switch or when you tap **Install into DSU** with the switch on. If root is missing, denied, or times out (3 s watchdog), bDSU silently falls back to Shizuku — the app keeps working exactly as before.

* **Shizuku-first, root-optional install logic.**  
  The install pipeline checks Shizuku first. If Shizuku is already connected with permission granted, no root probe happens at all. This means devices with a working Shizuku setup never see a surprise root dialog mid-install. Root is only attempted when Shizuku is unavailable (not installed, not running, or permission denied).

* **Root status line in Settings.**  
  The **Use root when available** row now shows a live detection status:  
  – "Root detected (Magisk/KernelSU/APatch)" when active  
  – "Root not available — Shizuku will be used" when the probe failed  
  – "Off • Shizuku will be used" when the switch is off  
  – "Checking for root…" while a probe is running

* **Easter egg in About/version row.**  
  Tap the **bDSU version** row in Settings **four times within 1.5 seconds** to reveal a hidden cat photo overlay. Tap anywhere to dismiss. The overlay auto-dismisses after 5 seconds. Purely for fun

#### Reliability & Correctness Fixes

* **Staged-image cleanup now covers SD card.**  
  Raw `.img` files staged on **both** internal storage and the removable SD card (when "Use SD card for DSU staging" is enabled) are now scanned and cleaned. The `stagedImageFiles()` function iterates `context.getExternalFilesDirs(DIRECTORY_DOWNLOADS)` instead of only the first directory.

* **7-day stale file window (was 24 hours).**  
  The automatic cleanup now removes raw staged images older than **7 days** (previously 24 h). This prevents a staged image from being deleted while a user has a DSU verification dialog open across a reboot or long pause — the image stays intact until the user confirms or cancels the install. The "Clear staged images" button in Settings still only offers files older than 6 hours.

* **Protected "keep" file during active install.**  
  `cleanupStaleStagedImages(context, keep = preparedImage)` is called with the exact file the DSU installer is about to use. That file is excluded from deletion even if it exceeds the age threshold.

* **Cancellation in SD → internal copy loop.**  
  The fallback copy from SD staging to internal storage now respects coroutine cancellation. If the user leaves the screen or the install is aborted, the copy stops cleanly instead of running to completion in the background.

* **gzip ISIZE fast-path guard corrected.**  
  The `GZIP_ISIZE_MODULUS = 4 GiB` constant is now used as a fast-path check: when the raw `.gz` file size is under 4 GiB, the ISIZE field is the exact uncompressed size. Above 4 GiB it wraps, so the caller falls back to streaming decompression for progress. Documentation in `XzSize.kt` now explicitly states the modulo-2³² behavior.

* **Main-thread `getprop` removed.**  
  The blocking `getprop` call that ran on the UI thread during startup has been replaced with `Build`/`DisplayMetrics` reads (instant) plus an `IO` `LaunchedEffect` for any remaining device profile queries. No more ANR risk from a slow property service.

* **Explicit coroutines dependency.**  
  Added `kotlinx-coroutines-android:1.7.3` to `app/build.gradle.kts` — no longer relies on transitive AGP inclusion.

* **Conditional release signing.**  
  The `release` `signingConfig` is now wired **only when `storeFile != null`** (i.e. a keystore exists). CI/builds without a keystore no longer fail on `:app:validateSigningRelease`.

* **Progress notification throttled to 1/s.**  
  The ongoing "DSU operations" notification now updates at most once per second, eliminating notification spam during fast stages (SHA-256, gzip, copy) while still showing live bytes/MB/s/ETA.

* **`readyOverride` path in install gate.**  
  `startInstall(readyOverride = true)` skips the Shizuku/root re-check when the root probe branch already verified the backend, avoiding a double-prompt race.

* **Switch probe `finally` block.**  
  The Settings root-switch probe now resets `rootBusy = false` in a `finally` block — rotation or process death while the `su` dialog is up can never wedge the toggle.

#### Internal Improvements

* **Shell abstraction.**  
  New `ShellMode` enum (`ROOT` / `SHIZUKU`), `Backend` interface with `ShizukuBackend` (reflective `Shizuku.newProcess`) and `RootBackend` (`ProcessBuilder("su", "-c", script)`), single `probeRoot()`, `ensureReady()`, `ready()`, `run()` entry points. All existing call sites (`Shell.run`, `Shell.copyToFile`, etc.) now route through the selected backend automatically.

* **Unified `Shell.status()` and `Shell.ready()`.**  
  `ready()` returns `true` when *either* backend is usable (active root shell OR Shizuku READY). The connection card, install button enable/disable, and diagnostics all use this.

* **Diagnostics panel updated.**  
  Debug & Diagnostics now shows:
  ```
  --- Privilege ---
  Backend: root (su) / Shizuku
  Root switch: on / off
  Shizuku status: READY / NOT_RUNNING / PERMISSION_DENIED / NOT_INSTALLED
  Binder alive: true / false
  Permission: true / false
  ```

### Previous versions

* **1.4.1** (2026-11-23) — XZ memory limit fixed (96 MiB), process-wide install engine (`BdsuEngine`), real-time progress everywhere, large images always allowed (64 GB guard), quiet ETag update check, single progress card, smaller APK (~1.97 MB), new adaptive icon. See [`RELEASE_NOTES.md`](RELEASE_NOTES.md) for full notes.

* **1.4.0 and earlier** — details in [`MODIFICATIONS.txt`](MODIFICATIONS.txt) and the [GitHub Releases](https://github.com/ayzlol/bdsu-adb-dsu/releases) page.

---

### Credits & Thanks

* **Shizuku** — huge thanks to the Shizuku project! bDSU uses Shizuku for shell access, with optional root as an alternative :3
* **unfayd** — a big thank you to unfayd for helping with code and testing (and being the best friend ever :d).

---

### Notes & License

bDSU is a hobby project. Full transparency: yes, I used AI to help build this, but I put a ton of effort into testing DSU setups, downloads, and features directly on my own device.

If you like this project, giving it a star ⭐ or sharing it would mean a lot! You are totally free to fork, modify, or customize the app (as long as it's not for malicious intent). If you do release modified versions or fixes, please credit us and link back to this repo :p

**License:** GPL-3.0-or-later — see [`LICENSE`](LICENSE).

---

### Disclaimer

* Installing DSU requires an **unlocked bootloader**.
* Even though DSU is safer than standard flashing, please proceed with caution. **I assume no responsibility for any potential issues or damages.**

Wishing you all the best and good luck installing DSUs! :dddddd
