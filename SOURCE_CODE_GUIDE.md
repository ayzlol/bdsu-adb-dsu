# bDSU Source Code Guide

This guide describes the current source tree and behavior of bDSU (bDSU / adb-dsu). The Android app is intentionally compact: most application logic, UI, download handling, integrity checks, and DSU installation code currently lives in [`MainActivity.kt`](app/src/main/java/com/bdsu/app/MainActivity.kt).

The project is licensed under GPL-3.0-or-later; see [`LICENSE`](LICENSE). Third-party components and their license/source references are listed in [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Project map

| Path / code area | Purpose |
|---|---|
| `app/src/main/java/com/bdsu/app/MainActivity.kt` | Main activity, Compose UI, ROM catalog, device information, Shizuku shell bridge, download monitoring, checksum verification, staging, and DSU launch. |
| `app/src/main/AndroidManifest.xml` | App permissions, Shizuku package visibility, launcher activity, and Shizuku provider declaration. |
| `app/src/main/res/` | App theme, strings, icons, and network security configuration. |
| `app/build.gradle.kts` | Android application ID, SDK levels, version, release signing configuration, and dependencies. |
| `build.gradle.kts`, `settings.gradle.kts` | Root Gradle plugin and project configuration. |
| `gradle/libs.versions.toml` | Version catalog for Gradle plugins and libraries. |
| `app/proguard-rules.pro` | Keep rules required for Shizuku under release shrinking/obfuscation. |
| `MODIFICATIONS.txt` | GPL-3.0 section 5(a) modification notice and detailed change log. |
| `USER_GUIDE.md` | End-user setup and usage guidance. |
| `BUILDING.md` | Build requirements and commands. |
| `ROM_SOURCES.md` | Notes about ROM catalog sources and release assets. |

## App flow and main types

### Device information

`DeviceProfile` and `detectDevice()` collect device model, Android API level, primary ABI, available data storage, Treble/A-B indicators, bootloader state, and whether a DSU image appears to be loaded. System properties are read from one cached `getprop` snapshot, and storage/property failures fall back to safe defaults instead of throwing. This information is displayed for the user and diagnostics; **the current UI does not filter catalog entries by device compatibility**. A listed image is not a guarantee that it will boot on a particular device.

The **Debug device** card renders each row through `DeviceInfoRow` (a decorative icon plus text): an info icon for the model, a lock / lock-open / warning icon for the bootloader state with `primary` or `error` tint, and `ic_android` for the GSI/stock state. The Root/Shizuku connection card uses the same pattern with `ic_check_circle_24` or `ic_warning_24`. The collapsible **Device Information** card lists status lines the same way: check-circle when a root or Shizuku shell is ready, warning icons with error tint for potential issues, and info icons for neutral notes.

### ROM catalog and selection

`RomOption` describes a catalog item: family, display/version label, Android version, architecture label, expected compressed byte size, release URL, SHA-256 digest, and minimum API metadata. `romCatalog` currently contains 31 entries grouped into 11 families in the UI, and `RomCatalogStore` can refresh the list from the deployed `website/catalog.json` (validated, ETag-cached). The UI shows the catalog unfiltered; the architecture and labels are informational and should not be treated as an automatic compatibility check.

Before a catalog download is queued, `isAllowedRomUrl()` restricts its URL to HTTPS GitHub release-download paths. When updating the catalog, maintainers should independently check that the upstream asset exists and that its URL, file size, digest, architecture, and release information all correspond to the same file. A digest must be a complete 64-character hexadecimal SHA-256 value.

### Download and verification

Catalog assets are downloaded with Android `DownloadManager` into app-specific external Downloads storage. The UI monitors progress, offers Wi-Fi-only behavior, and retries failed requests. Downloads are subject to a timeout.

After download completion, the app checks the expected file size and SHA-256 when the catalog entry contains a valid digest. Installation performs another size and SHA-256 check immediately before staging, so a changed or truncated file is rejected. During installation, the app also looks for publisher-hosted companion checksum files; when a matching checksum is found, it is checked against the already-computed digest. If no publisher checksum is available, the catalog SHA-256 remains the integrity reference. A catalog download without a valid SHA-256 is not installable.

The download monitor runs inside a guarded coroutine: DownloadManager/cursor failures are reported in the status panel instead of escaping as an app crash. Install phases are mirrored into a low-importance "DSU operations" notification channel; see [`MODIFICATIONS.txt`](MODIFICATIONS.txt) for the change log.

Local files are intentionally treated differently: the user selects and supplies them, so the app does not block local installation based on a catalog or publisher checksum. A possible catalog match is informational only, not a verification claim.

### Local ROM selection

The UI uses Android's document picker (`ActivityResultContracts.OpenDocument`). File names are checked with `isSupportedLocalRomName()`. Currently accepted suffixes are `.img`, `.img.xz`, and `.img.gz` (case-insensitive). The name is not a substitute for validating that the selected file is a usable GSI; users should only select images they trust.

The selected URI is retained with a persistable read permission when the document provider supports it. The local installation flow can copy an uncompressed `.img`, decompress `.img.xz` using Tukaani XZ, or decompress `.img.gz` in the generic staging path. Compressed payloads are staged in public Download (never `/data/local/tmp`, which `system_app` cannot read by sepolicy), verified with `gzip -t`, and made world-readable (`chmod 644`, plus a best-effort `chown system:system` under root) before launch. Catalog `.xz` images also have an optimized single-pass XZ-to-gzip route; if it cannot launch DSU, the general staging/launch pipeline is used.

### Privileged shell boundary: Shizuku or root

`Shell` selects a backend before privileged work. `ShizukuBackend` checks the Shizuku binder and permission state and invokes Shizuku's process implementation; `RootBackend` uses the standard `su -c` contract shared by Magisk, KernelSU and APatch. Root is optional and never probed at startup: it is tried only when the Settings switch is enabled or an install starts, and a missing, denied or timed-out probe falls back to Shizuku. Shizuku is preferred when it is already ready, so no root prompt appears mid-install on a working Shizuku setup. The app does not implement root exploits or bootloader privilege bypasses. The shell bridge merges stderr into stdout, reads output on a worker thread, limits captured output, destroys the process if its coroutine is cancelled, and kills a command that exceeds a 30-minute watchdog window so a stalled `gzip`/`am` child cannot hang the installation forever. On cancellation or timeout the watchdog is interrupted and `closeProcessStreams()` closes all three stdio pipes so the reader thread cannot stay blocked; `copyToFile()` and `Shell.Sink.finish()/abort()` close the pipes and join their drain thread with a 1-second cap. `BdsuWorkService.acquireWakeLock()` and `onDestroy()` are synchronized so a held wake lock is never overwritten.

The implementation resolves Shizuku's `newProcess(String[], String[], String)` method reflectively. The Shizuku keep rules in `app/proguard-rules.pro` are significant for minified release builds. The manifest's Shizuku API permission and provider declaration are also needed for binder delivery and permission requests.

### Staging and DSU launch

`installFromStream()` and `prepareImageFile()` stage the image in app-specific storage. Internal app storage is the default. If removable app-specific storage is available and the user enables SD staging, that location is used; when the shell cannot access the staged SD file, the flow can copy it to internal staging and retry. The code checks available space where possible, limits decompressed image size, caps XZ decoder memory, and uses buffered streaming rather than loading multi-gigabyte images into memory.

A 64 GB decompressed-size safety limit is always enforced. The same check is applied to the single-pass XZ-to-gzip path and to the generic streaming path; local `.img.gz` fast-path candidates are pre-screened with the gzip ISIZE trailer. This guard protects against corrupt or hostile streams; the system DSU service has its own limits.

The launch sequence prefers the documented DSU verification flow:

1. Prepare or gzip the image in the user-visible public `Download` directory.
2. Start the system `com.android.dynsystem.VerificationActivity` through Shizuku with the DSU install action and image-size/userdata extras.
3. If the documented route fails, try the legacy launch path using the staged image.

Staged files are retained for the installer and marked for cleanup on process exit rather than removed immediately after launching the system confirmation flow. The code also removes stale app-owned public gzip payloads before creating another one.

Persistent userdata is optional. The UI offers presets from 3 GB upward, limited by its free-space estimate and a 50 GB maximum. Choosing the temporary option does not request persistent userdata. Device, Android-version, storage, and vendor DSU behavior can still affect installation and boot success.

### UI and preferences

The interface is built with Jetpack Compose and Material 3. `BdsuTheme()` offers three colour styles stored in `ThemeStyle`: **Material You** (dynamic colours on Android 12+ when enabled, with a neutral gray-white paper fallback), **MIUIX** (HyperOS-style white/ink with HyperOS blue) and **Frosted** (translucent panels over a blurred wallpaper wash), each in light and dark variants. Settings include the version row and manual **Check for updates** action (`checkForUpdate(context, force = true)` + `publishUpdateInfo()`), the optional root switch, staged-image cleanup, Wi-Fi-only downloads, app style, phone colours and optional SD staging. Large images are always allowed; a 64 GB decompressed-size safety limit remains. User choices are stored in app `SharedPreferences`.

On Android 13+, `POST_NOTIFICATIONS` is requested contextually right before the first download or install, not at launch; the queued action runs whatever the answer. The Shizuku status is observed through binder/permission listeners and a 3-second safety poll. The UI also includes download/install progress, device diagnostics, and a license/disclaimer dialog. During DSU preparation, the `BdsuNotifier` object mirrors each phase into a single low-importance English notification on the `bdsu_dsu_progress` channel; notification failures never interrupt installation. The download monitor resets `downloadStarted` on every terminal path so the progress card cannot stay stuck.

## Maintenance notes

- Keep this guide aligned with `MainActivity.kt`; application behavior is not split into the older modules/functions described by previous guide revisions.
- Do not claim that every catalog item is compatible with every device. The catalog is currently displayed without device filtering.
- Verify upstream release assets, expected sizes, and SHA-256 values before changing catalog entries.
- Preserve the distinction between catalog-download integrity verification and user-selected local files.
- Test minified release builds when changing Shizuku reflection or ProGuard rules.
- DSU support and installer behavior vary across Android releases and vendor builds. Validate changes on suitable test devices; launching the installer does not guarantee a successful boot.
- Keep user-facing warnings clear: installing a GSI can affect device usability and requires a compatible device/setup.

## Related documentation

- [User guide](USER_GUIDE.md)
- [Build instructions](BUILDING.md)
- [ROM source notes](ROM_SOURCES.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)
- [Android Dynamic System Updates](https://source.android.com/docs/core/ota/dynamic-system-updates)
- [Shizuku API](https://github.com/RikkaApps/Shizuku-API)
- [Tukaani XZ for Java](https://tukaani.org/xz/java.html)
