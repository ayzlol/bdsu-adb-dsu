# ROM source notes

This document records how the current bDSU catalog is organized and what maintainers should verify when changing a catalog entry. ROM catalog data and the download allowlist are implemented in `romCatalog` and `isAllowedRomUrl()` in [`MainActivity.kt`](app/src/main/java/com/bdsu/app/MainActivity.kt).

## Current catalog sources

The current catalog contains 31 entries grouped into 11 families. The baked-in list ships with the APK; at runtime bDSU also refreshes it from the project site's `catalog.json` (see *Remote catalog* below). The release assets are hosted in these upstream GitHub repositories:

| Family | Upstream repository | Catalog entries |
|---|---|---|
| AOSP | [`ponces/treble_aosp`](https://github.com/ponces/treble_aosp) | Android 15 and 16 builds; vanilla and GApps variants. |
| DerpFest | [`KoysX/treble_DerpFest_GSI`](https://github.com/KoysX/treble_DerpFest_GSI), [`Doze-off/DerpFest_treble`](https://github.com/Doze-off/DerpFest_treble) | Android 14 (KoysX) and Android 16 (Doze-off) builds. |
| ArrowOS | [`naz664/ArrowOS_gsi`](https://github.com/naz664/ArrowOS_gsi) | Android 13 arm64 bgN/bvN builds, including Slim. |
| crDroid | [`naz664/crDroid_gsi`](https://github.com/naz664/crDroid_gsi), [`Doze-off/crdroid_gsi_treble`](https://github.com/Doze-off/crdroid_gsi_treble) | crDroid 10.13 Android 15 builds from naz664; crDroid 12.12 Android 16 Vanilla from Doze-off. |
| LineageOS | [`Doze-off/lineage_treble`](https://github.com/Doze-off/lineage_treble), [`eyzner/LineageOS-GSI`](https://github.com/eyzner/LineageOS-GSI) | LineageOS 23.2 Android 16 vanilla, microG, and GApps builds (Doze-off); LineageOS 24.0 Android 17 vanilla and GApps builds (eyzner). |
| PixelOS | [`Doze-off/PixelOS_GSI_treble`](https://github.com/Doze-off/PixelOS_GSI_treble) | PixelOS 16.2 Android 16 arm64-ab build. |
| VoltageOS | [`Doze-off/voltage_a16_treble`](https://github.com/Doze-off/voltage_a16_treble) | VoltageOS 5.11 Android 16 arm64-ab EXT4 build. |
| Clover | [`Doze-off/Clover_treble`](https://github.com/Doze-off/Clover_treble) | Clover 3.11 Android 16 arm64-ab Vanilla/GApps builds. |
| Evolution X | [`Doze-off/EvoX_treble`](https://github.com/Doze-off/EvoX_treble) | Evolution X 11.11 Android 16 arm64-ab Vanilla/GApps builds. |
| Halcyon | [`Doze-off/halcyon_treble`](https://github.com/Doze-off/halcyon_treble) | Halcyon 15.1 Android 15 arm64 bgN/bvN builds. |
| YAAP | [`Doze-off/YAAP_treble`](https://github.com/Doze-off/YAAP_treble) | YAAP Android 16 arm64-ab Vanilla/GApps builds. |

These are third-party projects; bDSU does not build or publish the ROM images. Upstream repositories and their release assets can change, disappear, or be replaced. Check the upstream release page and the exact asset before relying on an entry.

### Digest provenance

The following builds use the SHA-256 digest reported by the GitHub
Releases API for the exact uploaded asset (`assets[].digest`), which is the
digest of the bytes served by the release-download URL. The values are:

| Build | Bytes | SHA-256 |
|---|---|---|
| PixelOS 16.2 (2026-06-28) | 1,443,102,408 | `d159c206695722765de147ec59de10c1c2d130e218aa034fb40f4f6fd3727752` |
| VoltageOS 5.11 EXT4 (2026-07-11 hotfix) | 896,814,284 | `0cae08c3d51020cf556e369a8294f26b7f3fb99f66fd9f4982d738e7cfbd8efd` |
| crDroid 12.12 Vanilla (2026-09-22) | 974,151,100 | `b0797c0c93b7fbfbae4cec0e7440fd6f0527abbbc891cc57ac186445d5ef5871` |
| LineageOS 24.0 Vanilla, Android 17 (2026-11-04) | 1,103,247,616 | `74421e2d5e7b6a42d5a9d14af4336ee8e1a342de7e38884eac567ece69e4bcc2` |
| LineageOS 24.0 GApps, Android 17 (2026-11-04) | 1,443,798,796 | `79bf077ea55f083a78cfd182cc9148bb9a222a00f1cb6de96354974264f82bc3` |

Some Doze-off Android 16 releases include an upstream note that very old devices
may need an upstream `init` file to boot under DSU. bDSU does not install that
file automatically; users must follow the ROM maintainer's guidance. A valid
download URL and digest do not establish device compatibility.


## Remote catalog

`website/catalog.json` is generated from `romCatalog` and deployed with the site. At runtime bDSU fetches `https://ayzlol.github.io/bdsu-adb-dsu/catalog.json` with an `ETag`/`If-None-Match` cache, the same trust model as the existing update checker.

The client fails closed:

- At most 64 KB of body and 200 entries are accepted.
- `schema` must be `1`, and `min_app_version_code` must not exceed the running build.
- Each entry must have a non-empty `family`, `version`, `android`, and `arch`, a positive integer `size`, a 64-hex `sha256`, and a URL accepted by `isAllowedRomUrl()` (HTTPS, host `github.com`, path containing `/releases/download/`).
- Invalid entries are dropped individually; if the whole document is unusable the last good cached copy is used, and failing that the baked-in `romCatalog`.
- A remote catalog can therefore add or update vetted GitHub-hosted builds, but cannot introduce non-GitHub mirrors or unchecked digests.

## Catalog behavior

Each `RomOption` records the family, display/version string, Android version, architecture label, expected compressed asset size, direct release URL, SHA-256 value, and minimum API metadata. The current interface displays catalog entries without device compatibility filtering. Architecture labels are informational; they are not a device compatibility guarantee.

Before queuing a catalog download, the app accepts only HTTPS URLs whose host is `github.com` and whose path includes `/releases/download/`. Do not substitute arbitrary mirrors or non-release URLs without deliberately changing and reviewing this policy.

The app checks the downloaded asset's expected size and catalog SHA-256. It checks the digest again before installation. It also probes for publisher-hosted companion checksum files at install time; those checks are optional and the catalog digest remains the required integrity reference for catalog installs. A valid catalog digest is 64 hexadecimal characters.

The decompressed-image safety cap is 64 GB and is always enforced. This guard
protects against corrupt or hostile streams; the device's DSU service may still
reject large images, and compressed-image fast paths re-check the real
decompressed byte count. See [`MODIFICATIONS.txt`](MODIFICATIONS.txt) section 0.

## Updating an entry

For each new or changed ROM build:

1. Confirm the upstream project and exact release/tag.
2. Confirm that the direct asset URL resolves to the intended image and that the asset is a supported image format (currently catalog downloads use `.img.xz`).
3. Record the exact compressed byte size; do not use a rounded size from a release page.
4. Obtain the SHA-256 from a trustworthy source and independently verify it against the exact asset where possible. Do not reuse a digest from another variant or architecture. For GitHub release assets, the Releases API `assets[].digest` field is a suitable source because it describes the uploaded asset bytes.
5. Check the architecture/partition labels and Android version against the upstream build information.
6. Update the display label and relevant source documentation together.
7. Test a download and integrity verification before release. Confirm that the app rejects a deliberately mismatched test digest in a controlled development environment.

If a publisher provides a companion checksum file, the app may discover common names such as `<asset>.sha256`, `<asset>.md5`, `<asset>.sha256sum`, `sha256sums.txt`, `SHA256SUMS.txt`, `md5sums.txt`, or `checksums.txt`. The parser only accepts a matching filename and a 64-character SHA-256 or 32-character MD5 hash. A missing or unrecognized publisher checksum does not replace the catalog SHA-256 requirement.

## Compatibility and user safety

The ability to download an image only means that the URL is reachable. It does not establish that the image will install or boot on any specific device. Users should check the ROM maintainer's device/partition requirements and preserve a recovery path. See [`USER_GUIDE.md`](USER_GUIDE.md) for user-facing cautions and [`SOURCE_CODE_GUIDE.md`](SOURCE_CODE_GUIDE.md) for the download and installation pipeline.

## Related references

- [Android Generic System Image documentation](https://developer.android.com/topic/generic-system-image)
- [Android Dynamic System Updates](https://source.android.com/docs/core/ota/dynamic-system-updates)
- [bDSU source code](app/src/main/java/com/bdsu/app/MainActivity.kt)
