/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * bDSU - Android DSU sideloader
 * Copyright (C) 2025-2026 unfayd and ayzlol (the_pan)
 *
 * Modified: 2026-12-28 (bDSU 1.7.2)
 *   Theme-tinted status icons (DeviceInfoRow) in the device, connection and
 *   Device Information cards, manual Settings update check with gear dot,
 *   contextual Android 13+ notification permission, shell stream cleanup,
 *   synchronized wake lock, downloadStarted resets, dead debugDetails removal
 *   and R8 full-mode / WebP size trimming. See MODIFICATIONS.txt for the
 *   itemized GPL-3.0 section 5(a) notice.
 *
 * Modified: 2026-12-10 (bDSU 1.6.2)
 *   Remote ETag-cached ROM catalog, GSI-running detection/cleanup, Material You
 *   / MIUIX / Frosted theme presets, public-Download DSU payload staging (the
 *   1.6.1 sepolicy fix) and a white catalog Download button. See
 *   MODIFICATIONS.txt for the itemized GPL-3.0 section 5(a) notice.
 *
 * Modified: 2026-11-09 (bDSU 1.3.6)
 *   Added live fast-mode MB/s/ETA detail, partial-export cleanup, bDSU-tagged
 *   file names with name-based SHA-256 verification, and a public-Download DSU
 *   launch fallback. See MODIFICATIONS.txt.
 *
 * Modified: 2026-11-08 (bDSU 1.3.3)
 *   Added DSU progress notifications, a 64 GB decompressed-size safety limit,
 *   three new SHA-256 verified catalog builds, a cached getprop reader,
 *   shell command watchdogs and crash guards. The complete, itemized change
 *   notice required by GPL-3.0 section 5(a) is in MODIFICATIONS.txt.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

/**
 * =============================================================================
 * HOW THIS APP WORKS (developer tour — read top to bottom)
 * =============================================================================
 *
 * bDSU sideloads a GSI ("generic system image") into Android's DSU ("dynamic
 * system update") pipeline without touching the running system. The steps:
 *
 *  1) CATALOG        — [romCatalog]: 31 hand-vetted GSI builds with exact byte
 *                      sizes + SHA-256 digests, refreshed at runtime from the
 *                      pinned website catalog (validated, ETag-cached). Nothing
 *                      else is downloadable.
 *  2) DOWNLOAD       — Android DownloadManager does a background download into
 *                      app-private external storage (Wi-Fi-only by default).
 *                      On completion the file's size and SHA-256 are verified
 *                      fail-closed: bad files are deleted, never installed.
 *  3) CHECKSUMS      — two sources are trusted, in order:
 *                        a) the publisher's own checksum file next to the
 *                           release (`.sha256`, `md5sums.txt`, …) — fetched at
 *                           install time with a short timeout  ([fetchPublisherChecksum])
 *                      and b) the catalog's SHA-256 as fallback ([verifyDigest]).
 *                      Selected LOCAL files are user-owned and not blocked by
 *                      checksums unless their name carries a bDSU marker; those
 *                      are matched to the catalog and verified fail-closed
 *                      ([installLocalDsu]).
 *  4) STAGING        — the compressed image is decompressed (xz/gz, 1 MB
 *                      buffers, RAM-capped) into staging ([prepareImageFile]),
 *                      or repackaged straight into public Download as .img.gz
 *                      ([stageDownloadAsGz]) — the single-pass fast path.
 *                      A 64 GB decompressed-size safety limit is always enforced.
 *  5) DSU LAUNCH     — AOSP-documented flow first: gzip into the public
 *                      Download directory and fire the explicit
 *                      [com.android.dynsystem.VerificationActivity] intent with
 *                      KEY_SYSTEM_SIZE / KEY_USERDATA_SIZE
 *                      ([launchDsuDocumentedFlow]). If the OEM service rejects
 *                      that URI, a bare action intent on the raw .img is the
 *                      legacy fallback ([launchDsuFromStaging]).
 *                      Images are NEVER deleted from staging until reboot —
 *                      the DSU service streams them only after the user
 *                      confirms the system dialog ([deleteOnRebootStagedFile]).
 *                      Every step is mirrored into an English notification by
 *                      [BdsuNotifier] so the operation survives backgrounding.
 *  6) PRIVILEGE      — all shell work runs through Shizuku (binder delivered
 *                      via [rikka.shizuku.ShizukuProvider]; commands go through
 *                      [Shell.run] with merged stdout/stderr so pipes never
 *                      deadlock, plus a watchdog that kills stalled commands).
 *  7) UI             — Compose with a Material You dynamic palette on
 *                      Android 12+, falling back to the full-blue bDSU scheme.
 *
 * Quick file map (top → bottom):
 *   colors/constants → ROM catalog → device probing ([detectDevice]) →
 *   [Shell] singleton → [BdsuNotifier] → [MainActivity] (lifecycle + Shizuku
 *   listeners) → [BdsuTheme] → [DownloadScreen] (all UI + download monitor) →
 *   integrity helpers → install pipelines (steps 4-5) → misc utilities.
 * =============================================================================
 */

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.bdsu.app

import android.Manifest
import android.app.DownloadManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import rikka.shizuku.Shizuku
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.lang.reflect.Method
import kotlin.LazyThreadSafetyMode
import kotlin.coroutines.resume

private const val DOWNLOAD_TIMEOUT_MS = 4L * 60L * 60L * 1000L // 4 hours for slow connections
private const val DOWNLOAD_STALL_MS = 10L * 1000L // "no data" warning after 10 s
private const val SHIZUKU_POLL_INTERVAL_MS = 3000L
private const val SHELL_MAX_OUTPUT_BYTES = 4 * 1024 * 1024 // 4MB for better error visibility
private const val SHELL_COMMAND_TIMEOUT_MS = 30L * 60L * 1000L // 30 min watchdog for gzip/xz work
private const val DSU_CHANNEL_ID = "bdsu_dsu_progress"
private const val DSU_NOTIFICATION_ID = 4101
private const val SETTINGS_PREFS = "settings"
private const val PREF_ACTIVE_DOWNLOAD_ID = "active_download_id"
private const val PREF_ACTIVE_DOWNLOAD_URL = "active_download_url"
private const val PREF_CANCEL_REQUESTED = "cancel_requested"
private const val PREF_DOWNLOAD_TREE_URI = "download_tree_uri"
private const val PREF_DOWNLOAD_TREE_NAME = "download_tree_name"
private const val ACTION_CANCEL = "com.ayzlol.bdsu.action.CANCEL"
private const val UPDATE_API_URL = "https://api.github.com/repos/ayzlol/bdsu-adb-dsu/releases/latest"
private const val UPDATE_CHANNEL_ID = "bdsu_updates"
private const val UPDATE_NOTIFICATION_ID = 4102
private const val UPDATE_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
private const val PREF_UPDATE_ETAG = "update_etag"
private const val PREF_UPDATE_LATEST = "update_latest_version"
private const val PREF_UPDATE_CHECKED_AT = "update_checked_at"
private const val PREF_UPDATE_NOTIFIED = "update_notified_version"

private data class RomOption(
    val family: String,
    val version: String,
    val android: String,
    val architecture: String,
    val sizeBytes: Long,
    val url: String,
    val sha256: String,
    val minApi: Int = 29
) {
    // Fail closed: anything that is not a well formed 64 char hex digest
    // (TODO_ placeholders, empty strings, truncated values) must never be
    // treated as a usable checksum, otherwise verification compares against
    // garbage and rejects or — worse — silently accepts the wrong file.
    val hasSha256: Boolean = isValidSha256Hex(sha256)
}

private val romCatalog = listOf(
    RomOption("AOSP", "16.0 • 2025-06-25 • Vanilla", "Android 16", "arm64-ab", 882462536L, "https://github.com/ponces/treble_aosp/releases/download/v2025.06.25/aosp-arm64-ab-vanilla-16.0-20250625.img.xz", "f3abc15e85fb3d8050881c0710259f8e12baf8fd5cf05598e672073b7816c831"),
    RomOption("AOSP", "16.0 • 2025-06-25 • GApps", "Android 16", "arm64-ab", 1530400108L, "https://github.com/ponces/treble_aosp/releases/download/v2025.06.25/aosp-arm64-ab-gapps-16.0-20250625.img.xz", "dec9b30e5419548731bb3f796a1a62a0838b49801cf1060571fd7535d8ec0a40"),
    RomOption("AOSP", "15.0 • 2025-05-13 • Vanilla", "Android 15", "arm64-ab", 858600692L, "https://github.com/ponces/treble_aosp/releases/download/v2025.05.13/aosp-arm64-ab-vanilla-15.0-20250513.img.xz", "031db8beea9333843a0e1ff5e702d385e33d63d015091b4cc1a1260f4d2e8aaa"),
    RomOption("AOSP", "15.0 • 2025-05-13 • GApps", "Android 15", "arm64-ab", 1488840956L, "https://github.com/ponces/treble_aosp/releases/download/v2025.05.13/aosp-arm64-ab-gapps-15.0-20250513.img.xz", "a74775acbb9bc91d7f9ef13c4691865bcc37d9bf249c2538dbeec82a13657fa0"),
    // 1.6.0 additions — Android 17. No pure-AOSP Android 17 GSI is published yet
    // (ponces/treble_aosp is still 16.0), so these are the verified LineageOS
    // 24.0 pair: same repo, same tag, both sizes and SHA-256 values come from
    // GitHub's release-asset metadata rather than a re-hash.
    RomOption("LineageOS", "24.0 • 2026-11-04 • Vanilla", "Android 17", "arm64-ab", 1103247616L, "https://github.com/eyzner/LineageOS-GSI/releases/download/lineage-24.0-20261104/LINEAGEOS24-VANILLA-EROFS.img.xz", "74421e2d5e7b6a42d5a9d14af4336ee8e1a342de7e38884eac567ece69e4bcc2"),
    RomOption("LineageOS", "24.0 • 2026-11-04 • GApps", "Android 17", "arm64-ab", 1443798796L, "https://github.com/eyzner/LineageOS-GSI/releases/download/lineage-24.0-20261104/LINEAGEOS24-GAPPS-EROFS.img.xz", "79bf077ea55f083a78cfd182cc9148bb9a222a00f1cb6de96354974264f82bc3"),
    RomOption("DerpFest", "14.0 • 2024-02-12 • Full", "Android 14", "arm64-bgN", 1819159984L, "https://github.com/KoysX/treble_DerpFest_GSI/releases/download/v2024.02.12/DerpFest-arm64_bgN-14.0-unofficial-20240212.img.xz", "868a2dc0d7e7fb5ea1ebd1b11d7755a2d4af82c74fbfd1c9f92a12b3294963e8"),
    RomOption("DerpFest", "14.0 • 2024-02-12 • Mini", "Android 14", "arm64-bgN", 1625299652L, "https://github.com/KoysX/treble_DerpFest_GSI/releases/download/v2024.02.12/DerpFest-arm64_bgN-mini-14.0-unofficial-20240212.img.xz", "483bb325b01b5cd9ef0e43ef926754417d601fbffec9da6087792380dba6e0d8"),
    RomOption("DerpFest", "14.0 • 2024-02-12 • Pico", "Android 14", "arm64-bgN", 1472843916L, "https://github.com/KoysX/treble_DerpFest_GSI/releases/download/v2024.02.12/DerpFest-arm64_bgN-pico-14.0-unofficial-20240212.img.xz", "286734dd459adea5b0566bbbc6c14f95b30f17ae1023c913d1dddcd671c13595"),
    RomOption("ArrowOS", "13.1 • 2023-10-28 • bgN Slim", "Android 13", "arm64-bgN", 1061881772L, "https://github.com/naz664/ArrowOS_gsi/releases/download/v2023.10.28/ArrowOS-13.1-arm64_bgN-slim-Unofficial.img.xz", "b20e7cd77e414712d87c82c6bb60ff580c1ee79f83e480a264279a9d2c498560"),
    RomOption("ArrowOS", "13.1 • 2023-10-28 • bgN", "Android 13", "arm64-bgN", 1273314792L, "https://github.com/naz664/ArrowOS_gsi/releases/download/v2023.10.28/ArrowOS-13.1-arm64_bgN-Unofficial.img.xz", "477f3232eb35f8c6b3b7cd1b742ec5ad5c2d0acd8105b306c7d25381cedf5df3"),
    RomOption("ArrowOS", "13.1 • 2023-10-28 • bvN", "Android 13", "arm64-bvN", 890913348L, "https://github.com/naz664/ArrowOS_gsi/releases/download/v2023.10.28/ArrowOS-13.1-arm64_bvN-Unofficial.img.xz", "6d76156679f88b92817d71c371061f1232671d4ade0027a9bf51206345fe82cd"),
    RomOption("crDroid", "10.13 • 2025-03-08 • bgN Slim", "Android 15", "arm64-bgN", 1194893352L, "https://github.com/naz664/crDroid_gsi/releases/download/v2025.03.08/crDroid-10.13-arm64_bgN-slim-Unofficial.img.xz", "0a403c4de120adbb15e7219f7c2acc59337e6d7fc995eaf4ace7e9267e25a0dc"),
    RomOption("crDroid", "10.13 • 2025-03-08 • bgN", "Android 15", "arm64-bgN", 1216015448L, "https://github.com/naz664/crDroid_gsi/releases/download/v2025.03.08/crDroid-10.13-arm64_bgN-Unofficial.img.xz", "66d8ab9a2120889c71ea0b85d31939ad9fc35afe5ce46f10641cb2479aa954a7"),
    RomOption("crDroid", "10.13 • 2025-03-08 • bvN", "Android 15", "arm64-bvN", 979735120L, "https://github.com/naz664/crDroid_gsi/releases/download/v2025.03.08/crDroid-10.13-arm64_bvN-Unofficial.img.xz", "fe9681c711119472df778c1563fb72f97dba4821ad8e6aa21c434c29f7931979"),
    RomOption("LineageOS", "23.2 • 2026-06-03 • Vanilla", "Android 16", "arm64-ab", 854786220L, "https://github.com/Doze-off/lineage_treble/releases/download/2026-06-03/LineageOS-23.2_GSI_treble_arm64-ab-VANILLA-20260603.img.xz", "87e0cb60d47d389f9995981581ba1285988e28ecf26f49e606044c1eeef8e89b"),
    RomOption("LineageOS", "23.2 • 2026-06-03 • microG", "Android 16", "arm64-ab", 932737388L, "https://github.com/Doze-off/lineage_treble/releases/download/2026-06-03/LineageOS-23.2_GSI_treble_arm64-ab-MICROG-20260603.img.xz", "56b84d5f68219d63615ce7abffcf7ca86d99aa44f9e2e270a0ad67010f4f5c91"),
    RomOption("LineageOS", "23.2 • 2026-06-03 • GApps", "Android 16", "arm64-ab", 1092196308L, "https://github.com/Doze-off/lineage_treble/releases/download/2026-06-03/LineageOS-23.2_GSI_treble_arm64-ab-GAPPS-20260603.img.xz", "14c263ef67228060046fcb08b0277775b99a93dfb7755f5621a33363a0d3f394"),
    // 1.3.3 additions — all three digests are the SHA-256 values published by
    // GitHub's release-asset digest field, so they describe the exact uploaded
    // bytes rather than a re-hash of an intermediate/renamed artifact.
    RomOption("PixelOS", "16.2 • 2026-06-28 • Official", "Android 16", "arm64-ab", 1443102408L, "https://github.com/Doze-off/PixelOS_GSI_treble/releases/download/2026-06-28/PixelOS-16.2-GSI_treble_arm64-ab-20260628.img.xz", "d159c206695722765de147ec59de10c1c2d130e218aa034fb40f4f6fd3727752"),
    RomOption("VoltageOS", "5.11 • 2026-07-11 • EXT4", "Android 16", "arm64-ab", 896814284L, "https://github.com/Doze-off/voltage_a16_treble/releases/download/2026-07-11-hotfix/Voltage-5.11-GSI_treble_arm64-ab-EXT4-20260711-hotfix.img.xz", "0cae08c3d51020cf556e369a8294f26b7f3fb99f66fd9f4982d738e7cfbd8efd"),
    RomOption("crDroid", "12.12 • 2026-09-22 • Vanilla", "Android 16", "arm64-ab", 974151100L, "https://github.com/Doze-off/crdroid_gsi_treble/releases/download/2026-09-22/crDroid-12.12-GSI_treble_arm64-ab-VANILLA-20260922.img.xz", "b0797c0c93b7fbfbae4cec0e7440fd6f0527abbbc891cc57ac186445d5ef5871"),
    // 1.3.7 additions — five new families (Clover, Evolution X, Halcyon, YAAP)
    // plus fresh Android 16 DerpFest builds. Every sha256 below is the digest
    // GitHub publishes on the release asset row, and every size was read from
    // the asset's Content-Length, so the checksum matches the exact bytes.
    RomOption("Clover", "3.11 • 2026-06-11 • Vanilla", "Android 16", "arm64-ab", 894357204L, "https://github.com/Doze-off/Clover_treble/releases/download/2026-06-11/Clover-3.11-GSI_treble_arm64-ab-VANILLA-20260611.img.xz", "70222a3f0641e4c3ba781c7cc121ae637f7fa978e179540658ce5ba6fb7b4ae3"),
    RomOption("Clover", "3.11 • 2026-06-11 • GApps", "Android 16", "arm64-ab", 1433604712L, "https://github.com/Doze-off/Clover_treble/releases/download/2026-06-11/Clover-3.11-GSI_treble_arm64-ab-GAPPS-20260611.img.xz", "eb830f314ef55d2a2d029847765a964c86c79f9a354538549efb14b0b1ef858b"),
    RomOption("Evolution X", "11.11 • 2026-09-20 • Vanilla", "Android 16", "arm64-ab", 1160507536L, "https://github.com/Doze-off/EvoX_treble/releases/download/2026-09-20/EvoX-11.11-GSI_treble_arm64-ab-VANILLA-20260920.img.xz", "f3f8bc5a3863ebb40aafff4adcd242df1f30627eded88cb9d1688affd8353705"),
    RomOption("Evolution X", "11.11 • 2026-09-20 • GApps", "Android 16", "arm64-ab", 1537972692L, "https://github.com/Doze-off/EvoX_treble/releases/download/2026-09-20/EvoX-11.11-GSI_treble_arm64-ab-GAPPS-20260920.img.xz", "a538369f62d3f7779a7c9b1cc503f9dc776b50ef114d8e77a87afd96088e70a3"),
    RomOption("Halcyon", "15.1 • 2025-06-08 • bgN", "Android 15", "arm64-bgN", 971344876L, "https://github.com/Doze-off/halcyon_treble/releases/download/2025-06-08/Halcyon-15.1_treble_arm64_bgN-ab.img.xz", "6887d0f7b803c6b70592d10b2317b189be68a7d4832526864e4d3ef89f6f884b"),
    RomOption("Halcyon", "15.1 • 2025-06-08 • bvN", "Android 15", "arm64-bvN", 744864148L, "https://github.com/Doze-off/halcyon_treble/releases/download/2025-06-08/Halcyon-15.1_treble_arm64_bvN-ab.img.xz", "f110e21737aba1309a10c33d8507ae56ab8ab316f4026f77858f334fb00ec58b"),
    RomOption("YAAP", "16.2 • 2026-05-17 • Vanilla", "Android 16", "arm64-ab", 927730996L, "https://github.com/Doze-off/YAAP_treble/releases/download/2026-05-17/YAAP-16.2_GSI_treble_arm64-ab_VANILLA-20260517.img.xz", "f2663acbf437d44bf74148b6d671a3d5056df275cd6dd02dc213845762bf6e51"),
    RomOption("YAAP", "16.2 • 2026-05-17 • GApps", "Android 16", "arm64-ab", 1128428924L, "https://github.com/Doze-off/YAAP_treble/releases/download/2026-05-17/YAAP-16.2_GSI_treble_arm64-ab_GAPPS-20260517.img.xz", "5604ce6dfbee8f8c3548ff8cf2e20b7754de3f153965e6bf9ea772474da1abc8"),
    RomOption("DerpFest", "16.2 • 2026-07-19 • GApps", "Android 16", "arm64-ab", 1703385244L, "https://github.com/Doze-off/Derpfest_treble/releases/download/2026-07-19/Derpfest-16.2-GSI_treble_arm64-ab-GAPPS-Official-20260719.img.xz", "fa3fa6b463a2caeec319d30dacab052e00270e16aafb1ec6edd1906eaaf79ce0"),
    RomOption("DerpFest", "16.2 • 2026-07-19 • GApps EROFS", "Android 16", "arm64-ab", 2027535448L, "https://github.com/Doze-off/Derpfest_treble/releases/download/2026-07-19/Derpfest-16.2-GSI_treble_arm64-ab-GAPPS-EROFS-Official-20260719.img.xz", "3d92c4fcfcbec6299560027948019b45b4b0fb504f6a24281b9b8f5d857331e5"),
).sortedWith(compareBy<RomOption> { it.family }.thenByDescending { it.version })

// ── Remote ROM catalog ───────────────────────────────────────────────────────
// The list above is the offline fallback. At runtime bDSU tries the pinned
// catalog on the project site first (same trust model as the update checker),
// validates every entry, and keeps the last good copy, so new GSIs appear
// without an APK update.
private const val CATALOG_URL = "https://ayzlol.github.io/bdsu-adb-dsu/catalog.json"
private const val PREF_CATALOG_ETAG = "catalog_etag"
private const val PREF_CATALOG_JSON = "catalog_json"
private const val PREF_CATALOG_CHECKED_AT = "catalog_checked_at"
private const val PREF_LAST_GSI_NAME = "last_gsi_name"
private const val PREF_LAST_GSI_AT = "last_gsi_at"
private const val PREF_THEME_STYLE = "theme_style"
private const val CATALOG_MAX_BYTES = 64 * 1024
private const val CATALOG_MAX_ENTRIES = 200

private fun catalogPrefs(context: Context) =
    context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)

/** Colour/style presets. They only change the Material colour scheme (and, for
 *  Frosted, a translucent backdrop); the layout and menus stay identical. */
private enum class ThemeStyle(val prefValue: String, val label: String) {
    MATERIAL_YOU("material_you", "Material You"),
    MIUIX("miuix", "MIUIX"),
    FROSTED("frosted", "Frosted");

    companion object {
        fun fromPref(value: String?): ThemeStyle =
            values().firstOrNull { it.prefValue == value } ?: MATERIAL_YOU
    }
}

/** Parse and validate a catalog document. Returns null when the document is not
 *  a v1 catalog; an individual invalid entry is dropped, never trusted. */
private fun parseCatalogDocument(raw: String): List<RomOption>? = runCatching {
    val root = org.json.JSONObject(raw)
    if (root.optInt("schema", 0) != 1) return@runCatching null
    val array = root.optJSONArray("roms") ?: return@runCatching null
    val out = ArrayList<RomOption>()
    val limit = minOf(array.length(), CATALOG_MAX_ENTRIES)
    for (i in 0 until limit) {
        val item = array.optJSONObject(i) ?: continue
        val family = item.optString("family").trim()
        val version = item.optString("version").trim()
        val android = item.optString("android").trim()
        val arch = item.optString("arch").trim()
        val size = item.optLong("size", 0L)
        val url = item.optString("url").trim()
        val sha = item.optString("sha256").trim().lowercase(Locale.US)
        if (family.isEmpty() || version.isEmpty() || android.isEmpty() || arch.isEmpty()) continue
        // Fail closed: the updater is data-only, so every entry must look exactly
        // like a GitHub release download with a real 64-hex digest.
        if (size <= 0L || !isAllowedRomUrl(url) || !isValidSha256Hex(sha)) continue
        out.add(RomOption(family, version, android, arch, size, url, sha))
    }
    out
}.getOrNull()

private fun readLimitedBytes(input: java.io.InputStream, max: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (true) {
        val read = input.read(buf)
        if (read < 0) break
        total += read
        if (total > max) return null
        out.write(buf, 0, read)
    }
    return out.toByteArray()
}

private object RomCatalogStore {
    /** Last good remote catalog, or the baked-in list when none was ever fetched. */
    fun load(context: Context): List<RomOption> =
        catalogPrefs(context).getString(PREF_CATALOG_JSON, null)
            ?.let { parseCatalogDocument(it) }
            ?.takeIf { it.isNotEmpty() }
            ?: romCatalog

    fun isRemote(context: Context): Boolean =
        catalogPrefs(context).getString(PREF_CATALOG_JSON, null) != null

    /** Conditional GET with ETag caching, mirroring the update checker. Any
     *  failure keeps the previous catalog so the app never loses its list. */
    suspend fun refresh(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val prefs = catalogPrefs(context)
        val conn = try {
            (java.net.URL(CATALOG_URL).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "bDSU")
                prefs.getString(PREF_CATALOG_ETAG, null)?.let { setRequestProperty("If-None-Match", it) }
            }
        } catch (e: Exception) {
            return@withContext false to (e.message ?: "network error")
        }
        try {
            when (val code = conn.responseCode) {
                java.net.HttpURLConnection.HTTP_NOT_MODIFIED -> true to "up to date"
                java.net.HttpURLConnection.HTTP_OK -> {
                    val bytes = conn.inputStream.use { readLimitedBytes(it, CATALOG_MAX_BYTES) }
                        ?: return@withContext false to "catalog is too large"
                    val text = String(bytes, Charsets.UTF_8)
                    val parsed = parseCatalogDocument(text)
                    if (parsed.isNullOrEmpty()) return@withContext false to "catalog could not be parsed"
                    prefs.edit()
                        .putString(PREF_CATALOG_JSON, text)
                        .putLong(PREF_CATALOG_CHECKED_AT, System.currentTimeMillis())
                        .apply()
                    conn.getHeaderField("ETag")?.let { prefs.edit().putString(PREF_CATALOG_ETAG, it).apply() }
                    true to "${parsed.size} ROMs"
                }
                else -> false to "HTTP $code"
            }
        } catch (e: Exception) {
            false to (e.message ?: "network error")
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}

// ── "You're running a GSI" ──────────────────────────────────────────────────
/** True while the device is booted into a Dynamic System Update. */
private fun isGsiRunning(): Boolean =
    readSystemProperty("ro.gsid.image_running")?.equals("true", ignoreCase = true) == true

private fun lastGsiName(context: Context): String? =
    catalogPrefs(context).getString(PREF_LAST_GSI_NAME, null)?.takeIf { it.isNotBlank() }

/** After a DSU boot the staged payloads are dead weight: the running system has
 *  its own copy. Delete app-staged images and leftover gzip packages older than
 *  6 hours. Skip cleanup if an install is in progress so we don't delete a live
 *  payload the installer is still reading. */
private suspend fun cleanupAfterGsiBoot(context: Context) = withContext(Dispatchers.IO) {
    // Guard against an in-progress install that might still be staging its payload.
    if (BdsuEngine.state.value.running) return@withContext
    // App-specific staged .img files (internal + SD card), keep anything ≤ 6 h old.
    runCatching {
        stagedImageFiles(context, 6L * 60L * 60L * 1000L).forEach { file ->
            runCatching { if (file.delete()) Log.i("bDSU", "Removed staged image after GSI boot: ${file.name}") }
        }
    }
    // Public Downloads dsu-stage-* files, keep anything ≤ 6 h old.
    runCatching {
        val cutoff = System.currentTimeMillis() - 6L * 60L * 60L * 1000L
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            .listFiles()
            ?.filter { it.isFile && it.name.startsWith("dsu-stage-") && it.lastModified() < cutoff }
            ?.forEach { runCatching { it.delete() } }
    }
    // /data/local/tmp dsu-stage-*.img.gz, keep anything ≤ 6 h old. Runs under
    // whichever backend is ready (root or Shizuku); never probes at startup.
    if (Shell.ready()) {
        runCatching { Shell.run("find /data/local/tmp -maxdepth 1 -name 'dsu-stage-*.img.gz' -mmin +360 -delete 2>/dev/null || true") }
    }
}

private data class DeviceProfile(
    val model: String,
    val android: Int,
    val abi: String,
    val treble: Boolean,
    val ab: Boolean,
    val freeGb: Float,
    val flashLocked: Boolean?,
    val verifiedBootState: String,
    val bootloaderLabel: String,
    val dsuLoaded: Boolean
)

/** Build-only profile for the first frame. No `getprop` process, no disk probe. */
private fun defaultDeviceProfile() = DeviceProfile(
    model = "${Build.BRAND} ${Build.MODEL}",
    android = Build.VERSION.SDK_INT,
    abi = Build.SUPPORTED_ABIS.firstOrNull()?.lowercase(Locale.US) ?: "unknown",
    treble = false,
    ab = false,
    freeGb = 0f,
    flashLocked = null,
    verifiedBootState = "",
    bootloaderLabel = "Checking…",
    dsuLoaded = false
)

private fun detectDevice(): DeviceProfile {
    // One crash in this probe used to take the whole screen down before the
    // first frame; every reading now degrades to a safe default independently.
    val free = runCatching { StatFs(Environment.getDataDirectory().path).availableBytes / 1073741824f }.getOrDefault(0f)
    val abi = Build.SUPPORTED_ABIS.firstOrNull()?.lowercase(Locale.US) ?: "unknown"
    val treble = readSystemProperty("ro.treble.enabled") == "true" || (Build.VERSION.SDK_INT >= 26 && (File("/vendor").exists() || File("/system/vendor").exists()))
    val ab = readSystemProperty("ro.build.ab_update") == "true" || !readSystemProperty("ro.boot.slot_suffix").isNullOrBlank()

    // Bootloader lock state: flash.locked is the canonical field; verifiedbootstate
    // is present too on most devices (green=locked, orange=unlocked).
    val flashLocked = readSystemProperty("ro.boot.flash.locked")?.lowercase(Locale.US)?.trim().let { value ->
        when (value) {
            "1", "true", "on", "yes" -> true
            "0", "false", "off", "no" -> false
            else -> null
        }
    }
    val verifiedBootState = readSystemProperty("ro.boot.verifiedbootstate")?.lowercase(Locale.US)?.trim() ?: ""
    val bootloaderLabel = when {
        verifiedBootState == "orange" || verifiedBootState == "yellow" -> "Unlocked"
        verifiedBootState == "green" && flashLocked == true -> "Locked"
        verifiedBootState == "red" -> "Broken (rollback triggered)"
        flashLocked == true -> "Locked"
        flashLocked == false -> "Unlocked"
        Build.TYPE.equals("userdebug", ignoreCase = true) -> "userdebug (no lock)"
        else -> "Unknown"
    }
    val dsuLoaded = readSystemProperty("ro.dsuloaded") == "true"
    return DeviceProfile("${Build.BRAND} ${Build.MODEL}", Build.VERSION.SDK_INT, abi, treble, ab, free, flashLocked, verifiedBootState, bootloaderLabel, dsuLoaded)
}

/**
 * Cached snapshot of `getprop`. The previous implementation started one
 * `getprop <key>` process per property — six process spawns on the main
 * thread during the first composition. A single `getprop` call is faster,
 * allocates less and cannot throw into the UI.
 */
private val systemProperties: Map<String, String> by lazy(LazyThreadSafetyMode.NONE) {
    runCatching {
        val process = ProcessBuilder("getprop").redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        runCatching { process.waitFor() }
        val props = HashMap<String, String>(256)
        text.lineSequence().forEach { line ->
            val keyEnd = line.indexOf("]: [")
            if (!line.startsWith("[") || keyEnd <= 1) return@forEach
            val valueEnd = line.lastIndexOf(']')
            if (valueEnd > keyEnd + 3) props[line.substring(1, keyEnd)] = line.substring(keyEnd + 4, valueEnd)
        }
        props
    }.getOrDefault(emptyMap())
}

private fun readSystemProperty(name: String): String? = systemProperties[name]?.takeIf { it.isNotBlank() }

private enum class ShizukuStatus { NOT_INSTALLED, NOT_RUNNING, PERMISSION_DENIED, READY }

/** Which privileged identity the shell scripts run as. Root is purely optional:
 *  when it is unavailable the app keeps behaving exactly like the Shizuku-only
 *  releases, with no extra prompt and no changed error path. */
private enum class ShellMode { SHIZUKU, ROOT }

private object Shell {
    private const val MAX_OUTPUT_BYTES = SHELL_MAX_OUTPUT_BYTES
    const val PREF_USE_ROOT = "use_root"
    // A `su` dialog may sit on screen; 3 s is long enough for a healthy manager
    // and short enough that a missing/denied root never stalls an install.
    private const val ROOT_PROBE_TIMEOUT_MS = 3000L

    // Shizuku 13.1.5 exposes no public shell entry point: newProcess(String[],
    // String[], String) is private and there is no getShellProvider() at all
    // (resolving that name threw NoSuchMethodException on every call). Resolve
    // the real method once and keep it; proguard-rules.pro keeps rikka.shizuku.**
    // so R8 cannot strip or rename it.
    private val newProcessMethod: Method by lazy(LazyThreadSafetyMode.NONE) {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
    }

    /** Starts one `sh -c <script>` as the privileged identity. The script already
     *  begins with `exec 2>&1;` so callers never have to merge stderr twice. */
    private interface Backend {
        fun start(script: String): Process
    }

    private object ShizukuBackend : Backend {
        override fun start(script: String): Process =
            newProcessMethod.invoke(null, arrayOf("sh", "-c", script), null, null) as Process
    }

    /** Generic `su -c` contract, which Magisk, KernelSU and APatch all expose.
     *  Deliberately no manager-specific flags (e.g. --mount-master): bDSU only
     *  needs a uid-0 shell, not a modified mount namespace. */
    private object RootBackend : Backend {
        override fun start(script: String): Process =
            ProcessBuilder("su", "-c", script).start()
    }

    // Null until a probe has run. Until the user enables root (or starts an
    // install with the switch on) the app never invokes `su`, so nobody gets a
    // surprise root dialog just from opening bDSU.
    @Volatile private var mode: ShellMode? = null
    // One probe per process: nested install calls then never re-prompt. The
    // Settings switch can always trigger a fresh probe by turning root back on.
    @Volatile private var probed = false

    fun isRootActive(): Boolean = mode == ShellMode.ROOT

    fun activeMode(): ShellMode? = mode

    fun setMode(newMode: ShellMode) { mode = newMode }

    /** Switch to the other backend for one retry when it is actually usable.
     *  Root -> Shizuku only needs a live binder; Shizuku -> Root only probes
     *  when the user already enabled root, so no surprise dialog appears for
     *  someone who never opted in. Returns the original mode on success so the
     *  caller can restore it, or null if no switch happened. */
    suspend fun switchBackendForRetry(context: Context): ShellMode? {
        val current = mode ?: return null
        val other = if (current == ShellMode.ROOT) ShellMode.SHIZUKU else ShellMode.ROOT
        val usable = when (other) {
            ShellMode.SHIZUKU -> status(context) == ShizukuStatus.READY
            ShellMode.ROOT -> rootEnabled(context) && probeRoot()
        }
        if (!usable) return null
        Log.w("bDSU", "Retrying privileged command with ${other.name.lowercase(Locale.US)}")
        mode = other
        return current // original mode; caller restores if retry fails
    }

    private fun backend(): Backend = if (mode == ShellMode.ROOT) RootBackend else ShizukuBackend

    fun rootEnabled(context: Context): Boolean =
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_USE_ROOT, true)

    /** Probe the generic `su` contract off the main thread. Returns true only for
     *  a real uid-0 shell that exits cleanly. */
    suspend fun probeRoot(timeoutMs: Long = ROOT_PROBE_TIMEOUT_MS): Boolean = withContext(Dispatchers.IO) {
        probed = true
        val process = try {
            ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start()
        } catch (e: Exception) {
            Log.w("bDSU", "Root probe could not start su", e)
            return@withContext false
        }
        val watchdog = Thread {
            try {
                Thread.sleep(timeoutMs)
                if (process.isAlive) process.destroyForcibly()
            } catch (_: InterruptedException) { /* finished already */ }
        }.apply { isDaemon = true; start() }
        try {
            val output = readStreamLimited(process.inputStream, "su")
            val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@withContext false
            }
            output.contains("uid=0") && process.exitValue() == 0
        } catch (e: Exception) {
            Log.w("bDSU", "Root probe failed", e)
            false
        } finally {
            watchdog.interrupt()
        }
    }

    /** Pick the backend for an install attempt, then report whether either route
     *  is usable. Called only from install/settings actions (never startup).
     *  Shizuku wins without probing when it is already ready, so a device with a
     *  working Shizuku setup never gets a surprise root dialog mid-install. Root
     *  is probed only when Shizuku is unavailable (or already chosen). */
    suspend fun ensureReady(context: Context): Boolean {
        if (mode == ShellMode.ROOT) return true
        val shizukuReady = status(context) == ShizukuStatus.READY
        if (rootEnabled(context) && !shizukuReady) {
            if (!probed && probeRoot()) {
                setMode(ShellMode.ROOT)
                return true
            }
            // A failed (or already answered) probe leaves Shizuku in charge.
            if (mode == null) setMode(ShellMode.SHIZUKU)
        } else if (mode == null) {
            setMode(ShellMode.SHIZUKU)
        }
        return shizukuReady || status(context) == ShizukuStatus.READY
    }

    fun status(context: Context? = null): ShizukuStatus = try {
        when {
            !Shizuku.pingBinder() ->
                if (context != null && !isShizukuInstalled(context)) ShizukuStatus.NOT_INSTALLED
                else ShizukuStatus.NOT_RUNNING
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> ShizukuStatus.PERMISSION_DENIED
            else -> ShizukuStatus.READY
        }
    } catch (_: Exception) { ShizukuStatus.NOT_RUNNING }

    /** True when the chosen backend can run now: an active root shell, or a
     *  Shizuku binder with permission granted. */
    fun ready(): Boolean = mode == ShellMode.ROOT || status() == ShizukuStatus.READY

    private fun isShizukuInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    }.getOrDefault(false)

    private fun readStreamLimited(stream: java.io.InputStream, label: String): String {
        val reader = java.io.BufferedReader(java.io.InputStreamReader(stream, Charsets.UTF_8), 32 * 1024)
        val sb = StringBuilder(8192)
        var totalBytes = 0
        val buf = CharArray(8192)
        try {
            while (true) {
                val read = reader.read(buf)
                if (read == -1) break
                totalBytes += read
                if (totalBytes > MAX_OUTPUT_BYTES) {
                    val limit = if (MAX_OUTPUT_BYTES >= 1024 * 1024) "${MAX_OUTPUT_BYTES / (1024 * 1024)} MB" else "${MAX_OUTPUT_BYTES / 1024} KB"
                    sb.append("\n[$label truncated: output exceeded $limit]")
                    break
                }
                sb.append(buf, 0, read)
            }
        } finally {
            runCatching { reader.close() }
        }
        return sb.toString()
    }

    /**
     * Run a full shell script through Shizuku. Intended for am/gzip/rm style
     * commands that route DSU install — not a generic exec helper.
     */
    suspend fun run(command: String): String = suspendCancellableCoroutine { cont ->
        // Merge stderr into stdout inside the child: `readStreamLimited` drains
        // stdout first, which can deadlock if stderr fills the ~64 KB pipe buffer.
        val script = "exec 2>&1; $command"
        val process = try {
            backend().start(script)
        } catch (e: Exception) {
            if (cont.isActive) cont.resume("[error] ${e.message ?: e}")
            return@suspendCancellableCoroutine
        }
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        // A stalled `gzip`/`am` child used to keep the coroutine alive forever.
        // Kill it after the watchdog window so the UI can report a failure
        // instead of hanging in "Preparing DSU...".
        val watchdog = Thread {
            try {
                Thread.sleep(SHELL_COMMAND_TIMEOUT_MS)
                if (process.isAlive) {
                    timedOut.set(true)
                    Log.w("bDSU", "Shell command timed out; killing child process")
                    process.destroyForcibly()
                }
            } catch (_: InterruptedException) {
                // Normal completion or cancellation — nothing to do.
            }
        }.apply { isDaemon = true; start() }
        cont.invokeOnCancellation {
            // Stop the watchdog right away and close every pipe so the reader
            // thread below can never stay blocked on a dead child.
            watchdog.interrupt()
            runCatching { process.destroyForcibly() }
            closeProcessStreams(process)
        }
        Thread {
            try {
                val output = readStreamLimited(process.inputStream, "output")
                val code = process.waitFor()
                val prefix = if (timedOut.get()) "[timeout]" else "[exit=$code]"
                if (cont.isActive) cont.resume("$prefix ${output.trim()}")
            } catch (e: Exception) {
                if (cont.isActive) cont.resume("[error] ${e.message ?: e}")
            } finally {
                watchdog.interrupt()
                closeProcessStreams(process)
            }
        }.apply { isDaemon = true; start() }
    }

    /** Closes all three stdio pipes quietly; safe to call from any thread and
     *  more than once. Unblocks reader/drain threads stuck on a killed child. */
    internal fun closeProcessStreams(process: Process) {
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching { process.outputStream.close() }
    }

    /**
     * Stream [input] into [destPath] through a Shizuku shell (`cat > dest`).
     *
     * Scoped storage (targetSdk 34) forbids the app from writing public Download
     * directly, which is why the old "fast" paths always threw EACCES and fell
     * back to a full decompress+recompress. The root/Shizuku shell can write
     * public Download, and the DSU app (uid 1000) can read that FUSE mount —
     * unlike /data/local/tmp, which sepolicy forbids system_app from reading.
     * This is a single pass with a 1 MB buffer, so a 1–2 GB gzip copy never
     * touches the app heap in one piece.
     */
    suspend fun copyToFile(
        input: java.io.InputStream,
        destPath: String,
        onProgress: (Long) -> Unit
    ): Boolean {
        val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
        val process = try {
            backend().start("exec 2>&1; cat > ${quote(destPath)} && chmod 644 ${quote(destPath)}")
        } catch (e: Exception) {
            Log.e("bDSU", "Could not start shell copy", e)
            return false
        }
        val drain = Thread {
            runCatching {
                val buf = ByteArray(8192)
                while (process.inputStream.read(buf) >= 0) { /* drain stdout/stderr */ }
            }
        }.apply { isDaemon = true; start() }
        return try {
            process.outputStream.use { out ->
                val buffer = ByteArray(1024 * 1024)
                var total = 0L
                var lastReported = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        out.write(buffer, 0, read)
                        total += read
                        if (total - lastReported >= 16L * 1024 * 1024) {
                            lastReported = total
                            onProgress(total)
                        }
                    }
                }
                onProgress(total)
            }
            // `cat` finishes as soon as stdin hits EOF, so this wait is short.
            // It is still bounded: a wedged shell child must never keep the
            // engine (and its foreground service) alive forever.
            val finished = process.waitFor(2, java.util.concurrent.TimeUnit.MINUTES)
            val code = if (finished) process.exitValue() else -1
            if (!finished) runCatching { process.destroyForcibly() }
            if (code != 0) {
                Log.w("bDSU", "Shell copy exited $code")
                withContext(NonCancellable) { runCatching { run("rm -f ${quote(destPath)}") } }
            }
            code == 0
        } catch (e: CancellationException) {
            runCatching { process.destroyForcibly() }
            withContext(NonCancellable) { runCatching { run("rm -f ${quote(destPath)}") } }
            throw e
        } catch (e: Exception) {
            runCatching { process.destroyForcibly() }
            Log.e("bDSU", "Shell copy failed", e)
            false
        } finally {
            // Close the pipes before joining: an interrupt alone cannot wake a
            // drain thread that is blocked in read(). The join is bounded so a
            // wedged child can never stall the install coroutine.
            closeProcessStreams(process)
            drain.interrupt()
            runCatching { drain.join(1000L) }
        }
    }

    /** A writable pipe backed by `sh -c 'cat > dest'`; used to stream a gzip
     *  encoder straight into public Download without an intermediate file. */
    class Sink internal constructor(
        private val process: Process,
        val destPath: String,
        private val drain: Thread
    ) {
        val output: java.io.OutputStream get() = process.outputStream

        fun finish(): Boolean {
            runCatching { process.outputStream.close() }
            val finished = runCatching {
                process.waitFor(2, java.util.concurrent.TimeUnit.MINUTES)
            }.getOrDefault(false)
            if (!finished) runCatching { process.destroyForcibly() }
            stopDrain()
            return finished && runCatching { process.exitValue() == 0 }.getOrDefault(false)
        }

        fun abort() {
            runCatching { process.destroyForcibly() }
            stopDrain()
        }

        private fun stopDrain() {
            Shell.closeProcessStreams(process)
            drain.interrupt()
            runCatching { drain.join(1000L) }
        }
    }

    fun openSink(destPath: String): Sink? {
        val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
        val process = try {
            backend().start("exec 2>&1; cat > ${quote(destPath)} && chmod 644 ${quote(destPath)}")
        } catch (e: Exception) {
            Log.e("bDSU", "Could not start shell sink", e)
            return null
        }
        val drain = Thread {
            runCatching {
                val buf = ByteArray(8192)
                while (process.inputStream.read(buf) >= 0) { /* drain stdout/stderr */ }
            }
        }.apply { isDaemon = true; start() }
        return Sink(process, destPath, drain)
    }
}

/**
 * English notifications for long DSU operations. Install callbacks already
 * report every phase; this object mirrors them into one low-importance ongoing
 * notification so the user can leave bDSU while a multi-GB image is staged.
 * Failures (for example a denied POST_NOTIFICATIONS permission) are swallowed
 * on purpose: notifications must never break an installation.
 */
/**
 * Tracks the one install coroutine that may be running so the notification
 * "Cancel" action can interrupt it from outside the Compose screen. Download
 * cancellation is handled by [BdsuCancelReceiver] through DownloadManager.
 */
private object BdsuCancellation {
    @Volatile var installJob: Job? = null
    @Volatile var installRequested = false

    fun cancelInstall() {
        installRequested = true
        installJob?.cancel()
    }
}

private object BdsuNotifier {
    private var lastPercent = -1
    private var lastMessage = ""
    private var lastUpdateAt = 0L

    private fun enabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return runCatching { NotificationManagerCompat.from(context).areNotificationsEnabled() }.getOrDefault(false)
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (manager.getNotificationChannel(DSU_CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                DSU_CHANNEL_ID,
                "DSU operations",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Verification, image preparation and DSU installation progress"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun contentIntent(context: Context): PendingIntent? = runCatching {
        PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }.getOrNull()

    /** Notification action: stops the active download or installation. */
    private fun cancelIntent(context: Context): PendingIntent? = runCatching {
        PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, BdsuCancelReceiver::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }.getOrNull()

    /** Forget throttle state and drop a notification left over by a dead process. */
    fun reset(context: Context) {
        lastPercent = -1
        lastMessage = ""
        lastUpdateAt = 0L
        runCatching { NotificationManagerCompat.from(context).cancel(DSU_NOTIFICATION_ID) }
    }

    /**
     * @param percent 0..100 for a determinate gauge, or -1 when the real total is
     *                unknown. Both the in-app bar and the notification use the
     *                same value, so they can never disagree.
     */
    fun progress(
        context: Context,
        message: String,
        percent: Int,
        force: Boolean = false,
        title: String = "bDSU • DSU operation",
        cancelable: Boolean = true
    ) {
        runCatching {
            val indeterminate = percent < 0
            val bounded = if (indeterminate) -1 else percent.coerceIn(0, 100)
            // The message carries a live speed/ETA string, so it changes on every
            // callback (~1.7x/s). Rate-limit progress posts to one per second;
            // phase changes, finals (force) and finished() stay immediate.
            val now = SystemClock.elapsedRealtime()
            if (!force) {
                if (bounded == lastPercent && message == lastMessage) return
                if (now - lastUpdateAt < 1000L) return
            }
            lastUpdateAt = now
            lastPercent = bounded
            lastMessage = message
            if (!enabled(context)) return
            ensureChannel(context)
            val builder = NotificationCompat.Builder(context, DSU_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .apply {
                    if (indeterminate) setProgress(0, 0, true)
                    else setProgress(100, bounded, false)
                }
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
            contentIntent(context)?.let { builder.setContentIntent(it) }
            if (cancelable) {
                cancelIntent(context)?.let {
                    builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", it)
                }
            }
            try {
                NotificationManagerCompat.from(context).notify(DSU_NOTIFICATION_ID, builder.build())
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS can be revoked between the check and notify.
            }
        }
    }

    fun finished(
        context: Context,
        message: String,
        success: Boolean,
        title: String = if (success) "bDSU • DSU installer started" else "bDSU • DSU operation failed"
    ) {
        runCatching {
            lastPercent = -1
            lastMessage = ""
            if (!enabled(context)) return
            ensureChannel(context)
            val builder = NotificationCompat.Builder(context, DSU_CHANNEL_ID)
                .setSmallIcon(if (success) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setOngoing(false)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            contentIntent(context)?.let { builder.setContentIntent(it) }
            try {
                NotificationManagerCompat.from(context).notify(DSU_NOTIFICATION_ID, builder.build())
            } catch (_: SecurityException) {
                // POST_NOTIFICATIONS can be revoked between the check and notify.
            }
        }
    }

    fun ensureUpdateChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (manager.getNotificationChannel(UPDATE_CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                UPDATE_CHANNEL_ID,
                "bDSU updates",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "A quiet notice when a new bDSU release is published"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(channel)
        }
    }

    /** One silent, dismissible notice per release. Never a dialog, never a sound. */
    fun updateAvailable(context: Context, version: String, url: String) {
        runCatching {
            if (!enabled(context)) return
            ensureUpdateChannel(context)
            val open = PendingIntent.getActivity(
                context,
                2,
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = NotificationCompat.Builder(context, UPDATE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("New update available!")
                .setContentText("Version $version is on GitHub — tap to open the release page.")
                .setStyle(NotificationCompat.BigTextStyle().bigText("Version $version is on GitHub — tap to open the release page."))
                .setOngoing(false)
                .setAutoCancel(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
            NotificationManagerCompat.from(context).notify(UPDATE_NOTIFICATION_ID, builder.build())
        }
    }

    /**
     * Notification used by [BdsuWorkService]. It is always built, even when the
     * user denied POST_NOTIFICATIONS, because startForeground() requires one.
     */
    fun buildOngoing(
        context: Context,
        message: String,
        percent: Int,
        title: String = "bDSU • DSU operation"
    ): Notification {
        ensureChannel(context)
        val indeterminate = percent < 0
        val bounded = if (indeterminate) -1 else percent.coerceIn(0, 100)
        val builder = NotificationCompat.Builder(context, DSU_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .apply {
                if (indeterminate) setProgress(0, 0, true) else setProgress(100, bounded, false)
            }
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        contentIntent(context)?.let { builder.setContentIntent(it) }
        cancelIntent(context)?.let {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", it)
        }
        return builder.build()
    }
}

/**
 * Handles the notification "Cancel" action. The receiver runs in the app
 * process, so it can cancel both the DownloadManager request (persisted ID) and
 * the live install coroutine. It never trusts external input: the component is
 * not exported and the notification uses an explicit PendingIntent.
 */
class BdsuCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL) return
        val prefs = context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
        val downloadId = prefs.getLong(PREF_ACTIVE_DOWNLOAD_ID, 0L)
        var cancelledSomething = false
        if (downloadId > 0L) {
            runCatching {
                (context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager)?.remove(downloadId)
            }
            prefs.edit()
                .putBoolean(PREF_CANCEL_REQUESTED, true)
                .remove(PREF_ACTIVE_DOWNLOAD_ID)
                .remove(PREF_ACTIVE_DOWNLOAD_URL)
                .apply()
            cancelledSomething = true
        }
        if (BdsuCancellation.installJob?.isActive == true) {
            BdsuCancellation.cancelInstall()
            cancelledSomething = true
        }
        if (cancelledSomething) {
            BdsuNotifier.finished(context, "Cancelled by user", false, title = "bDSU • Cancelled")
        } else {
            // Stale notification after the operation already finished.
            BdsuNotifier.reset(context)
        }
    }
}

/**
 * Keeps the process alive (and the CPU awake) while a multi-GB image is copied,
 * decompressed or handed to the DSU service.
 *
 * Without a foreground service, backgrounding or swiping the task away destroys
 * the Compose scope and the install coroutine is cancelled — the old behaviour
 * where "only extraction runs, then the app stops". The service is `dataSync`
 * because it performs local file import/processing, and a PARTIAL_WAKE_LOCK is
 * still needed so screen-off decompression is not throttled by Doze.
 */
class BdsuWorkService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        BdsuNotifier.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching {
            val notification = BdsuNotifier.buildOngoing(this, "Preparing DSU installer…", -1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    DSU_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(DSU_NOTIFICATION_ID, notification)
            }
        }
        // Downloads are already kept alive by DownloadManager's own wake locks;
        // only install/staging needs the CPU pinned while the screen is off.
        if (intent?.getBooleanExtra(EXTRA_WAKE_LOCK, true) != false) acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        synchronized(this) {
            // Never overwrite a lock that is still held (onStartCommand can run
            // again for the same service instance). A stale reference whose 2 h
            // safety timeout already expired is simply dropped and replaced.
            if (wakeLock?.isHeld == true) return
            wakeLock = null
            runCatching {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bDSU:dsu-work").apply {
                    setReferenceCounted(false)
                    acquire(2L * 60L * 60L * 1000L)
                }
            }
        }
    }

    override fun onDestroy() {
        synchronized(this) {
            runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            wakeLock = null
        }
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) {
            val app = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(
                    app,
                    Intent(app, BdsuWorkService::class.java)
                        .putExtra(EXTRA_WAKE_LOCK, true)
                )
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, BdsuWorkService::class.java)) }
        }
    }
}

private const val EXTRA_WAKE_LOCK = "wake_lock"

private data class InstallEngineState(
    val active: Boolean = false,
    val running: Boolean = false,
    val phase: String = "",
    val percent: Int = -1,
    val status: String = "",
    val finished: Boolean = false,
    val success: Boolean = false,
    val result: String = ""
)

/**
 * Process-wide owner of the install pipeline. The work no longer lives in a
 * Compose `rememberCoroutineScope`, so an Activity recreation, a configuration
 * change or the user leaving the screen cannot cancel a 20-minute staging job.
 * The UI observes [state] and re-attaches to a running operation.
 */
private object BdsuEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(InstallEngineState())
    val state: StateFlow<InstallEngineState> = _state.asStateFlow()
    @Volatile private var job: Job? = null

    fun start(context: Context, operation: suspend ((Int, String) -> Unit) -> String): Boolean {
        val app = context.applicationContext
        synchronized(this) {
            if (job?.isActive == true) return false
            _state.value = InstallEngineState(
                active = true,
                running = true,
                phase = "Starting",
                percent = -1,
                status = "Preparing DSU installer…"
            )
            BdsuWorkService.start(app)
            job = scope.launch {
                var result = ""
                var success = false
                var cancelled = false
                try {
                    result = operation { p, s ->
                        _state.value = _state.value.copy(percent = p, phase = s, status = s)
                        BdsuNotifier.progress(app, s, p, title = "bDSU • Preparing DSU")
                    }
                    success = result.contains("DSU installer started", ignoreCase = true)
                } catch (e: CancellationException) {
                    cancelled = true
                } catch (e: Exception) {
                    Log.e("bDSU", "DSU installation failed unexpectedly", e)
                    result = "DSU installation failed: ${e.message ?: e::class.java.simpleName}"
                } finally {
                    BdsuCancellation.installJob = null
                    _state.value = _state.value.copy(
                        running = false,
                        finished = true,
                        success = success,
                        result = if (cancelled) "Installation cancelled" else result,
                        percent = if (success) 100 else _state.value.percent,
                        phase = when {
                            success -> "DSU installer started"
                            cancelled -> "Cancelled"
                            else -> "Stopped"
                        }
                    )
                    BdsuWorkService.stop(app)
                    if (cancelled) {
                        if (BdsuCancellation.installRequested) {
                            BdsuNotifier.finished(app, "Installation cancelled", false, title = "bDSU • Cancelled")
                        }
                        BdsuCancellation.installRequested = false
                    } else {
                        BdsuNotifier.finished(app, result, success)
                    }
                }
            }
            BdsuCancellation.installJob = job
            return true
        }
    }

    fun cancel() {
        BdsuCancellation.installRequested = true
        job?.cancel()
    }
}

class MainActivity : ComponentActivity() {
    // Shizuku connection state lives here — not in the composable — so the
    // binder and permission listeners (which outlive any single composition)
    // update the screen the moment Shizuku answers. Previously these listeners
    // were empty and the UI only refreshed on a blind poll, so granting the
    // permission in Shizuku left the app stuck on "Not connected".
    val shizukuReadyState = mutableStateOf(false)
    val shizukuStatusTextState = mutableStateOf("")
    val rootActiveState = mutableStateOf(false)

    fun refreshShizukuStatus() {
        val rootActive = Shell.isRootActive()
        rootActiveState.value = rootActive
        val st = Shell.status(this)
        // Either backend is enough to install: an active root shell, or a
        // Shizuku binder with permission granted.
        shizukuReadyState.value = rootActive || st == ShizukuStatus.READY
        shizukuStatusTextState.value = when {
            rootActive -> "Root connected • Shizuku not needed"
            st == ShizukuStatus.NOT_INSTALLED -> "Shizuku not installed"
            st == ShizukuStatus.NOT_RUNNING -> "Shizuku not running. Open Shizuku first."
            st == ShizukuStatus.PERMISSION_DENIED -> "Shizuku connected but permission denied"
            else -> "Connected and permission granted"
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ -> refreshShizukuStatus() }
    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshShizukuStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener { refreshShizukuStatus() }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        // Notification channel is created up front. The Android 13+ runtime
        // notification permission is not requested at launch: it is asked for
        // contextually right before the first download or install, so the prompt
        // has a visible reason. Any progress notification left behind by a
        // killed process is removed before a new operation starts.
        BdsuNotifier.ensureChannel(this)
        BdsuNotifier.reset(this)
        setContent {
            val prefs = getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            var useDynamicColor by remember { mutableStateOf(prefs.getBoolean("dynamic_color", true)) }
            var themeStyle by remember { mutableStateOf(ThemeStyle.fromPref(prefs.getString(PREF_THEME_STYLE, null))) }
            BdsuTheme(themeStyle, useDynamicColor) {
                DownloadScreen(
                    useDynamicColor = useDynamicColor,
                    onUseDynamicColorChange = {
                        useDynamicColor = it
                        prefs.edit().putBoolean("dynamic_color", it).apply()
                    },
                    themeStyle = themeStyle,
                    onThemeStyleChange = {
                        themeStyle = it
                        prefs.edit().putString(PREF_THEME_STYLE, it.prefValue).apply()
                    }
                )
            }
        }
    }
    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        super.onDestroy()
    }
}

@Composable
private fun BdsuTheme(themeStyle: ThemeStyle, useDynamicColor: Boolean, content: @Composable () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val isDark = (androidx.compose.ui.platform.LocalContext.current.resources.configuration.uiMode
        and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
    // Every screen reads MaterialTheme.colorScheme, so a preset is a palette
    // swap only. Material You and Frosted share the wallpaper palette (Frosted
    // additionally makes surfaces translucent over a blurred backdrop); MIUIX is
    // a fixed HyperOS-style palette. No layout or menu code branches on this.
    val materialPalette = when {
        useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        isDark -> darkColorScheme(
            // Paper (dark): charcoal surfaces, muted slate accent. This is the
            // fallback on Android 10–11 (no Material You) and whenever the user
            // turns "Use phone colors" off, so it must stand on its own.
            primary = Color(0xFF9DB9D5),
            onPrimary = Color(0xFF0B1D2E),
            primaryContainer = Color(0xFF2A3F55),
            onPrimaryContainer = Color(0xFFDCE6F0),
            secondary = Color(0xFFB8C4CF),
            onSecondary = Color(0xFF16202A),
            secondaryContainer = Color(0xFF2B333B),
            onSecondaryContainer = Color(0xFFE3E8ED),
            tertiary = Color(0xFFA8B3BF),
            onTertiary = Color(0xFF1F2937),
            tertiaryContainer = Color(0xFF333B45),
            onTertiaryContainer = Color(0xFFE5E7EB),
            background = Color(0xFF121212),
            onBackground = Color(0xFFEDEDED),
            surface = Color(0xFF1A1A1A),
            onSurface = Color(0xFFEDEDED),
            surfaceVariant = Color(0xFF242628),
            onSurfaceVariant = Color(0xFFB5B8BD),
            error = Color(0xFFFFB4AB),
            onError = Color(0xFF690005)
        )
        else -> lightColorScheme(
            // Paper (light): near-white surfaces with #1C1B1F ink and a muted
            // slate-blue accent instead of the old neon bDSU blue.
            primary = Color(0xFF3E5C76),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFDCE6F0),
            onPrimaryContainer = Color(0xFF10233A),
            secondary = Color(0xFF5A6B7B),
            onSecondary = Color.White,
            secondaryContainer = Color(0xFFE3E8ED),
            onSecondaryContainer = Color(0xFF1C1B1F),
            tertiary = Color(0xFF6B7280),
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFE5E7EB),
            onTertiaryContainer = Color(0xFF1F2937),
            background = Color(0xFFFAFAFA),
            onBackground = Color(0xFF1C1B1F),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1C1B1F),
            surfaceVariant = Color(0xFFEEF0F2),
            onSurfaceVariant = Color(0xFF5F6368),
            error = Color(0xFFB3261E),
            onError = Color.White
        )
    }
    val colorScheme = when (themeStyle) {
        ThemeStyle.MATERIAL_YOU -> materialPalette
        ThemeStyle.MIUIX -> if (isDark) miuixDarkScheme() else miuixLightScheme()
        ThemeStyle.FROSTED -> materialPalette.copy(
            background = Color.Transparent,
            surface = materialPalette.surface.copy(alpha = 0.62f),
            surfaceVariant = materialPalette.surfaceVariant.copy(alpha = 0.5f)
        )
    }
    if (themeStyle == ThemeStyle.FROSTED) {
        Box(Modifier.fillMaxSize()) {
            FrostedBackdrop(accent = colorScheme.primary, isDark = isDark)
            MaterialTheme(colorScheme = colorScheme, content = content)
        }
    } else {
        MaterialTheme(colorScheme = colorScheme, content = content)
    }
}

/** HyperOS-style palette: white/ink surfaces with the HyperOS blue accent. */
private fun miuixLightScheme() = lightColorScheme(
    primary = Color(0xFF2F6BFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = Color(0xFF001A41),
    secondary = Color(0xFF5B6472),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6E9EF),
    onSecondaryContainer = Color(0xFF1A1C20),
    tertiary = Color(0xFF3D6DA8),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7E3F8),
    onTertiaryContainer = Color(0xFF04213F),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF0D0D0D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0D0D0D),
    surfaceVariant = Color(0xFFF2F3F5),
    onSurfaceVariant = Color(0xFF5F6368),
    error = Color(0xFFD93025),
    onError = Color.White
)

private fun miuixDarkScheme() = darkColorScheme(
    primary = Color(0xFF6FA8FF),
    onPrimary = Color(0xFF00214D),
    primaryContainer = Color(0xFF1B3A6B),
    onPrimaryContainer = Color(0xFFD9E6FF),
    secondary = Color(0xFFB8C0CC),
    onSecondary = Color(0xFF1A1C20),
    secondaryContainer = Color(0xFF2A2D33),
    onSecondaryContainer = Color(0xFFE6E9EF),
    tertiary = Color(0xFF9EC6FF),
    onTertiary = Color(0xFF04213F),
    tertiaryContainer = Color(0xFF1B3A6B),
    onTertiaryContainer = Color(0xFFD7E3F8),
    background = Color(0xFF000000),
    onBackground = Color(0xFFEDEDED),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFEDEDED),
    surfaceVariant = Color(0xFF1E1F22),
    onSurfaceVariant = Color(0xFFB0B4BA),
    error = Color(0xFFFF6D86),
    onError = Color(0xFF3B0010)
)

/** Soft gradient wash with two blurred accent blobs. The blur is a no-op below
 *  Android 12, where the gradients alone still read as frosted glass. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FrostedBackdrop(accent: Color, isDark: Boolean) {
    val top = if (isDark) Color(0xFF0B1220) else Color(0xFFF4F7FF)
    val bottom = if (isDark) Color(0xFF04060B) else Color(0xFFE6EDFB)
    val blobAlpha = if (isDark) 0.32f else 0.22f
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom)))) {
        val blobs = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(listOf(accent.copy(alpha = blobAlpha), Color.Transparent)),
                RoundedCornerShape(50)
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Box(blobs.blur(72.dp))
        } else {
            Box(blobs)
        }
    }
}

/**
 * Material You activity orb: a wallpaper-tinted ring that spins while the app
 * downloads, extracts (xz/gz) or hands the image to the DSU service, with a
 * soft pulse so the card never looks frozen on slow storage.
 *
 * When [animate] is false (idle download, finished install) the ring is drawn
 * once and no infinite transition is created, so a completed card costs no
 * frame work and no battery.
 */
@Composable
private fun MaterialYouActivityOrb(
    color: Color = MaterialTheme.colorScheme.primary,
    animate: Boolean = true,
    modifier: Modifier = Modifier
) {
    val spin: Float
    val pulse: Float
    if (animate) {
        val transition = rememberInfiniteTransition(label = "materialYouActivity")
        spin = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 1200, easing = LinearEasing)),
            label = "orbSpin"
        ).value
        pulse = transition.animateFloat(
            initialValue = 0.84f,
            targetValue = 1.12f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orbPulse"
        ).value
    } else {
        spin = 0f
        pulse = 1f
    }
    Box(
        modifier = modifier
            .size(26.dp)
            .graphicsLayer {
                scaleX = pulse
                scaleY = pulse
                rotationZ = spin
            },
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(
            color = color,
            strokeWidth = 2.5.dp,
            trackColor = color.copy(alpha = 0.18f),
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * A determinate/indeterminate bar with a slow Material-You shimmer sweep. It is
 * cheap (one infinite transition + a gradient) and makes the transfer feel
 * alive without a second spinner or a duplicate status block.
 */
@Composable
private fun ShimmeringProgressBar(
    fraction: Float?,
    color: Color,
    active: Boolean = true,
    modifier: Modifier = Modifier
) {
    val phase: Float
    if (active) {
        val transition = rememberInfiniteTransition(label = "progressShimmer")
        phase = transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
            label = "shimmerPhase"
        ).value
    } else {
        phase = 0.5f
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp))
    ) {
        if (fraction == null) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = color,
                trackColor = color.copy(alpha = 0.18f)
            )
        } else {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                color = color,
                trackColor = color.copy(alpha = 0.18f)
            )
        }
        if (active) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { translationX = (phase - 0.5f) * size.width * 1.6f }
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.22f), Color.Transparent)
                        )
                    )
            )
        }
    }
}

@Composable
private fun ThemeChip(label: String, value: ThemeStyle, current: ThemeStyle, onSelect: (ThemeStyle) -> Unit) {
    val selected = value == current
    TextButton(
        onClick = { onSelect(value) },
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            contentColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    ) {
        Text(label, fontSize = 12.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
    }
}

/** One icon-led status line used by the device cards. The icon mirrors the
 *  state (lock, warning, info, check) and is decorative for TalkBack: the text
 *  right next to it already carries the same meaning, so no duplicate
 *  contentDescription is needed. */
@Composable
private fun DeviceInfoRow(
    @DrawableRes iconRes: Int,
    tint: Color,
    text: String,
    fontWeight: FontWeight = FontWeight.Normal,
    fontSize: TextUnit = 12.sp,
    lineHeight: TextUnit = 16.sp,
    iconSize: Dp = 16.dp
) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.padding(top = 1.dp).size(iconSize)
        )
        Text(text, color = tint, fontSize = fontSize, lineHeight = lineHeight, fontWeight = fontWeight)
    }
}

@Composable
private fun GsiRunningCard(installedName: String?, onReboot: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "You're running a GSI",
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.Bold,
                fontSize = 18.sp
            )
            Text(
                installedName?.let { "$it is running as a temporary Dynamic System Update." }
                    ?: "A temporary Dynamic System Update is running right now.",
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontSize = 13.sp
            )
            Text(
                "Nothing was flashed to your phone. One reboot returns you to the stock system; the GSI and its temporary data are discarded, while your real apps and files stay untouched. Staged images have been cleaned up.",
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                fontSize = 12.sp
            )
            TextButton(onClick = onReboot) {
                Text("Reboot to stock", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun DownloadScreen(
    useDynamicColor: Boolean,
    onUseDynamicColorChange: (Boolean) -> Unit,
    themeStyle: ThemeStyle,
    onThemeStyleChange: (ThemeStyle) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // getprop is a blocking process spawn. The first frame uses a Build-only
    // profile and the full probe runs on Dispatchers.IO, so the screen paints
    // immediately instead of stalling the UI thread.
    var profile by remember { mutableStateOf(defaultDeviceProfile()) }
    LaunchedEffect(Unit) {
        profile = withContext(Dispatchers.IO) { detectDevice() }
    }
    val activity = context as? MainActivity
    val shizukuReady = activity?.shizukuReadyState?.value == true
    val shizukuStatusText = activity?.shizukuStatusTextState?.value ?: ""
    val rootActive = activity?.rootActiveState?.value == true
    LaunchedEffect(Unit) {
        // App-external Downloads is invisible to the old sweepers; drop raw
        // staging images left behind by earlier installs (never the gz/xz files).
        cleanupStaleStagedImages(context)
    }
    LaunchedEffect(Unit) {
        // Safety net: listeners already push updates, this only catches a
        // binder dying silently while the screen is open.
        while (currentCoroutineContext().isActive) {
            activity?.refreshShizukuStatus()
            delay(SHIZUKU_POLL_INTERVAL_MS)
        }
    }
    // No device filtering: every catalog build is listed so nothing is ever
    // hidden. Integrity is still enforced by the SHA-256 check on download
    // and again right before the DSU install.
    val prefs = remember { context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE) }
    // Remote catalog: last good copy first, then a conditional refresh in the
    // background. The baked-in list is the offline fallback and never removed.
    var catalog by remember { mutableStateOf(RomCatalogStore.load(context)) }
    var catalogRefreshing by remember { mutableStateOf(false) }
    var catalogNote by remember {
        mutableStateOf(if (RomCatalogStore.isRemote(context)) "catalog: remote" else "catalog: built-in")
    }
    LaunchedEffect(Unit) {
        catalogRefreshing = true
        val result = RomCatalogStore.refresh(context)
        catalog = RomCatalogStore.load(context)
        catalogNote = if (result.first) "catalog: remote • ${result.second}" else "catalog: ${result.second}"
        catalogRefreshing = false
    }
    val allFamilies = remember(catalog) { catalog.groupBy { it.family } }
    // GSI-running mode: props are fixed for the life of the process, but getprop
    // is a process spawn, so it runs off the UI thread. The card explains how to
    // return to stock and cleans up the payloads this app staged.
    var gsiRunning by remember { mutableStateOf(false) }
    var runningGsiName by remember { mutableStateOf<String?>(null) }
    var showRebootDialog by remember { mutableStateOf(false) }
    val rebootScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val running = withContext(Dispatchers.IO) { isGsiRunning() }
        gsiRunning = running
        if (running) {
            runningGsiName = withContext(Dispatchers.IO) { lastGsiName(context) }
            cleanupAfterGsiBoot(context)
        }
    }
    var expandedFamilies by remember { mutableStateOf(setOf<String>()) }
    // Single collapsible drawer that holds the whole GSI catalog.
    var catalogExpanded by remember { mutableStateOf(true) }
    // Reattach to a download that was still running when the process died. The
    // DownloadManager notification is hidden in favour of our own gauge, so this
    // is what keeps that gauge (and the install button) available after a restart.
    val restoredDownloadId = remember {
        prefs.getLong(PREF_ACTIVE_DOWNLOAD_ID, 0L).takeIf { it > 0L }
    }
    var selected by remember {
        mutableStateOf(
            restoredDownloadId?.let {
                val url = prefs.getString(PREF_ACTIVE_DOWNLOAD_URL, null)
                catalog.firstOrNull { rom -> rom.url == url }
            }
        )
    }
    var activeId by remember { mutableStateOf(restoredDownloadId) }
    var enqueueing by remember { mutableStateOf(false) }
    var percent by remember { mutableStateOf(0) }
    var doneBytes by remember { mutableStateOf(0L) }
    var totalBytes by remember { mutableStateOf(0L) }
    var speed by remember { mutableStateOf(0L) }
    var downloadStalled by remember { mutableStateOf(false) }
    // Keeps the progress/status card visible after a failure or cancel so the
    // reason does not disappear when activeId is cleared.
    var downloadStarted by remember { mutableStateOf(restoredDownloadId != null) }
    var status by remember { mutableStateOf("Choose a ROM to start") }
    var retryCount by remember { mutableStateOf(0) }
    var retryTarget by remember { mutableStateOf(selected) }

    fun rememberActiveDownload(id: Long, rom: RomOption?) {
        prefs.edit()
            .putLong(PREF_ACTIVE_DOWNLOAD_ID, id)
            .putString(PREF_ACTIVE_DOWNLOAD_URL, rom?.url)
            .remove(PREF_CANCEL_REQUESTED)
            .apply()
    }

    fun forgetActiveDownload() {
        prefs.edit()
            .remove(PREF_ACTIVE_DOWNLOAD_ID)
            .remove(PREF_ACTIVE_DOWNLOAD_URL)
            .apply()
    }
    // The custom-ROM downloader always saves the finished image in a folder the
    // user picks through the system document picker (SAF). DownloadManager still
    // uses app storage for the transfer itself, then the file is moved to the
    // selected tree and installed from that content URI.
    var downloadTreeUri by remember {
        mutableStateOf(
            prefs.getString(PREF_DOWNLOAD_TREE_URI, null)?.let {
                runCatching { Uri.parse(it) }.getOrNull()
            }
        )
    }
    var downloadTreeName by remember { mutableStateOf(prefs.getString(PREF_DOWNLOAD_TREE_NAME, null)) }
    var pendingDownloadRom by remember { mutableStateOf<RomOption?>(null) }
    var savingToFolder by remember { mutableStateOf(false) }
    var savePercent by remember { mutableStateOf(-1) }

    var finishedFile by remember { mutableStateOf<String?>(null) }
    var finishedId by remember { mutableStateOf<Long?>(null) }
    var installing by remember { mutableStateOf(false) }
    // The userdata picker pops up automatically the moment a download finishes or
    // a local ROM is picked — like the reference DSU side-loader. min 3 GB,
    // max 50 GB, and always below (free space's usable share).
    var showUserdataDialog by remember { mutableStateOf(false) }
    var userdataPromptedFor by remember { mutableStateOf<Any?>(null) }
    // Engine state is the single source of truth for install progress and phase;
    // these are derived below from engineState so they always reflect the running
    // or completed operation even after Activity recreation.
    var installProgress by remember { mutableStateOf(0) }
    var installPhase by remember { mutableStateOf("") }
    var userdataEnabled by remember { mutableStateOf(false) }
    var userdataGb by remember { mutableStateOf(5f) }
    var localUri by remember { mutableStateOf<Uri?>(null) }
    var localName by remember { mutableStateOf<String?>(null) }
    var showDebug by remember { mutableStateOf(false) }
    LaunchedEffect(finishedId, localUri) {
        val token = localUri ?: finishedId
        if (token != null && token != userdataPromptedFor && !installing) {
            userdataPromptedFor = token
            showUserdataDialog = true
        }
    }
    // Re-attach to the process-wide install engine. This keeps the progress card
    // correct after rotation, a theme change, or returning to the app while the
    // foreground service is still staging the image.
    val engineState by BdsuEngine.state.collectAsState()
    LaunchedEffect(engineState) {
        if (!engineState.active) return@LaunchedEffect
        installing = engineState.running
        installProgress = engineState.percent
        if (engineState.phase.isNotBlank()) installPhase = engineState.phase
        if (engineState.finished) {
            status = engineState.result
        }
    }
    // Declared before the release check below so the LaunchedEffect can publish
    // its result into the Settings row.
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateChecking by remember { mutableStateOf(false) }
    var updateCheckNote by remember { mutableStateOf<String?>(null) }
    fun publishUpdateInfo(info: UpdateInfo?) {
        updateInfo = info
        if (info != null) {
            val notified = prefs.getString(PREF_UPDATE_NOTIFIED, null)
            if (notified != info.version) {
                BdsuNotifier.updateAvailable(context, info.version, info.url)
                prefs.edit().putString(PREF_UPDATE_NOTIFIED, info.version).apply()
            }
        }
    }
    // Quiet release check: one request per 12 h, one silent notification per
    // version, and a small row in Settings. Never a blocking dialog.
    LaunchedEffect(Unit) {
        publishUpdateInfo(checkForUpdate(context))
    }
    val removableDownloadDir = remember { context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS).filterNotNull().firstOrNull { Environment.isExternalStorageRemovable(it) } }
    val sdCardAvailable = removableDownloadDir != null
    val sdCardFreeGb = remember(removableDownloadDir) { removableDownloadDir?.let { runCatching { StatFs(it.path).availableBytes / 1073741824f }.getOrNull() } }
    var useSdCard by remember { mutableStateOf(false) }
    // Large GSI images are 0.9-1.8 GB; default to Wi-Fi so a background download
    // can never burn a mobile data quota without the user asking for it.
    var requireWifi by remember { mutableStateOf(true) }

    var showBackgroundDialog by remember { mutableStateOf(!prefs.getBoolean("background_prompt_seen", false)) }
    var showLicenseDialog by remember { mutableStateOf(false) }
    var downloadConfirmRom by remember { mutableStateOf<RomOption?>(null) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    // About row easter egg: four consecutive taps, each within 1.5 s.
    var aboutTapCount by remember { mutableStateOf(0) }
    var lastAboutTapAt by remember { mutableStateOf(0L) }
    // Root is optional and never prompted at startup: the probe runs only when
    // the user turns this switch on or an install starts with it already on.
    var useRoot by remember { mutableStateOf(prefs.getBoolean(Shell.PREF_USE_ROOT, true)) }
    var rootStatusLine by remember { mutableStateOf(if (Shell.isRootActive()) "Root detected (Magisk/KernelSU/APatch)" else "Checked when enabled or before an install") }
    var rootBusy by remember { mutableStateOf(false) }
    // Raw .img files left in app-external Downloads; listed on the IO thread.
    var stagedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    val settingsScope = rememberCoroutineScope()
    val refreshStaged: () -> Unit = {
        settingsScope.launch {
            // Only files older than 6 h: a just-staged image may still be read by
            // the system DSU installer after the user confirms its dialog.
            stagedFiles = withContext(Dispatchers.IO) { stagedImageFiles(context, 6L * 60L * 60L * 1000L) }
        }
    }
    var showWarningDialog by remember { mutableStateOf(false) }
    var warningTitle by remember { mutableStateOf("Warning") }
    var warningMessage by remember { mutableStateOf("") }
    // Distinct UI flows: idle / downloading / local_selected / installing.
    // Derived from existing state so the screen shows dedicated UI per flow.
    val currentFlow by remember {
        derivedStateOf {
            if (installing) "installing"
            else if (activeId != null) "downloading"
            else if (localUri != null) "local_selected"
            else "idle"
        }
    }
    // Easter egg: four taps on the About/version row in Settings show the cat
    // for ~5 seconds while the rest of the app keeps running.
    var easterEggVisible by remember { mutableStateOf(false) }
    val manager = remember { context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager }

    // Android 13+ notification permission is asked contextually right before the
    // first download or install, never on app launch. The action runs regardless
    // of the answer, and the prompt is shown at most once per session.
    var notificationPermissionAsked by remember { mutableStateOf(false) }
    var pendingPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        val action = pendingPermissionAction
        pendingPermissionAction = null
        action?.invoke()
    }
    fun needsNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !notificationPermissionAsked
    fun requestNotificationPermission(action: () -> Unit) {
        notificationPermissionAsked = true
        pendingPermissionAction = action
        try {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Exception) {
            pendingPermissionAction = null
            action()
        }
    }

    fun downloadRom(rom: RomOption) {
        if (activeId != null || enqueueing || installing) return
        if (!isAllowedRomUrl(rom.url)) {
            status = "Blocked unsafe ROM URL. Only verified GitHub release links are allowed"
            return
        }
        if (needsNotificationPermission()) {
            requestNotificationPermission { downloadRom(rom) }
            return
        }
        enqueueing = true
        try {
            selected = rom
            val request = DownloadManager.Request(Uri.parse(rom.url))
                .setTitle("bDSU • ${rom.family} ${rom.version}")
                .setDescription("Downloading ${rom.android} ${rom.architecture} • ${formatBytes(rom.sizeBytes)} • " + if (requireWifi) "Wi-Fi only" else "Wi-Fi or mobile data")
                .setMimeType("application/octet-stream")
                // Hidden on purpose: the app's own ongoing notification mirrors
                // the in-app percentage exactly.
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
                .setAllowedOverMetered(!requireWifi)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, downloadFileName(rom))
            val newId = manager.enqueue(request)
            rememberActiveDownload(newId, rom)
            downloadStarted = true
            activeId = newId
            percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
            localUri = null; localName = null; finishedFile = null; finishedId = null
            retryCount = 0; retryTarget = rom
            status = "Queued ${rom.family} ${rom.version} • ${formatBytes(rom.sizeBytes)}"
            BdsuNotifier.progress(context, "Download queued: ${rom.family} ${rom.version} • ${formatBytes(rom.sizeBytes)}", -1, force = true, title = "bDSU • Downloading")
            // No foreground service here on purpose: DownloadManager runs the
            // transfer in system_server with its own wake lock, and a service we
            // can only stop from the Compose monitor would outlive a destroyed
            // Activity. The service is reserved for install/staging work.
        } catch (e: Exception) {
            status = "Download could not be queued: ${e.message ?: "unknown error"}"
        } finally {
            enqueueing = false
        }
    }

    val downloadFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val pending = pendingDownloadRom
        pendingDownloadRom = null
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val name = queryTreeDisplayName(context, uri) ?: "Selected folder"
            downloadTreeUri = uri
            downloadTreeName = name
            prefs.edit()
                .putString(PREF_DOWNLOAD_TREE_URI, uri.toString())
                .putString(PREF_DOWNLOAD_TREE_NAME, name)
                .apply()
            status = "ROM download folder: $name"
            if (pending != null) downloadRom(pending)
        } else {
            status = "Folder selection cancelled; no download started"
        }
    }

    val localPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val displayName = queryDisplayName(context, uri)
            if (!isSupportedLocalRomName(displayName)) {
                localUri = null
                localName = null
                selected = null
                finishedFile = null
                finishedId = null
                warningTitle = "Unsupported File"
                warningMessage = "Choose an .img, .img.xz or .img.gz file."
                showWarningDialog = true
            } else {
                localUri = uri
                localName = displayName
                selected = null
                finishedFile = null
                finishedId = null
                runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                status = "Local ROM selected: $displayName"
            }
        }
    }

    LaunchedEffect(downloadTreeUri) {
        val tree = downloadTreeUri ?: return@LaunchedEffect
        // Do not race an export that is already running; the post-export cleanup
        // below handles stale *.part documents in that case.
        if (activeId == null) withContext(Dispatchers.IO) { cleanupPartialExports(context, tree) }
    }

    LaunchedEffect(activeId) {
        val id = activeId ?: return@LaunchedEffect
        var previousBytes = 0L
        var previousTime = System.currentTimeMillis()
        var lastGrowthAt = System.currentTimeMillis()
        var smoothedSpeed = 0L
        val monitorStartedAt = System.currentTimeMillis()
        BdsuNotifier.progress(context, "Starting download…", -1, force = true, title = "bDSU • Downloading")
        // Any exception thrown from DownloadManager used to escape the effect and
        // crash the process. Keep the monitor alive and surface the error instead.
        try {
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            if (now - monitorStartedAt > DOWNLOAD_TIMEOUT_MS) {
                runCatching { manager.remove(id) }
                forgetActiveDownload()
                percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                status = "Download timed out after 4 hours; partial file removed"
                BdsuNotifier.finished(context, status, false, title = "bDSU • Download timed out")
                downloadStarted = false
                activeId = null
                break
            }
            val snapshot = withContext(Dispatchers.IO) { runCatching { queryDownload(manager, id) }.getOrNull() }
            if (snapshot == null) {
                val cancelRequested = prefs.getBoolean(PREF_CANCEL_REQUESTED, false)
                prefs.edit().remove(PREF_CANCEL_REQUESTED).apply()
                forgetActiveDownload()
                percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                if (cancelRequested) {
                    status = "Download cancelled by user"
                    BdsuNotifier.finished(context, "Download cancelled", false, title = "bDSU • Cancelled")
                } else {
                    status = "Download no longer exists; please start it again"
                    BdsuNotifier.reset(context)
                }
                downloadStarted = false
                activeId = null
                break
            }

            val rom = selected
            val newDone = snapshot.first.coerceAtLeast(0L)
            // Prefer DownloadManager's Content-Length. Before it arrives, the
            // verified catalog size is an excellent stand-in, so the gauge moves
            // from the first second instead of sitting at 0%.
            val effectiveTotal = if (snapshot.second > 0L) snapshot.second else rom?.sizeBytes ?: 0L
            if (newDone > previousBytes) {
                lastGrowthAt = now
                downloadStalled = false
            } else if (snapshot.third == DownloadManager.STATUS_RUNNING && now - lastGrowthAt > DOWNLOAD_STALL_MS) {
                // No new bytes for a while. Say so instead of freezing silently.
                downloadStalled = true
            }

            val elapsed = (now - previousTime).coerceAtLeast(1L)
            val instantSpeed = if (newDone > previousBytes) {
                ((newDone - previousBytes) * 1000L / elapsed).coerceAtLeast(0L)
            } else 0L
            smoothedSpeed = when {
                instantSpeed > 0L && smoothedSpeed > 0L -> (smoothedSpeed * 2L + instantSpeed) / 3L
                instantSpeed > 0L -> instantSpeed
                else -> 0L
            }
            speed = smoothedSpeed
            doneBytes = newDone
            totalBytes = effectiveTotal
            percent = if (effectiveTotal > 0L) {
                ((newDone * 100L) / effectiveTotal).toInt().coerceIn(0, 100)
            } else -1
            previousBytes = newDone
            previousTime = now

            when (snapshot.third) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val fileUri = snapshot.fourth
                    // Fail closed. A completed download we cannot locate, whose size
                    // does not match the catalog, or whose digest does not match must
                    // never reach the DSU installer.
                    if (rom == null || fileUri == null) {
                        status = "Download finished but the file could not be located; please retry"
                        runCatching { manager.remove(id) }
                        forgetActiveDownload()
                        percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                        BdsuNotifier.finished(context, status, false, title = "bDSU • Download failed")
                        downloadStarted = false
                        activeId = null
                        break
                    }
                    if (rom.sizeBytes > 0L && snapshot.first != rom.sizeBytes) {
                        status = "Size mismatch (expected ${formatBytes(rom.sizeBytes)}, got ${formatBytes(snapshot.first)}); corrupt download removed"
                        runCatching { manager.remove(id) }
                        forgetActiveDownload()
                        percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                        BdsuNotifier.finished(context, status, false, title = "bDSU • Download failed")
                        downloadStarted = false
                        activeId = null
                        break
                    }
                    if (rom.hasSha256) {
                        status = "Verifying SHA-256 of ${rom.family} ${rom.version}…"
                        BdsuNotifier.progress(context, status, 100, force = true, title = "bDSU • Verifying download")
                        val verified = withContext(Dispatchers.IO) {
                            verifySha256(context, Uri.parse(fileUri), rom.sha256)
                        }
                        if (!verified) {
                            status = "SHA-256 mismatch! File may be corrupted or tampered; removed, please re-download"
                            runCatching { manager.remove(id) }
                            forgetActiveDownload()
                            percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                            BdsuNotifier.finished(context, status, false, title = "bDSU • Download failed")
                            downloadStarted = false
                            activeId = null
                            break
                        }
                        status = "Download complete • SHA-256 ${shortSha(rom.sha256)} verified"
                    } else {
                        status = "Download complete • WARNING: no SHA-256 for this build, integrity not verified"
                    }
                    percent = 100
                    doneBytes = snapshot.first
                    totalBytes = if (effectiveTotal > 0L) effectiveTotal else snapshot.first
                    speed = 0L
                    downloadStalled = false
                    var exportedUri: Uri? = null
                    var exportedName: String? = null
                    var exportError: String? = null
                    val tree = downloadTreeUri
                    if (tree != null) {
                        savingToFolder = true
                        savePercent = 0
                        val saveStartedAt = SystemClock.elapsedRealtime()
                        status = "Saving ROM to ${downloadTreeName ?: "selected folder"}…"
                        BdsuNotifier.progress(context, status, 0, force = true, title = "bDSU • Saving ROM", cancelable = false)
                        try {
                            val exported = exportToDocumentTree(
                                context = context,
                                source = Uri.parse(fileUri),
                                treeUri = tree,
                                displayName = exportFileName(rom),
                                expectedBytes = snapshot.first
                            ) { copied, total ->
                                val p = if (total > 0L) ((copied * 100L) / total).toInt().coerceIn(0, 100) else -1
                                savePercent = p
                                val line = transferLine(
                                    "Saving ROM to ${downloadTreeName ?: "selected folder"}",
                                    copied,
                                    total,
                                    SystemClock.elapsedRealtime() - saveStartedAt
                                )
                                status = line
                                BdsuNotifier.progress(
                                    context,
                                    line,
                                    p,
                                    title = "bDSU • Saving ROM",
                                    cancelable = false
                                )
                            }
                            exportedUri = exported.first
                            exportedName = exported.second
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.e("bDSU", "Saving ROM to selected folder failed", e)
                            exportError = e.message ?: e::class.java.simpleName
                        } finally {
                            savingToFolder = false
                            savePercent = -1
                        }
                    }
                    if (exportedUri != null) {
                        // Remove DownloadManager's app-private copy. The install now
                        // reads the user-visible SAF document directly.
                        runCatching { manager.remove(id) }
                        finishedFile = null
                        finishedId = null
                        localUri = exportedUri
                        localName = exportedName
                        val savedPath = "${downloadTreeName ?: "Selected folder"}/${exportedName ?: exportFileName(rom)}"
                        val shaNote = if (rom.hasSha256) " • SHA-256 ${shortSha(rom.sha256)}" else ""
                        status = "Download complete$shaNote • saved to $savedPath"
                        BdsuNotifier.finished(context, "Download complete • saved to $savedPath", true, title = "bDSU • Download complete")
                    } else {
                        finishedFile = fileUri
                        finishedId = id
                        if (exportError != null) {
                            status = "$status • Could not save to selected folder: $exportError"
                        }
                        BdsuNotifier.finished(context, status, true, title = "bDSU • Download complete")
                    }
                    forgetActiveDownload()
                    if (tree != null) {
                        withContext(Dispatchers.IO) { cleanupPartialExports(context, tree) }
                    }
                    downloadStarted = false
                    activeId = null
                    retryCount = 0
                    retryTarget = null
                }
                DownloadManager.STATUS_FAILED -> {
                    if (retryCount < 3 && retryTarget != null) {
                        retryCount++
                        status = "Download failed. Retry $retryCount/3..."
                        // Remove the failed request first so its partial file is
                        // deleted and the retry starts from a clean destination.
                        runCatching { manager.remove(id) }
                        val retryRom = retryTarget!!
                        val retryRequest = DownloadManager.Request(Uri.parse(retryRom.url))
                            .setTitle("bDSU • ${retryRom.family} ${retryRom.version}")
                            .setMimeType("application/octet-stream")
                            // Hidden: the app's own notification mirrors its gauge.
                            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_HIDDEN)
                            .setAllowedOverMetered(!requireWifi)
                            .setAllowedOverRoaming(false)
                            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, downloadFileName(retryRom))
                        val retryId = manager.enqueue(retryRequest)
                        rememberActiveDownload(retryId, retryRom)
                        downloadStarted = true
                        percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                        BdsuNotifier.progress(context, "Download failed — retrying ($retryCount/3)…", -1, force = true, title = "bDSU • Downloading")
                        activeId = retryId
                        break
                    } else {
                        status = "Download failed after ${retryCount + 1} attempts: ${describeDownloadReason(snapshot.fifth)}"
                        // Final failure: remove the DownloadManager record so its
                        // partial file is deleted instead of being orphaned in app
                        // storage after the prefs entry is cleared.
                        runCatching { manager.remove(id) }
                        forgetActiveDownload()
                        percent = 0; doneBytes = 0L; totalBytes = 0L; speed = 0L; downloadStalled = false
                        BdsuNotifier.finished(context, status, false, title = "bDSU • Download failed")
                        downloadStarted = false
                        activeId = null; retryCount = 0; retryTarget = null
                        break
                    }
                }
                else -> {
                    status = if (downloadStalled) {
                        "Download stalled — waiting for data, still trying…"
                    } else {
                        "Download in progress"
                    }
                    BdsuNotifier.progress(
                        context,
                        downloadProgressText(rom, percent, doneBytes, totalBytes, speed, downloadStalled),
                        percent,
                        title = "bDSU • Downloading"
                    )
                }
            }
            delay(600)
        }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("bDSU", "Download monitor stopped unexpectedly", e)
            status = "Download monitor stopped: ${e.message ?: e::class.java.simpleName}"
            BdsuNotifier.finished(context, status, false, title = "bDSU • Download monitor stopped")
            downloadStarted = false
            activeId = null
        }
    }

    if (showBackgroundDialog) AlertDialog(onDismissRequest = { showBackgroundDialog = false }, title = { Text("Keep bDSU running") }, text = { Text("Please allow this app to remain active in the background while the ROM is downloaded and DSU is installed.") }, confirmButton = { TextButton(onClick = { prefs.edit().putBoolean("background_prompt_seen", true).apply(); showBackgroundDialog = false; try { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) } catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }) { Text("OK", color = MaterialTheme.colorScheme.primary) } }, dismissButton = { TextButton(onClick = { prefs.edit().putBoolean("background_prompt_seen", true).apply(); showBackgroundDialog = false }) { Text("I don't want", color = MaterialTheme.colorScheme.onSurfaceVariant) } })

    if (showLicenseDialog) AlertDialog(onDismissRequest = { showLicenseDialog = false }, title = { Text("bDSU - License & Disclaimer", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) }, text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("bDSU - Dynamic System Update Sideloader", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text("Copyright (C) 2024 The_pan (ayzlol) & Unfayd", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text("This program is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 15.sp)
        Text("This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 15.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text("DISCLAIMER", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("This software is provided 'AS IS' without warranty of any kind. The developers accept NO responsibility for any damage, data loss, or bricked devices resulting from the use of this application. DSU operations carry inherent risk. Use at your own risk and always ensure you have backups before proceeding.", color = MaterialTheme.colorScheme.error, fontSize = 11.sp, lineHeight = 15.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text("Developers", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("The_pan (ayzlol) - Lead Developer", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        Text("Unfayd - Co-Developer", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text("Good luck and be careful!", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    } }, confirmButton = { TextButton(onClick = { showLicenseDialog = false }) { Text("OK", color = MaterialTheme.colorScheme.primary) } })

    if (showUserdataDialog) {
        // DSU keeps a pristine system slot; without userdata storage every reboot
        // wipes apps/data inside the GSI. min 3 GB, max 50 GB, and the picker only
        // offers sizes that fit into the usable share of the currently free space
        // (we reserve 4 GB for the staged image and system overhead).
        val usableGb = (profile.freeGb - 4f).coerceAtLeast(0f)
        val maxDsuGb = if (usableGb < 3f) 0f else usableGb.coerceAtMost(50f)
        val presets = listOf(3, 4, 8, 12, 16, 24, 32, 40, 48).filter { it <= maxDsuGb }
        AlertDialog(onDismissRequest = { showUserdataDialog = false },
            title = { Text("Allocate persistent userdata?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("By default the GSI boots with a temporary userdata: everything inside DSU is wiped when you boot back. A persistent userdata partition keeps your apps and data across reboots.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                Text("Free now: ${String.format(Locale.US, "%.1f", profile.freeGb)} GB • usable for DSU: 3..${if (maxDsuGb <= 0f) 0 else maxDsuGb.toInt()} GB (min 3 GB, max 50 GB)", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                if (maxDsuGb <= 0f) {
                    Text("Not enough free space for persistent userdata — install will stay temporary.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    presets.chunked(3).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { gb ->
                                Button(onClick = { userdataEnabled = true; userdataGb = gb.toFloat(); showUserdataDialog = false }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary), modifier = Modifier.weight(1f)) {
                                    Text("$gb GB", color = MaterialTheme.colorScheme.onPrimary)
                                }
                            }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } },
            confirmButton = { TextButton(onClick = { userdataEnabled = false; showUserdataDialog = false }) { Text("No — temporary DSU", color = MaterialTheme.colorScheme.primary) } }
        )
    }

    if (showSettingsDialog) AlertDialog(onDismissRequest = { showSettingsDialog = false }, title = { Text("Settings", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold) }, text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val onVersionClick = {
            // Hidden easter egg: four taps on the About/version row in a row.
            val now = SystemClock.elapsedRealtime()
            if (now - lastAboutTapAt > 1500L) aboutTapCount = 0
            lastAboutTapAt = now
            aboutTapCount++
            if (aboutTapCount >= 4) {
                aboutTapCount = 0
                showSettingsDialog = false
                easterEggVisible = true
            }
        }
        Row(
            if (updateInfo != null) {
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer)
                    .clickable { onVersionClick() }
                    .semantics { role = Role.Button }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            } else {
                Modifier
                    .fillMaxWidth()
                    .clickable { onVersionClick() }
                    .semantics { role = Role.Button }
            },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "bDSU version",
                        color = if (updateInfo != null) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    if (updateInfo != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            shape = RoundedCornerShape(50)
                        ) {
                            Text(
                                "Update available",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                val infoText = updateInfo?.let { "Version ${it.version} (current ${appVersionName(context)})" }
                    ?: "Up to date • ${appVersionName(context)}"
                Text(
                    infoText,
                    color = if (updateInfo != null) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }
            if (updateInfo != null) {
                val info = updateInfo ?: return@Column
                Button(
                    onClick = { openUrl(context, info.url) },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Open", fontSize = 12.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Check for updates", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    updateCheckNote ?: "Ask GitHub for the latest bDSU release",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }
            TextButton(
                onClick = {
                    if (!updateChecking) {
                        updateChecking = true
                        updateCheckNote = "Checking GitHub…"
                        settingsScope.launch {
                            val info = checkForUpdate(context, force = true)
                            publishUpdateInfo(info)
                            updateCheckNote = if (info != null) "Update ${info.version} available" else "Up to date • ${appVersionName(context)}"
                            updateChecking = false
                        }
                    }
                },
                enabled = !updateChecking
            ) {
                Text(
                    if (updateChecking) "Checking…" else "Check",
                    color = if (updateChecking) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    fontSize = 12.sp
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use root when available", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(rootStatusLine, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Switch(checked = useRoot, enabled = !rootBusy, onCheckedChange = { want ->
                useRoot = want
                prefs.edit().putBoolean(Shell.PREF_USE_ROOT, want).apply()
                if (!want) {
                    // Drop back to Shizuku immediately; no process is touched.
                    Shell.setMode(ShellMode.SHIZUKU)
                    rootStatusLine = "Off • Shizuku will be used"
                    activity?.refreshShizukuStatus()
                } else {
                    rootBusy = true
                    rootStatusLine = "Checking for root…"
                    settingsScope.launch {
                        val ok = try {
                            Shell.probeRoot()
                        } finally {
                            rootBusy = false
                        }
                        Shell.setMode(if (ok) ShellMode.ROOT else ShellMode.SHIZUKU)
                        rootStatusLine = if (ok) "Root detected (Magisk/KernelSU/APatch)" else "Root not available — Shizuku will be used"
                        activity?.refreshShizukuStatus()
                    }
                }
            })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Clear staged images", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(
                    if (stagedFiles.isEmpty()) "No staged .img files older than 6 h"
                    else "${stagedFiles.size} file(s) • ${formatBytes(stagedFiles.sumOf { it.length() })} • older than 6 h",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp
                )
            }
            TextButton(
                enabled = stagedFiles.isNotEmpty() && !installing,
                onClick = {
                    settingsScope.launch {
                        withContext(Dispatchers.IO) { stagedFiles.forEach { file -> runCatching { file.delete() } } }
                        refreshStaged()
                        status = "Staged images cleared"
                    }
                }
            ) {
                Text("Clear", color = if (stagedFiles.isNotEmpty() && !installing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Wi-Fi only download", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(if (requireWifi) "On • mobile data will not be used for 0.9–1.8 GB files" else "Off • download may use mobile data; watch your quota", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Switch(checked = requireWifi, onCheckedChange = { if (activeId == null && !installing) requireWifi = it }, enabled = activeId == null && !installing)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("App style", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemeChip("Material You", ThemeStyle.MATERIAL_YOU, themeStyle, onThemeStyleChange)
                ThemeChip("MIUIX", ThemeStyle.MIUIX, themeStyle, onThemeStyleChange)
                ThemeChip("Frosted", ThemeStyle.FROSTED, themeStyle, onThemeStyleChange)
            }
            Text(
                when (themeStyle) {
                    ThemeStyle.MATERIAL_YOU ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "Colours follow your wallpaper, or a gray-white paper palette when phone colours are off"
                        else "Gray-white paper palette • Material You needs Android 12+"
                    ThemeStyle.MIUIX -> "HyperOS-style white and ink palette with HyperOS blue"
                    ThemeStyle.FROSTED -> "Translucent panels over a blurred wallpaper wash"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp
            )
        }
        if (themeStyle != ThemeStyle.MIUIX) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use phone colors", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) (if (useDynamicColor) "On • UI follows your wallpaper palette" else "Off • gray-white paper palette") else "Requires Android 12+ • gray-white paper palette is used", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                }
                Switch(checked = useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S, onCheckedChange = { onUseDynamicColorChange(it) }, enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            }
        }
        if (finishedId != null || localUri != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Use SD card for DSU staging", color = if (sdCardAvailable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text(if (sdCardAvailable) "Off by default • temporary image staging only • ${String.format(Locale.US, "%.1f", sdCardFreeGb ?: 0f)} GB available" else "No SD card detected on this device", color = if (sdCardAvailable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, fontSize = 11.sp)
                }
                Switch(checked = useSdCard, onCheckedChange = { if (!installing && sdCardAvailable) useSdCard = it }, enabled = !installing && sdCardAvailable)
            }
        }
        if (finishedFile == null && localUri == null) Text("Download or select a ROM first to configure install options.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
    } }, confirmButton = { TextButton(onClick = { showSettingsDialog = false }) { Text("Close", color = MaterialTheme.colorScheme.primary) } })

    if (downloadConfirmRom != null) {
        val rom = downloadConfirmRom!!
        AlertDialog(
            onDismissRequest = { downloadConfirmRom = null },
            title = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Download ROM", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    IconButton(onClick = { downloadConfirmRom = null }) {
                        Icon(Icons.Filled.Close, "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${rom.family} ${rom.version}", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text("${rom.android} • ${rom.architecture} • ${formatBytes(rom.sizeBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    Text("Download this ROM now?", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        downloadConfirmRom = null
                        if (downloadTreeUri == null) {
                            pendingDownloadRom = rom
                            status = "Choose a folder to save ${rom.family} ${rom.version}"
                            downloadFolderPicker.launch(null)
                        } else {
                            downloadRom(rom)
                        }
                    },
                    // White call-to-action on any theme. `onPrimary` was used on a
                    // containerless TextButton, which made the label dark-on-dark in
                    // the dark palettes (and white-on-white in the light ones), so the
                    // only Download button was hard to read. A white fill with ink
                    // text stays legible in all three themes; the hairline keeps it
                    // visible on the near-white light surfaces.
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF1C1B1F)
                    ),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Download", color = Color(0xFF1C1B1F), fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { downloadConfirmRom = null }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        )
    }

    if (showWarningDialog) {
        AlertDialog(
            onDismissRequest = { showWarningDialog = false },
            title = {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(warningTitle, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    IconButton(onClick = { showWarningDialog = false }) {
                        Icon(Icons.Filled.Close, "Close", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            text = { Text(warningMessage, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { showWarningDialog = false }) {
                    Text("OK", color = MaterialTheme.colorScheme.primary)
                }
            }
        )
    }

    if (showRebootDialog) {
        AlertDialog(
            onDismissRequest = { showRebootDialog = false },
            title = { Text("Reboot to stock?", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 18.sp) },
            text = {
                Text(
                    "The phone restarts and boots your normal, unmodified system. The GSI and its temporary data are discarded; your real apps and files are not touched.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showRebootDialog = false
                    rebootScope.launch {
                        if (!Shell.ensureReady(context)) {
                            status = "No shell backend available to reboot"
                            return@launch
                        }
                        val result = Shell.run("svc power reboot 2>/dev/null || reboot 2>/dev/null")
                        if (!result.contains("[exit=0]")) status = "Could not reboot: ${result.substringAfter("]").trim()}"
                    }
                }) { Text("Reboot", color = MaterialTheme.colorScheme.primary) }
            },
            dismissButton = {
                TextButton(onClick = { showRebootDialog = false }) { Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        )
    }

    // Extracted from the old inline Button handler. Keeping the whole pipeline in
    // one try/finally means a thrown exception can never leave the UI stuck in
    // "Preparing DSU..." and every result is mirrored to a notification.
    fun startInstall(readyOverride: Boolean = false) {
        if (installing) return
        // Ask for notification permission once, right before the first install,
        // so progress notifications can be shown in the background.
        if (needsNotificationPermission()) {
            requestNotificationPermission { startInstall(readyOverride) }
            return
        }
        val romForInstall = selected
        val local = localUri
        val downloadId = finishedId
        when {
            // Root may be available but not probed yet. Probe once off the UI
            // thread and continue the same tap, otherwise a root-only device is
            // blocked by the Shizuku gate before `su` is ever tried.
            !readyOverride && !shizukuReady && !Shell.isRootActive() && Shell.rootEnabled(context) -> {
                if (rootBusy) return
                rootBusy = true
                status = "Checking for root…"
                settingsScope.launch {
                    val ok = try {
                        Shell.probeRoot()
                    } finally {
                        // Rotation/cancellation must never wedge the toggle.
                        rootBusy = false
                    }
                    Shell.setMode(if (ok) ShellMode.ROOT else ShellMode.SHIZUKU)
                    activity?.refreshShizukuStatus()
                    if (ok) {
                        startInstall(readyOverride = true)
                    } else {
                        warningTitle = "Root or Shizuku Required"
                        warningMessage = "Root was not available. Connect Shizuku, or grant root access and try again."
                        showWarningDialog = true
                    }
                }
            }
            !readyOverride && !shizukuReady && !Shell.isRootActive() -> {
                warningTitle = "Root or Shizuku Required"
                warningMessage = "Connect Shizuku or enable root before installing"
                showWarningDialog = true
            }
            local == null && (downloadId == null || romForInstall == null) -> {
                warningTitle = "No ROM Available"
                warningMessage = "No completed download is available to install"
                showWarningDialog = true
            }
            else -> {
                val userdataBytes = if (userdataEnabled) userdataGb.toLong() * 1073741824L else 0L
                val localDisplayName = localName ?: "local.img.xz"
                installing = true
                BdsuCancellation.installRequested = false
                installProgress = -1
                installPhase = "Starting"
                status = "Preparing DSU installer…"
                BdsuNotifier.progress(context, "Preparing DSU installer…", -1, force = true, title = "bDSU • Preparing DSU")
                // The pipeline runs in BdsuEngine (process-wide scope) and a
                // foreground service keeps the process alive, so backgrounding
                // or destroying the Activity no longer cancels a multi-GB stage.
                // Only the application context is captured, so a finished
                // Activity can still be collected while the install runs.
                val appContext = context.applicationContext
                val installedName = if (local != null) localDisplayName
                    else romForInstall?.let { "${it.family} • ${it.version}" }
                val started = BdsuEngine.start(appContext) { progressCallback ->
                    val result = if (local != null) {
                        installLocalDsu(
                            appContext, local, localDisplayName, userdataBytes,
                            useSdCard, progressCallback
                        )
                    } else {
                        installDsu(
                            appContext, manager, downloadId!!, romForInstall!!, userdataBytes,
                            useSdCard, progressCallback
                        )
                    }
                    // Remember what was launched so the "running a GSI" card can
                    // name the exact build after the reboot, when the catalog
                    // selection is long gone.
                    if (installedName != null && result.contains("DSU installer started", ignoreCase = true)) {
                        appContext.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE).edit()
                            .putString(PREF_LAST_GSI_NAME, installedName)
                            .putLong(PREF_LAST_GSI_AT, System.currentTimeMillis())
                            .apply()
                    }
                    result
                }
                if (!started) {
                    warningTitle = "Operation in progress"
                    warningMessage = "Another DSU operation is already running. Wait for it to finish or cancel it first."
                    showWarningDialog = true
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(topBar = { TopAppBar(navigationIcon = {
        // Same artwork as the launcher icon, tinted with the wallpaper-derived
        // primary color so the in-app mark follows the Material You palette.
        Icon(
            painter = painterResource(R.drawable.ic_launcher_monochrome),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 12.dp).size(30.dp)
        )
    }, title = { Text("bdsu(adb-dsu)", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 22.sp) }, actions = {
        IconButton(onClick = { refreshStaged(); showSettingsDialog = true }) {
            Box(contentAlignment = Alignment.TopEnd) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = if (updateInfo != null) "Settings — update available" else "Settings",
                    tint = MaterialTheme.colorScheme.onSurface
                )
                if (updateInfo != null) {
                    // Small accent dot: the gear shows at a glance that the
                    // first Settings row has an update waiting.
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 3.dp, y = (-3).dp)
                            .size(9.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }
        IconButton(onClick = { showLicenseDialog = true }) { Icon(Icons.Filled.Info, "License and disclaimer", tint = MaterialTheme.colorScheme.onSurface) }
    }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)) }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (gsiRunning) {
                item { GsiRunningCard(installedName = runningGsiName, onReboot = { showRebootDialog = true }) }
            }
            item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) { Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(if (rootActive) "Root connection" else "Root or Shizuku connection", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                val connectionText = shizukuStatusText.ifBlank { if (shizukuReady) "Connected and permission granted" else "Not connected" }
                val connectionTint = if (shizukuReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Icon(
                        painter = painterResource(if (shizukuReady) R.drawable.ic_check_circle_24 else R.drawable.ic_warning_24),
                        contentDescription = null,
                        tint = connectionTint,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(connectionText, color = connectionTint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                if (rootActive) {
                    Text("Installs run through the su shell. Shizuku is not needed.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                } else {
                    Button(onClick = {
                        try {
                            if (!Shizuku.pingBinder()) context.startActivity(context.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api") ?: Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=moe.shizuku.privileged.api")))
                            else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) { Shizuku.requestPermission(1001); status = "Permission requested in Shizuku - approve it, then the status updates automatically" }
                            else activity?.refreshShizukuStatus()
                        } catch (_: Exception) { status = "Open Shizuku and enable Wireless debugging first" }
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = if (shizukuReady) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)) { Text("Connect Shizuku", color = if (shizukuReady) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
                }
            } } }
            item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(20.dp)) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Custom/AOSP ROM downloader", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("From this section you can download a custom ROM or an AOSP build. All catalog links are safe (HTTPS + SHA-256 verified), but the real limit is your internet speed — these images are 0.9–1.8 GB.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            } } }
            item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) { Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("ROM download folder", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                Text(
                    if (downloadTreeName != null) {
                        "Selected: $downloadTreeName\nFinished ROMs are saved here and installed from this folder."
                    } else {
                        "No folder selected yet. The first download asks you to choose a folder. The ROM is saved outside the app instead of Android/data."
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp
                )
                Button(onClick = {
                    pendingDownloadRom = null
                    downloadFolderPicker.launch(null)
                }, enabled = activeId == null && !installing, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                    Text(if (downloadTreeName == null) "Choose download folder" else "Change download folder")
                }
            } } }
            item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) { Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text("Debug device", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                val bootloaderBroken = profile.verifiedBootState == "red" || profile.bootloaderLabel.startsWith("Broken")
                val bootloaderUnlocked = !bootloaderBroken &&
                    (profile.flashLocked == false || profile.verifiedBootState == "orange" || profile.verifiedBootState == "yellow")
                val bootloaderLocked = !bootloaderBroken && !bootloaderUnlocked && profile.bootloaderLabel == "Locked"
                val bootloaderTint = when {
                    bootloaderBroken || bootloaderUnlocked -> MaterialTheme.colorScheme.error
                    bootloaderLocked -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val bootloaderIcon = when {
                    bootloaderBroken -> R.drawable.ic_warning_24
                    bootloaderUnlocked -> R.drawable.ic_lock_open_24
                    bootloaderLocked -> R.drawable.ic_lock_24
                    else -> R.drawable.ic_info_24
                }
                DeviceInfoRow(
                    iconRes = R.drawable.ic_info_24,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    text = "${profile.model} • Android API ${profile.android} • ${profile.abi}"
                )
                DeviceInfoRow(
                    iconRes = bootloaderIcon,
                    tint = bootloaderTint,
                    text = "Bootloader: ${profile.bootloaderLabel}" + if (profile.flashLocked != null) " • flash.locked=${if (profile.flashLocked == true) 1 else 0}" else "",
                    fontWeight = FontWeight.SemiBold
                )
                DeviceInfoRow(
                    iconRes = R.drawable.ic_android,
                    tint = if (profile.dsuLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    text = if (profile.dsuLoaded) "Currently running a GSI (DSU) image" else "Currently running the stock OS (DSU not loaded)"
                )
            } } }
            item {
                Text(
                    if (currentFlow == "local_selected") "Local ROM — Selected file"
                    else "Local ROM",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            item {
                if (localName == null) {
                    Button(onClick = { localPicker.launch(arrayOf("application/octet-stream", "application/x-xz", "application/gzip", "application/x-raw-disk-image")) }, enabled = activeId == null && !installing, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) { Text("Select local ROM (.img / .img.xz / .img.gz)") }
                } else {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), shape = RoundedCornerShape(14.dp)) {
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Local ROM selected", color = MaterialTheme.colorScheme.onSecondaryContainer, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    localName ?: "",
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(
                                onClick = {
                                    localUri = null
                                    localName = null
                                    selected = null
                                    finishedFile = null
                                    finishedId = null
                                    status = "Local ROM cleared"
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Filled.Close, "Clear local ROM", tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.size(4.dp))
                                Text("Cancel", color = MaterialTheme.colorScheme.onSecondaryContainer, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            item { Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp)) { Column(Modifier.padding(13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("ROM source and staging", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                Text("Pick a local ROM only if you trust it: choose .img, .img.xz or .img.gz files and make sure you have the right file. .img.gz payloads skip recompression and go straight into the DSU pipeline. Once the DSU service accepts it, good luck with the boot!", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            } } }
            item { Text("Select a custom ROM or ROM from your local file or from the download options", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(catalogNote, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    TextButton(
                        enabled = !catalogRefreshing,
                        onClick = {
                            catalogRefreshing = true
                            rebootScope.launch {
                                val result = RomCatalogStore.refresh(context)
                                catalog = RomCatalogStore.load(context)
                                catalogNote = if (result.first) "catalog: remote • ${result.second}" else "catalog: ${result.second}"
                                catalogRefreshing = false
                            }
                        }
                    ) {
                        Text(if (catalogRefreshing) "Refreshing…" else "Refresh ROM list", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                    }
                }
            }
            item {
                // One Material You drawer for the whole catalog: Android icon +
                // rotating chevron + animated expand/collapse of every family.
                val chevronRotation by animateFloatAsState(
                    targetValue = if (catalogExpanded) 180f else 0f,
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    label = "catalogChevron"
                )
                Card(
                    onClick = { catalogExpanded = !catalogExpanded },
                    colors = CardDefaults.cardColors(
                        containerColor = if (catalogExpanded) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    ),
                    shape = RoundedCornerShape(20.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Image(
                            painter = painterResource(R.drawable.ic_android),
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(MaterialTheme.colorScheme.primary)
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("GSI ROM catalog", color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text(
                                "${catalog.size} builds • ${allFamilies.size} ROM families • tap to ${if (catalogExpanded) "collapse" else "expand"}",
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                                fontSize = 11.sp
                            )
                        }
                        Icon(
                            Icons.Filled.KeyboardArrowDown,
                            contentDescription = if (catalogExpanded) "Collapse catalog" else "Expand catalog",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(26.dp).rotate(chevronRotation)
                        )
                    }
                }
            }
            if (catalogExpanded) {
                items(allFamilies.entries.toList(), key = { it.key }) { entry ->
                    val family = entry.key
                    val versions = entry.value
                    val expanded = family in expandedFamilies
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.padding(start = 8.dp)) {
                        Card(
                            onClick = { expandedFamilies = if (expanded) expandedFamilies - family else expandedFamilies + family },
                            enabled = activeId == null && !installing,
                            colors = CardDefaults.cardColors(containerColor = if (versions.any { it == selected }) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(family, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                    Text("${versions.size} version${if (versions.size == 1) "" else "s"} • tap to expand", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                }
                                val familyRotation by animateFloatAsState(
                                    targetValue = if (expanded) 180f else 0f,
                                    animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
                                    label = "familyChevron"
                                )
                                Icon(
                                    Icons.Filled.KeyboardArrowDown,
                                    contentDescription = if (expanded) "Collapse $family" else "Expand $family",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp).rotate(familyRotation)
                                )
                            }
                        }
                        AnimatedVisibility(
                            visible = expanded,
                            enter = fadeIn(tween(200)) + expandVertically(tween(250, easing = FastOutSlowInEasing)),
                            exit = fadeOut(tween(150)) + shrinkVertically(tween(200, easing = FastOutSlowInEasing))
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                versions.forEach { rom ->
                                    Card(
                                        onClick = { if (activeId == null && !installing) { downloadConfirmRom = rom } },
                                        enabled = activeId == null && !installing,
                                        colors = CardDefaults.cardColors(containerColor = if (selected == rom) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = .88f)),
                                        shape = RoundedCornerShape(13.dp),
                                        modifier = Modifier.padding(start = 12.dp)
                                    ) {
                                        Row(Modifier.fillMaxWidth().padding(13.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(rom.version, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                                                Text("${rom.android} • ${rom.architecture}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                                                Text(
                                                    "Source: github.com/" + rom.url.substringAfter("github.com/").substringBefore("/releases"),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontSize = 10.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    "SHA-256: ${rom.sha256}",
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    fontSize = 10.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (selected == rom) Text("Selected build", color = MaterialTheme.colorScheme.tertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                            }
                                            Text(formatBytes(rom.sizeBytes), color = MaterialTheme.colorScheme.primary, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                if (downloadStarted || activeId != null || percent > 0 || finishedFile != null || localUri != null) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer), shape = RoundedCornerShape(18.dp)) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // One gauge for the whole app. -1 means the real total is not
                    // known yet, so both this bar and the notification go
                    // indeterminate instead of freezing on a made-up number.
                    val activePercent = when {
                        installing && installProgress >= 0 -> installProgress
                        savingToFolder && savePercent >= 0 -> savePercent
                        !installing && percent >= 0 -> percent
                        else -> null
                    }
                    val phaseTitle = when {
                        installing -> "DSU installation"
                        savingToFolder -> "Preparing DSU image"
                        else -> "Downloading ROM"
                    }
                    val detailLine = when {
                        installing -> installPhase.ifBlank { status }
                        savingToFolder -> "Saving to ${downloadTreeName ?: "selected folder"} • " +
                            (if (savePercent >= 0) "$savePercent%" else "working…")
                        activeId == null && percent >= 100 -> "Download complete • ${formatBytes(doneBytes)}"
                        else -> downloadProgressText(selected, percent, doneBytes, totalBytes, speed, downloadStalled)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MaterialYouActivityOrb(color = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(phaseTitle, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text(
                                detailLine,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (activePercent != null) {
                            Text(
                                "$activePercent%",
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        }
                    }
                    val animatedFraction by animateFloatAsState(
                        targetValue = ((activePercent ?: 0) / 100f).coerceIn(0f, 1f),
                        animationSpec = tween(durationMillis = 500, easing = LinearEasing),
                        label = "dsuProgress"
                    )
                    ShimmeringProgressBar(
                        fraction = if (activePercent == null) null else animatedFraction,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (downloadStalled && !installing && !savingToFolder) {
                        Text(
                            "No new data for 10+ seconds — the download is still active and will resume automatically.",
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
        if (finishedId != null || localUri != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(if (userdataEnabled) "Userdata: persistent • ${userdataGb.toInt()} GB" else "Userdata: temporary (wiped on reboot)", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                            TextButton(onClick = { showUserdataDialog = true }, enabled = !installing) { Text("Change", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp) }
                        }
                    }
                    if (activeId != null) Button(onClick = {
                        runCatching { manager.remove(activeId!!) }
                        BdsuNotifier.reset(context)
                        forgetActiveDownload()
                        activeId = null; percent = 0; doneBytes = 0; totalBytes = 0; speed = 0; downloadStalled = false
                        status = "Download cancelled and partial file removed"
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) { Text("Cancel download", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
                    if ((finishedId != null || localUri != null) && activeId == null && !installing) Button(onClick = { startInstall() }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) { Text("Install into DSU") }
                    if (installing) Button(onClick = {
                        BdsuCancellation.cancelInstall()
                        status = "Cancelling installation…"
                        installPhase = "Cancelling"
                    }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text("Cancel installation", color = MaterialTheme.colorScheme.onError, fontWeight = FontWeight.Bold)
                    }
                } }
            }
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp)) {
                    Column(Modifier.padding(13.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Device Information", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            TextButton(onClick = { showDebug = !showDebug }) { Text(if (showDebug) "Hide" else "Show", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp) }
                        }
                        if (showDebug) {
                            val runtime = Runtime.getRuntime()
                            val usedMem = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
                            val maxMem = runtime.maxMemory() / (1024 * 1024)
                            val freeMem = runtime.freeMemory() / (1024 * 1024)
                            val debugInfo = buildString {
                                appendLine("--- Device ---")
                                appendLine("Model: ${Build.BRAND} ${Build.MODEL}")
                                appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                                appendLine("ABI: ${Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"}")
                                appendLine("Board: ${Build.BOARD}")
                                appendLine("Hardware: ${Build.HARDWARE}")
                                appendLine("--- Memory ---")
                                appendLine("Used: ${usedMem}MB / ${maxMem}MB")
                                appendLine("Free: ${freeMem}MB")
                                appendLine("--- Privilege ---")
                                appendLine("Backend: ${if (Shell.isRootActive()) "root (su)" else "Shizuku"}")
                                appendLine("Root switch: ${if (Shell.rootEnabled(context)) "on" else "off"}")
                                appendLine("Shizuku status: ${Shell.status(context)}")
                                appendLine("Binder alive: ${runCatching { Shizuku.pingBinder() }.getOrDefault(false)}")
                                appendLine("Permission: ${runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)}")
                                appendLine("--- Storage ---")
                                appendLine("Internal free: ${String.format(Locale.US, "%.1f", profile.freeGb)} GB")
                                sdCardFreeGb?.let { appendLine("SD card free: ${String.format(Locale.US, "%.1f", it)} GB") } ?: appendLine("SD card: not available")
                                appendLine("Treble: ${profile.treble} | A-B: ${profile.ab}")
                                appendLine("--- Download ---")
                                appendLine("Active ID: ${activeId ?: "none"}")
                                appendLine("Finished: ${finishedFile?.let { File(it).name } ?: "none"}")
                                appendLine("Local ROM: ${localName ?: "none"}")
                            }
                            Text(debugInfo, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, lineHeight = 14.sp)
                            // Status lines use the same icon + colour language as the
                            // rest of the app. Only real problems get the error colour,
                            // neutral notes stay quiet with an info glyph.
                            val smallRowFont = 11.sp
                            val smallRowLine = 15.sp
                            val shellReady = Shell.ready()
                            if (shellReady) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_check_circle_24,
                                    tint = MaterialTheme.colorScheme.primary,
                                    text = if (Shell.isRootActive()) "Root shell active — DSU install ready" else "Shizuku ready — DSU install ready",
                                    fontWeight = FontWeight.Medium,
                                    fontSize = smallRowFont,
                                    lineHeight = smallRowLine,
                                    iconSize = 15.dp
                                )
                            } else {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "No active root shell and Shizuku not ready — DSU install will fail",
                                    fontWeight = FontWeight.Medium,
                                    fontSize = smallRowFont,
                                    lineHeight = smallRowLine,
                                    iconSize = 15.dp
                                )
                            }
                            if (!profile.treble) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "Device may not support Treble GSI",
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                            if (!profile.ab) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "Device may not have A/B partitions",
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                            if (profile.freeGb < 5f) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "Low internal storage (${String.format(Locale.US, "%.1f", profile.freeGb)} GB)",
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                            if (usedMem > maxMem * 0.8) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "High memory usage — may cause OOM",
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                            if (Build.VERSION.SDK_INT < 30) {
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_warning_24,
                                    tint = MaterialTheme.colorScheme.error,
                                    text = "Android < 11 may have limited DSU support",
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                            val infoNotes = listOf(
                                "Shell.run may timeout on slow commands",
                                "XZ decompression requires sufficient RAM",
                                "DownloadManager may fail on metered networks",
                                "SD card staging may fail on some devices"
                            )
                            infoNotes.forEach { note ->
                                DeviceInfoRow(
                                    iconRes = R.drawable.ic_info_24,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    text = note,
                                    fontSize = smallRowFont, lineHeight = smallRowLine, iconSize = 15.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (easterEggVisible) {
        // Four taps on the About/version row → the GNU cat appears mid-screen
        // and fades out over 5 seconds. Tap anywhere to dismiss it early.
        val fade = remember { Animatable(1f) }
        LaunchedEffect(Unit) {
            fade.animateTo(0f, tween(durationMillis = 5000))
            easterEggVisible = false
        }
        Box(Modifier.fillMaxSize().clickable { easterEggVisible = false }, contentAlignment = Alignment.Center) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f * fade.value)))
            Image(
                painter = painterResource(R.drawable.easter_egg),
                contentDescription = "bDSU easter egg",
                alpha = fade.value,
                modifier = Modifier.fillMaxWidth(0.82f),
                contentScale = ContentScale.Fit
            )
        }
    }
    }
}

private suspend fun installDsu(context: Context, manager: DownloadManager, id: Long, rom: RomOption, userdataBytes: Long, useSdCard: Boolean, onProgress: (Int, String) -> Unit): String = withContext(Dispatchers.IO) {
    // Defense in depth: re-verify immediately before handing the image to the DSU
    // service, so a file edited or truncated after the download still gets caught.
    if (!rom.hasSha256) return@withContext "Catalog entry for ${rom.family} ${rom.version} has no valid SHA-256; refusing to install"
    if (!Shell.ensureReady(context)) return@withContext "Root or Shizuku is required before DSU installation"
    val downloadsDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
        ?: return@withContext "No writable internal staging storage is available"
    val downloaded = File(downloadsDir, downloadFileName(rom))
    if (!downloaded.exists() || downloaded.length() <= 0L) {
        val pfd = runCatching { manager.openDownloadedFile(id) }.getOrNull()
            ?: return@withContext "Download file not found or corrupted. Please re-download the ROM."
        return@withContext installFromStream(context, ParcelFileDescriptor.AutoCloseInputStream(pfd), downloadFileName(rom), -1L, userdataBytes, useSdCard, onProgress)
    }
    if (rom.sizeBytes > 0L && downloaded.length() != rom.sizeBytes) {
        runCatching { manager.remove(id) }
        runCatching { downloaded.delete() }
        return@withContext "Size mismatch for ${downloaded.name}: expected ${formatBytes(rom.sizeBytes)} but found ${formatBytes(downloaded.length())}. File may be corrupt; please re-download"
    }
    // Read the real uncompressed size from the container metadata (two small
    // seeks). This is what lets the preparation screen show a truthful
    // percentage instead of the old "stuck at 50%" clamp.
    val expectedRaw = when {
        downloaded.name.endsWith(".xz", ignoreCase = true) -> readXzUncompressedSize(downloaded)
        downloaded.name.endsWith(".gz", ignoreCase = true) -> readGzipUncompressedSize(downloaded)
        else -> downloaded.length()
    }
    onProgress(2, "Verifying digests")
    // One disk read, both digests: the catalog uses SHA-256 while some GSI
    // publishers ship plain md5sums — computing both now avoids a second gigabyte
    // read when the publisher checksum is fetched below.
    val digests = withContext(Dispatchers.IO) { computeBothDigests(downloaded) { p -> onProgress(2 + p * 28 / 100, "Verifying digests: $p%") } }
    if (!digests.sha256.equals(rom.sha256, ignoreCase = true)) {
        runCatching { manager.remove(id) }
        runCatching { if (!downloaded.delete()) Log.w("bDSU", "Failed to delete hash-mismatched file: ${downloaded.absolutePath}") }
        return@withContext "SHA-256 mismatch for ${rom.family} ${rom.version}! Deleted corrupt file; please re-download"
    }
    onProgress(32, "SHA-256 verified ${shortSha(rom.sha256)} (catalog)")
    // Ground truth when available: the checksum file the publisher hosts next to
    // the build (sha256/md5). Already hashed above — compare directly. This is
    // best-effort and time-boxed so a slow host cannot stall preparation.
    onProgress(33, "Checking publisher checksum…")
    val published = fetchPublisherChecksum(rom.url, downloaded.name)
    if (published != null) {
        val actual = if (published.algorithm == "MD5") digests.md5 else digests.sha256
        if (!actual.equals(published.hash, ignoreCase = true)) {
            runCatching { manager.remove(id) }
            runCatching { downloaded.delete() }
            return@withContext "${published.algorithm} mismatch vs publisher site! File may be corrupted or tampered; removed"
        }
        onProgress(34, "Checksum verified (${published.algorithm}, publisher site)")
    }
    val userdataArg = dsuUserdataArg(userdataBytes)
    if (downloaded.name.endsWith(".xz", ignoreCase = true)) {
        // Optimized single pass: xz → gzip straight into public Download, so the
        // multi-GB raw .img never has to exist before the documented DSU launch.
        val launched = runCatching {
            val (gzFile, rawSize) = stageDownloadAsGz(downloaded, expectedRaw, onProgress)
            launchDsuFromGzFile(gzFile, rawSize, userdataArg, onProgress)
        }.getOrNull()
        if (launched != null && launched.first) return@withContext "DSU installer started"
        // Fall through to the full pipeline (raw staging + documented + legacy).
        Log.w("bDSU", "Fast xz→gz path failed, falling back: ${launched?.second}")
        // A user cancel is wrapped by runCatching above; stop before starting the
        // expensive fallback pipeline.
        currentCoroutineContext().ensureActive()
    }
    FileInputStream(downloaded).use { input ->
        installFromStream(context, input, downloaded.name, downloaded.length(), userdataBytes, useSdCard, onProgress, expectedRaw)
    }
}

private suspend fun installLocalDsu(context: Context, uri: Uri, imageName: String, userdataBytes: Long, useSdCard: Boolean, onProgress: (Int, String) -> Unit): String = withContext(Dispatchers.IO) {
    val safeName = imageName.ifBlank { "local.img" }
    if (!isSupportedLocalRomName(safeName)) return@withContext "Unsupported local ROM file. Choose an .img, .img.xz or .img.gz file."
    if (!Shell.ensureReady(context)) return@withContext "Root or Shizuku is required before DSU installation"

    val localSize = runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } }.getOrNull() ?: -1L
    val matched = catalogMatchForName(context, safeName)
    var advisory = ""
    if (isBdsuTaggedName(safeName)) {
        // A bDSU-tagged file is one this app exported (or the user deliberately
        // marked). It must map to exactly one catalog build; otherwise we cannot
        // know which SHA-256 to trust and the install is refused.
        if (matched == null) {
            return@withContext "bDSU-tagged file could not be matched to a catalog build. Remove the bDSU marker to install it as an untrusted local ROM."
        }
        if (!matched.hasSha256) {
            return@withContext "Catalog entry for ${matched.family} ${matched.version} has no valid SHA-256; refusing to install bDSU-tagged file"
        }
        if (matched.sizeBytes > 0L && localSize > 0L && localSize != matched.sizeBytes) {
            return@withContext "Size mismatch for bDSU file: expected ${formatBytes(matched.sizeBytes)} but found ${formatBytes(localSize)}. File may be corrupt."
        }
        onProgress(1, "Verifying bDSU file against ${matched.family} catalog SHA-256…")
        val verified = verifySha256(context, uri, matched.sha256) { p ->
            onProgress(1 + p * 3 / 100, "Verifying bDSU SHA-256: $p%")
        }
        if (!verified) {
            return@withContext "SHA-256 mismatch for bDSU-tagged ${matched.family} ${matched.version}. Refusing to install; the file may be corrupted or modified."
        }
        onProgress(4, "bDSU SHA-256 verified ${shortSha(matched.sha256)} (${matched.family})")
        advisory = " • bDSU name verified against ${matched.family} catalog SHA-256"
    } else if (matched != null) {
        // Ordinary local picks remain user-owned and are never checksum-blocked.
        advisory = " • matches catalog build; integrity intentionally not checked"
    }
    val input = context.contentResolver.openInputStream(uri) ?: return@withContext "Cannot open the selected local ROM"
    // The gzip tail is read once and reused by both the fast path and the generic
    // pipeline. ISIZE is exact below 4 GiB; above that it wraps mod 2^32, so it is
    // not a hard upper bound and a wrapped value must not be trusted as the size.
    val gzipRawSize = if (safeName.endsWith(".gz", ignoreCase = true)) {
        readGzipTrailerUncompressedSize(context, uri)
    } else -1L
    // Fast path: an already-gzipped local image can land straight into public Download
    // (one copy pass, no decompress/recompress). The uncompressed size comes from the
    // gzip tail (ISIZE). Falls back to the generic pipeline if anything is off.
    if (safeName.endsWith(".img.gz", ignoreCase = true)) {
        val rawSize = gzipRawSize
        // ISIZE only stores the size modulo 4 GiB, so the fast path is taken only
        // when the value is credible: non-zero, below 4 GiB, not smaller than the
        // compressed file and inside the 64 GB cap. Everything else goes through
        // the generic pipeline, which counts the real decompressed bytes. A
        // >4 GiB payload whose wrapped remainder still looks credible cannot be
        // detected from the trailer alone; the DSU installer validates
        // KEY_SYSTEM_SIZE and rejects the mismatch (fail-closed). This path does
        // not claim to enforce the 64 GB decompression guard.
        val plausible = rawSize > 0L && rawSize < GZIP_ISIZE_MODULUS &&
            (localSize <= 0L || rawSize >= localSize)
        val withinLimit = plausible && rawSize <= maxImageBytes()
        if (rawSize >= 400L * 1024 * 1024 && withinLimit) {
            val userdataArg = dsuUserdataArg(userdataBytes)
            val launched = runCatching {
                onProgress(10, "Copying gzip image for DSU (fast mode)…")
                val gzFile = copyLocalGzToDownload(context, uri, localSize, onProgress)
                    ?: throw IllegalStateException("Could not stage the gzip image in public Download")
                launchDsuFromGzFile(gzFile, rawSize, userdataArg, onProgress)
            }.getOrNull()
            if (launched != null && launched.first) {
                runCatching { input.close() }
                return@withContext "DSU installer started$advisory"
            }
            Log.w("bDSU", "Fast gz path failed, falling back: ${launched?.second}")
            currentCoroutineContext().ensureActive()
        } else if (plausible && !withinLimit) {
            runCatching { input.close() }
            return@withContext imageSizeLimitMessage()
        }
    }
    // Own the stream here: installFromStream can return or throw before
    // prepareImageFile() takes ownership of it, and the content resolver stream
    // would otherwise stay open for the lifetime of the process.
    // Exact uncompressed size when the container exposes it, so the preparation
    // gauge tracks real bytes instead of guessing.
    val expectedRaw = when {
        safeName.endsWith(".xz", ignoreCase = true) -> readXzUncompressedSize(context, uri)
        safeName.endsWith(".gz", ignoreCase = true) -> gzipRawSize
        else -> localSize
    }
    val result = try {
        input.use { owned -> installFromStream(context, owned, safeName, localSize, userdataBytes, useSdCard, onProgress, expectedRaw) }
    } catch (e: CancellationException) {
        runCatching { input.close() }
        throw e
    }
    if (advisory.isNotBlank()) "$result$advisory" else result
}

private suspend fun installFromStream(context: Context, source: java.io.InputStream, imageName: String, sourceSizeBytes: Long, userdataBytes: Long, useSdCard: Boolean, onProgress: (Int, String) -> Unit, expectedRawBytes: Long = -1L): String = withContext(Dispatchers.IO) {
    if (!isSupportedLocalRomName(imageName)) return@withContext "Unsupported image format. Only .img, .img.xz and .img.gz are supported."
    if (!Shell.ensureReady(context)) return@withContext "Root or Shizuku is required before DSU installation"
    // Staged files stay until app re-launch or reboot; DSU install uses them as the
    // source while VerificationActivity copies the image into a fresh system slot.
    try {
        val removable = context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS).filterNotNull().firstOrNull { Environment.isExternalStorageRemovable(it) }
        val internalDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: return@withContext "No writable internal staging storage is available"
        val preferredDir = if (useSdCard && removable != null) removable else internalDir
        val stagedName = normalizedImageName(imageName).ifBlank { "rom.img" }.replace("/", "_")
        val imageFile = File(preferredDir, stagedName)
        runCatching { preferredDir.mkdirs() }
        if (sourceSizeBytes > 0L || expectedRawBytes > 0L) {
            // When the container exposes the exact uncompressed size, reserve just
            // that plus a 512 MB margin. Otherwise use the old conservative
            // multiplier (.xz ~3x, .gz ~2x). Either way a full disk can never
            // wedge the device mid-install.
            val multiplier = if (imageName.endsWith(".xz", ignoreCase = true)) 3 else if (imageName.endsWith(".gz", ignoreCase = true)) 2 else 1
            val required = if (expectedRawBytes > 0L) {
                expectedRawBytes + 536870912L
            } else {
                sourceSizeBytes * multiplier + 536870912L
            }
            val stageFree = runCatching { StatFs(preferredDir.path).availableBytes }.getOrNull() ?: -1L
            if (stageFree >= 0L && stageFree < required) {
                val sdHint = if (!useSdCard && removable != null) {
                    val sdFree = runCatching { StatFs(removable.path).availableBytes }.getOrNull() ?: -1L
                    if (sdFree >= required) " Your SD card has ${formatBytes(sdFree)} free — enable 'Use SD card for DSU staging' and retry." else ""
                } else ""
                return@withContext "Not enough free space for staging: need ~${formatBytes(required)} but only ${formatBytes(stageFree)} is free here.$sdHint"
            }
        }
        val prepared = prepareImageFile(source, imageName, imageFile, expectedRawBytes, onProgress)
        deleteOnRebootStagedFile(prepared)
        val rawSize = prepared.length()
        if (rawSize <= 0L) return@withContext "The selected image is empty"
        val userdataArg = dsuUserdataArg(userdataBytes)
        val firstResult = launchDsuFromStaging(prepared, stagedName, rawSize, userdataArg, onProgress)
        if (firstResult.first) {
            // Sweep only old leftovers; `prepared` is fresh and must stay until
            // VerificationActivity has copied it into the DSU slot.
            cleanupStaleStagedImages(context, keep = prepared)
            return@withContext "DSU installer started"
        }

        // A launch can fail purely because of the identity that staged it (a
        // root-created payload vs one written by Shizuku's uid 2000). If the
        // other backend is ready, retry once through it before giving up.
        var retryError: String? = null
        val originalMode = Shell.switchBackendForRetry(context)
        if (originalMode != null) {
            onProgress(84, "Retrying the DSU launch with ${if (Shell.isRootActive()) "root" else "Shizuku"}…")
            val retryResult = launchDsuFromStaging(prepared, stagedName, rawSize, userdataArg, onProgress)
            if (retryResult.first) {
                cleanupStaleStagedImages(context, keep = prepared)
                return@withContext "DSU installer started"
            }
            retryError = retryResult.second
            // Restore the original backend for any subsequent attempts.
            Shell.setMode(originalMode)
        }

        val shouldFallback = useSdCard && removable != null && isStorageAccessFailure(firstResult.second)
        if (shouldFallback) {
            onProgress(82, "SD staging unavailable; retrying with internal storage")
            val fallbackImage = File(internalDir, stagedName)
            val fallbackTotal = prepared.length().coerceAtLeast(1L)
            val fallbackStartedAt = SystemClock.elapsedRealtime()
            val fallbackSpeed = SpeedMeter()
            prepared.inputStream().use { input ->
                FileOutputStream(fallbackImage).use { output ->
                    val buf = ByteArray(1024 * 1024)
                    var copied = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val r = input.read(buf)
                        if (r < 0) break
                        if (r > 0) {
                            output.write(buf, 0, r)
                            copied += r
                            val pct = (82 + (copied * 8 / fallbackTotal).toInt().coerceIn(0, 8))
                            onProgress(
                                pct,
                                transferLine("Copying staged image to internal storage", copied, fallbackTotal, SystemClock.elapsedRealtime() - fallbackStartedAt, meter = fallbackSpeed)
                            )
                        }
                    }
                }
            }
            deleteOnRebootStagedFile(fallbackImage)
            val fallbackResult = launchDsuFromStaging(fallbackImage, stagedName, rawSize, userdataArg, onProgress)
            if (fallbackResult.first) {
                cleanupStaleStagedImages(context, keep = fallbackImage)
                return@withContext "DSU installer started using internal staging (SD card unavailable)"
            }
            return@withContext "DSU launch failed after SD and internal staging attempts: ${fallbackResult.second}"
        }
        val finalError = if (retryError != null) {
            "DSU launch failed (first: ${firstResult.second}; retry: $retryError)"
        } else {
            "DSU launch failed: ${firstResult.second}"
        }
        finalError
    } catch (e: CancellationException) { throw e
    } catch (e: Exception) { "DSU installation failed: ${e.message}" }
}

// Absolute ceiling: protects the device from a corrupt/hostile stream claiming an impossible decompressed size.
private const val ABSOLUTE_MAX_DECOMPRESSED_SIZE = 64L * 1024 * 1024 * 1024
// gzip ISIZE is a 32-bit field: sizes at or above this wrap around.
private const val GZIP_ISIZE_MODULUS = 4L * 1024 * 1024 * 1024
/**
 * Maximum memory for xz-java in KiB (98304 KiB = 96 MiB). The largest catalog
 * dictionary is 64 MiB, so this leaves 32 MiB of headroom for the decoder's
 * own buffers on a 256 MiB heap without needing `android:largeHeap`. The value
 * is used as `XZ_MAX_MEMORY_KIB * 1024` when passed to `XZInputStream`.
 */
private const val XZ_MAX_MEMORY_KIB = 96 * 1024

private fun maxImageBytes(): Long = ABSOLUTE_MAX_DECOMPRESSED_SIZE

private fun imageSizeLimitMessage(): String =
    "Decompressed image exceeds the 64 GB safety limit."

private suspend fun prepareImageFile(source: java.io.InputStream, imageName: String, imageFile: File, expectedRawBytes: Long, onProgress: (Int, String) -> Unit): File {
    val stageDir = imageFile.parentFile ?: throw IllegalStateException("Staging directory is missing")
    if (!stageDir.exists() && !stageDir.mkdirs()) throw IllegalStateException("Cannot create staging directory: ${stageDir.absolutePath}")
    if (!stageDir.isDirectory || !stageDir.canWrite()) throw IllegalStateException("Staging directory is not writable: ${stageDir.absolutePath}")
    val limitBytes = maxImageBytes()
    if (expectedRawBytes > limitBytes) throw IllegalStateException(imageSizeLimitMessage())
    val isXz = imageName.endsWith(".xz", ignoreCase = true)
    val isGz = imageName.endsWith(".gz", ignoreCase = true)
    val verb = when {
        isXz -> "Decompressing image (xz)"
        isGz -> "Decompressing image (gzip)"
        else -> "Copying image"
    }
    // Exact total when the container metadata provided one. Without it, report an
    // indeterminate gauge and real extracted bytes instead of the old fake clamp.
    val targetBytes = expectedRawBytes.takeIf { it > 0L } ?: -1L
    val knownTotal = targetBytes > 0L
    val startedAt = SystemClock.elapsedRealtime()
    val speedMeter = SpeedMeter()
    onProgress(
        if (knownTotal) 5 else -1,
        if (knownTotal) transferLine(verb, 0L, targetBytes, 0L) else "$verb (total unknown) • 0 MB"
    )
    try {
        source.use { input ->
            val decoded: java.io.InputStream = when {
                isXz -> {
                    // Use memory-limited XZ decompressor to prevent OOM
                    org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(input, 1024 * 1024), XZ_MAX_MEMORY_KIB * 1024)
                }
                isGz -> java.util.zip.GZIPInputStream(java.io.BufferedInputStream(input, 1024 * 1024), 128 * 1024)
                else -> input
            }
            // 1 MB streaming buffers — much faster on flash storage than the old 32 KB.
            decoded.use { stream ->
                java.io.BufferedOutputStream(FileOutputStream(imageFile), 1024 * 1024).use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var total = 0L
                    var lastPercent = 5
                    var lastReportedMb = -1L
                    var read = stream.read(buffer)
                    while (read >= 0) {
                        currentCoroutineContext().ensureActive()
                        if (read > 0) {
                            if (total + read > limitBytes) {
                                throw IllegalStateException(imageSizeLimitMessage())
                            }
                            output.write(buffer, 0, read)
                            total += read
                        }
                        if (knownTotal) {
                            val pct = (5L + total * 50L / targetBytes).toInt().coerceIn(5, 55)
                            if (pct > lastPercent) {
                                onProgress(
                                    pct,
                                    transferLine(verb, total, targetBytes, SystemClock.elapsedRealtime() - startedAt, meter = speedMeter)
                                )
                                lastPercent = pct
                            }
                        } else {
                            val wholeMb = total / (16L * 1024L * 1024L)
                            if (wholeMb != lastReportedMb) {
                                lastReportedMb = wholeMb
                                onProgress(
                                    -1,
                                    transferLine("$verb (total unknown)", total, -1L, SystemClock.elapsedRealtime() - startedAt, meter = speedMeter)
                                )
                            }
                        }
                        read = stream.read(buffer)
                    }
                }
            }
        }
        imageFile.setReadable(true, false)
        onProgress(58, "Image ready: ${formatBytes(imageFile.length())}")
        return imageFile
    } catch (t: Throwable) {
        // Never leave a half-written multi-GB file behind after a failure.
        runCatching { if (imageFile.exists()) imageFile.delete() }
        throw t
    }
}

// Keep every staged image alive until a reboot — DSU install reads it only
// after VerificationActivity, so deleting early breaks the copy into the DSU slot.
private fun deleteOnRebootStagedFile(file: File) = runCatching {
    // The staged payload must survive until the user confirms in the system DSU
    // dialog and the device boots into it. Nothing is deleted here; stale copies
    // are swept by age on the next launch (cleanupStaleStagedImages). The old
    // comment pointed at cleanupStaleTmpGz/cleanupStalePublicGz, but neither ever
    // looked at app-external Downloads, so the raw .img used to stay forever.
    Log.i("bDSU", "Staged for DSU: ${file.absolutePath} (${formatBytes(file.length())})")
}

/** Raw `.img` files in every app-external Downloads directory (internal and SD
 *  card), never `.xz`/`.gz`. `getExternalFilesDirs` is required because SD
 *  staging writes to the removable volume. [minAgeMs] > 0 only returns files at
 *  least that old, so a freshly staged image that DSU may still be copying is
 *  never offered for deletion. */
private fun stagedImageFiles(context: Context, minAgeMs: Long = 0L): List<File> {
    val cutoff = System.currentTimeMillis() - minAgeMs
    return context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS)
        .filterNotNull()
        .flatMap { dir -> dir.listFiles()?.asList().orEmpty() }
        .filter { it.isFile && it.name.endsWith(".img", ignoreCase = true) && (minAgeMs <= 0L || it.lastModified() in 1L until cutoff) }
}

/**
 * Delete raw staging images older than 7 days from every app-external Downloads
 * directory (internal and SD card). `keep` is the image a running install may
 * still hand to the DSU service. The long window leaves a DSU verification
 * dialog the user has not confirmed yet with its image intact across launches.
 * Compressed downloads (.img.xz/.img.gz) are never touched.
 */
private suspend fun cleanupStaleStagedImages(context: Context, keep: File? = null) = withContext(Dispatchers.IO) {
    stagedImageFiles(context, 7L * 24L * 60L * 60L * 1000L).forEach { file ->
        if (file != keep) {
            runCatching { if (file.delete()) Log.i("bDSU", "Removed stale staged image: ${file.name}") }
        }
    }
}

/** Launch the documented DSU VerificationActivity against an existing .img.gz
 *  staged in public Download. The .gz stays on disk for reboot — DSU reads it
 *  only after the user confirms in the system dialog. */
@Suppress("DEPRECATION")
private suspend fun launchDsuFromGzFile(gzFile: File, rawSize: Long, userdataArg: String, onProgress: (Int, String) -> Unit, dsuSlot: String = newDsuSlot()): Pair<Boolean, String> {
    if (!Shell.ready()) return false to "Root or Shizuku is required before DSU installation"
    val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
    val fileUri = "file://${gzFile.absolutePath}"
    // Snapshot gsid props BEFORE the am start so we can detect a real transition
    // instead of trusting a stale "true" from a previous successful install.
    val preState = Shell.run("getprop gsid.image_installed; getprop ro.gsid.image_running")
    val preInstalled = preState.contains("true", ignoreCase = true)
    // Baseline of earlier read failures for this exact file name, so a stale log
    // line from a previous attempt is never mistaken for this launch failing.
    val preReadFailures = payloadReadFailures(gzFile.name)
    // Never reuse the OEM's default "dsu" slot. A failed install can leave an
    // unreadable /metadata/gsi/dsu/dsu/lp_metadata file behind; gsid then keeps
    // failing every later attempt with "Invalid partition metadata header table
    // size". A fresh slot gets a fresh metadata directory and avoids that trap.
    val command = "set -eu; test -s ${quote(gzFile.absolutePath)}; chmod 644 ${quote(gzFile.absolutePath)} 2>/dev/null || true; chown system:system ${quote(gzFile.absolutePath)} 2>/dev/null || true; am start-activity --user 0 -n com.android.dynsystem/com.android.dynsystem.VerificationActivity -a android.os.image.action.START_INSTALL -d ${quote(fileUri)} --el KEY_SYSTEM_SIZE $rawSize $userdataArg --es KEY_DSU_SLOT ${quote(dsuSlot)}"
    val result = Shell.run(command)
    val success = isAmLaunchSuccess(result)
    if (success) {
        // `am` only starts VerificationActivity; com.android.dynsystem then opens
        // the payload itself (gsid never sees the path) and can reject it about
        // 0.1 s later. Detect only a NEW read failure that names this payload, so
        // a launch the system accepted is never turned into a failure.
        val confirmed = confirmDsuLaunchStarted(gzFile, preInstalled, preReadFailures)
        if (!confirmed.first) {
            // Keep the validated package: a retry through the other backend can
            // reuse it instead of spending another 5–15 minutes recompressing.
            Log.w("bDSU", "DSU service rejected the staged image: ${confirmed.second}")
            return false to "DSU service could not read the image: ${confirmed.second}"
        }
        deleteOnRebootStagedFile(gzFile)
        onProgress(100, "DSU installer started (slot $dsuSlot)")
    }
    return success to if (success) "DSU installer started via $fileUri (slot $dsuSlot)" else result
}

/** Count log lines showing THIS payload failing to be opened. The read happens
 *  in com.android.dynsystem (`InstallationAsyncTask`, uid 1000), not in gsid, so
 *  gsid's log can never explain a rejection. Counting against a pre-launch
 *  baseline keeps a stale failure (same deterministic file name) from aborting a
 *  later attempt. If logcat is unreadable the count is 0 and the check is a
 *  no-op, which is the safe direction. */
private suspend fun payloadReadFailures(name: String): Int = runCatching {
    if (name.isBlank()) return@runCatching 0
    val quoted = name.replace("'", "'\\''")
    val out = Shell.run(
        "logcat -d -t 500 2>/dev/null | grep -F '$quoted' | grep -c -i -E 'EACCES|permission denied|open failed|FileNotFound|no such file' | tail -1"
    )
    out.substringAfter(']').trim().toIntOrNull() ?: 0
}.getOrDefault(0)

/** Give the DSU app a moment after `am` exits 0. The failure this code can cause
 *  (a payload it cannot open) is logged within ~0.1 s, so 1.5 s of polling is
 *  plenty. Anything else is treated as started, because progress belongs to the
 *  system notification and bDSU must not block a multi-minute copy.
 *  Requires a pre-launch snapshot so only a FALSE->TRUE prop transition counts. */
private suspend fun confirmDsuLaunchStarted(gzFile: File, preInstalled: Boolean, preReadFailures: Int): Pair<Boolean, String> = withContext(Dispatchers.IO) {
    val name = gzFile.name.replace("'", "'\\''")
    val deadline = SystemClock.elapsedRealtime() + 1500L
    while (SystemClock.elapsedRealtime() < deadline) {
        delay(300L)
        val state = Shell.run("getprop gsid.image_installed; getprop ro.gsid.image_running")
        val postInstalled = state.contains("true", ignoreCase = true)
        // Only trust the props if we saw a FALSE->TRUE transition. A stale TRUE
        // from a prior install in the same boot must not count as success.
        if (postInstalled && (!preInstalled || state.contains("ro.gsid.image_running=true", ignoreCase = true))) {
            return@withContext true to ""
        }
        if (payloadReadFailures(gzFile.name) > preReadFailures) {
            val log = Shell.run(
                "logcat -d -t 500 2>/dev/null | grep -F '$name' | grep -i -E 'EACCES|permission denied|open failed|FileNotFound|no such file' | tail -1"
            )
            val body = log.substringAfter(']').trim()
            return@withContext false to body.ifBlank { "the DSU service could not open ${gzFile.name}" }
        }
    }
    true to ""
}

/** A unique, filesystem-safe DSU slot for one install. The default "dsu" slot
 *  is shared by every DSU app and is exactly where broken OEM metadata tends to
 *  accumulate, so bDSU deliberately installs into its own slot instead. */
private fun newDsuSlot(): String = "bdsu" + System.currentTimeMillis().toString(16)

/** DSU always creates a writable userdata image. Passing the AOSP 2 GiB
 *  default explicitly prevents Samsung/OEM builds from silently substituting a
 *  24 GiB image, which can make partition creation fail on a nearly full disk.
 *  A user-selected 3 GiB+ value still wins. */
private fun dsuUserdataArg(userdataBytes: Long): String {
    val size = if (userdataBytes >= 3L * 1073741824L) userdataBytes else 2L * 1073741824L
    return "--el KEY_USERDATA_SIZE $size"
}

/** Remove dsu-stage-*.img.gz payloads from public Download that are older than six
 *  hours. Recent files may belong to an install the user has not confirmed yet,
 *  so they are left alone. The shell path works under scoped storage; the app
 *  side fallback handles devices where the app can still list Download. */
@Suppress("DEPRECATION")
private suspend fun cleanupStalePublicGz(publicDownload: File) {
    runCatching {
        val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
        Shell.run(
            "find ${quote(publicDownload.absolutePath)} -maxdepth 1 -name 'dsu-stage-*.img.gz' -mmin +360 -delete 2>/dev/null || true"
        )
    }
    runCatching {
        val cutoff = System.currentTimeMillis() - 6L * 60L * 60L * 1000L
        publicDownload.listFiles()
            ?.filter { it.isFile && it.name.startsWith("dsu-stage-") && it.name.endsWith(".img.gz") && it.lastModified() in 1L until cutoff }
            ?.forEach { runCatching { it.delete() } }
    }
}

/** gzip stores the uncompressed size in the last 4 bytes (ISIZE, little endian,
 *  mod 4 GiB). Values below 4 GiB are exact; sizes at or above 4 GiB wrap and are
 *  returned as the wrapped remainder (never -1 merely for wrapping), so the
 *  generic streaming pipeline re-checks the real decompressed byte count.
 *  Returns -1 only when the file cannot be sought (e.g. a remote provider). */
private fun readGzipTrailerUncompressedSize(context: Context, uri: Uri): Long = runCatching {
    context.contentResolver.openFileDescriptor(uri, "r")?.use outer@{ pfd ->
        FileInputStream(pfd.fileDescriptor).use { fis ->
            val ch = fis.channel
            val size = ch.size()
            if (size < 18) return@outer -1L
            ch.position(size - 4)
            val tail = java.nio.ByteBuffer.allocate(4)
            while (tail.hasRemaining() && ch.read(tail) > 0) { }
            tail.flip()
            if (tail.remaining() < 4) -1L
            else (tail.order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL)
        }
    } ?: -1L
}.getOrDefault(-1L)

/** Read the exact uncompressed size from a content:// .xz document without
 *  decompressing it. Returns -1 for providers that cannot seek. */
private fun readXzUncompressedSize(context: Context, uri: Uri): Long = runCatching {
    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
        FileInputStream(pfd.fileDescriptor).use { fis ->
            val channel = fis.channel
            readXzUncompressedSize(channel, channel.size())
        }
    } ?: -1L
}.getOrDefault(-1L)

/**
 * Fast path for a local `.img.gz`: stream the compressed file straight into
 * public Download through the root/Shizuku shell, then hand that path to the DSU
 * service. No decompression and no recompression — a 1 GB gzip copies in one
 * I/O pass instead of two CPU-heavy passes.
 *
 * The app cannot write public Download under scoped storage (targetSdk 34), but
 * the shell can, and the DSU app (uid 1000) can read the FUSE mount there.
 * /data/local/tmp must not be used: it is shell_data_file, which sepolicy
 * forbids system_app from reading.
 */
@Suppress("DEPRECATION")
private suspend fun copyLocalGzToDownload(
    context: Context,
    uri: Uri,
    sourceSize: Long,
    onProgress: (Int, String) -> Unit
): File? = withContext(Dispatchers.IO) {
    val publicDownload = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
        ?: return@withContext null
    cleanupStalePublicGz(publicDownload)
    cleanupStaleTmpGz()
    val dest = File(publicDownload, "dsu-stage-${System.nanoTime()}.img.gz")
    val input = context.contentResolver.openInputStream(uri) ?: return@withContext null
    val startedAt = SystemClock.elapsedRealtime()
    val speedMeter = SpeedMeter()
    val ok = try {
        input.use { stream ->
            Shell.copyToFile(stream, dest.absolutePath) { done ->
                if (sourceSize > 0L) {
                    onProgress(
                        10 + (done * 45 / sourceSize).toInt().coerceIn(0, 45),
                        transferLine(
                            "Copying gzip image for DSU (fast mode)",
                            done,
                            sourceSize,
                            SystemClock.elapsedRealtime() - startedAt,
                            meter = speedMeter
                        )
                    )
                } else {
                    onProgress(
                        -1,
                        "Copying gzip image for DSU (fast mode) • ${formatProgressBytes(done)}"
                    )
                }
            }
        }
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            runCatching { Shell.run("rm -f '${dest.absolutePath.replace("'", "'\\''")}'") }
        }
        throw e
    }
    if (ok) dest else {
        withContext(NonCancellable) {
            runCatching { Shell.run("rm -f '${dest.absolutePath.replace("'", "'\\''")}'") }
        }
        null
    }
}

/** GZIP with a 1 MB buffer and the fastest deflate level. DSU accepts any valid
 *  gzip stream, and level 1 is several times faster than the default level 6 on
 *  the multi-GB images this app handles. */
private class FastGzipOutputStream(out: java.io.OutputStream) :
    java.util.zip.GZIPOutputStream(out, 1024 * 1024) {
    init {
        def.setLevel(java.util.zip.Deflater.BEST_SPEED)
    }
}

/** Single-pass xz → gzip into public Download: never materializes the multi-GB raw
 *  .img on disk. Returns the gz file plus the counted uncompressed size. The same
 *  64 GB decompressed-size safety limit as [prepareImageFile] applies here, otherwise this
 *  fast path would bypass the size guard.
 *
 *  [expectedRawBytes] comes from the XZ index when available, which makes the
 *  gauge exact. If it is -1 the caller gets indeterminate progress instead of a
 *  fabricated percentage. */
@Suppress("DEPRECATION")
private suspend fun stageDownloadAsGz(srcFile: File, expectedRawBytes: Long, onProgress: (Int, String) -> Unit): Pair<File, Long> = withContext(Dispatchers.IO) {
    val limitBytes = maxImageBytes()
    if (expectedRawBytes > limitBytes) throw IllegalStateException(imageSizeLimitMessage())
    val exact = expectedRawBytes > 0L
    val targetBytes = if (exact) expectedRawBytes else (srcFile.length() * 3L).coerceIn(1L, limitBytes)
    // The gzip stream is written straight into public Download through the shell,
    // so the free-space check targets the FUSE volume the payload will live on.
    // The app cannot write public Download under scoped storage, but it can still
    // statfs it, and the shell can create the file there.
    val publicDownload = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
        ?: throw IllegalStateException("Public Download directory is unavailable")
    val requiredBytes = targetBytes / 4L * 3L + 134217728L
    val freeBytes = runCatching { StatFs(publicDownload.path).availableBytes }.getOrNull()
    if (freeBytes != null && freeBytes < requiredBytes) {
        throw IllegalStateException(
            "Not enough free space for the DSU package: need ~${formatBytes(requiredBytes)} but only ${formatBytes(freeBytes)} is free"
        )
    }
    cleanupStalePublicGz(publicDownload)
    cleanupStaleTmpGz()
    val gzPath = File(publicDownload, "dsu-stage-${System.nanoTime()}.img.gz").absolutePath
    val sink = Shell.openSink(gzPath) ?: throw IllegalStateException("Could not open the DSU staging pipe")
    val startedAt = SystemClock.elapsedRealtime()
    val speedMeter = SpeedMeter()
    onProgress(
        if (exact) 5 else -1,
        transferLine(
            if (exact) "Preparing DSU package (fast mode)" else "Preparing DSU package (fast mode, estimated)",
            0L,
            targetBytes,
            0L,
            estimated = !exact
        )
    )
    var total = 0L
    try {
        org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(FileInputStream(srcFile), 1024 * 1024), XZ_MAX_MEMORY_KIB * 1024).use { inp ->
            FastGzipOutputStream(java.io.BufferedOutputStream(sink.output, 1024 * 1024)).use { out ->
                val buffer = ByteArray(1024 * 1024)
                var lastPercent = 5
                var lastReportedMb = -1L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = inp.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        if (total + read > limitBytes) throw IllegalStateException(imageSizeLimitMessage())
                        out.write(buffer, 0, read)
                        total += read
                    }
                    if (exact) {
                        val pct = (5L + total * 85L / targetBytes).toInt().coerceIn(5, 90)
                        if (pct > lastPercent) {
                            lastPercent = pct
                            onProgress(
                                pct,
                                transferLine(
                                    "Repackaging for DSU (fast mode)",
                                    total,
                                    targetBytes,
                                    SystemClock.elapsedRealtime() - startedAt,
                                    meter = speedMeter
                                )
                            )
                        }
                    } else {
                        val wholeMb = total / (32L * 1024L * 1024L)
                        if (wholeMb != lastReportedMb) {
                            lastReportedMb = wholeMb
                            onProgress(
                                -1,
                                transferLine(
                                    "Repackaging for DSU (fast mode, estimated)",
                                    total,
                                    targetBytes,
                                    SystemClock.elapsedRealtime() - startedAt,
                                    estimated = true,
                                    meter = speedMeter
                                )
                            )
                        }
                    }
                }
            }
        }
        if (total <= 0L) throw IllegalStateException("Image decompression produced no data")
        if (!sink.finish()) throw IllegalStateException("DSU package could not be written")
    } catch (t: Throwable) {
        sink.abort()
        withContext(NonCancellable) {
            runCatching { Shell.run("rm -f '${gzPath.replace("'", "'\\''")}'") }
        }
        throw t
    }
    val gzFile = File(gzPath)
    val gzSize = Regex("\\[exit=0\\]\\s*(\\d+)")
        .find(Shell.run("stat -c %s '${gzPath.replace("'", "'\\''")}'"))
        ?.groupValues?.get(1)?.toLongOrNull() ?: -1L
    onProgress(92, "DSU package ready: ${if (gzSize > 0L) formatBytes(gzSize) else "?"} (${formatBytes(total)} image)")
    gzFile to total
}

/**
 * AOSP-documented DSU flow (https://source.android.com/docs/core/ota/dynamic-system-updates):
 * gzip the staged image into the user-visible Download directory and launch the
 * explicit VerificationActivity component. Public Download is the only location
 * the DSU app (uid 1000, system_app) is allowed to read; /data/local/tmp is
 * shell_data_file and is blocked by an explicit sepolicy neverallow. Returns
 * success=false without touching the staged file when anything is missing so the
 * caller can fall back to legacy.
 */
@Suppress("DEPRECATION")
private suspend fun launchDsuDocumentedFlow(imageFile: File, stagedName: String, rawSize: Long, userdataArg: String, onProgress: (Int, String) -> Unit, dsuSlot: String = newDsuSlot()): Pair<Boolean, String> {
    if (!Shell.ready()) return false to "Root or Shizuku is required before DSU installation"
    val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
    // The payload must live in public Download. com.android.dynsystem declares
    // android:sharedUserId="android.uid.system", so its InstallationAsyncTask runs
    // in the system_app SELinux domain. AOSP sepolicy contains
    //   neverallow system_app shell_data_file:file { open read ioctl lock };
    //   neverallow system_app shell_data_file:dir { no_w_dir_perms open search read };
    // and /data/local/tmp is labeled shell_data_file. Staging the image there
    // (1.6.0) makes openStream() fail with EACCES ~0.1 s into the install, which
    // is exactly the "install failed" regression. Public Download sits on the
    // FUSE mount, which app.te lets every appdomain (system_app included) read,
    // and it is the location AOSP's own DSU instructions use.
    val publicDownload = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
        ?: return false to "Public Download directory is unavailable"
    val gzDir = publicDownload
    Shell.run("mkdir -p ${quote(gzDir.absolutePath)}")
    // Free-space probe runs through the shell so root and Shizuku take the same
    // path. If df output cannot be parsed the check is skipped rather than
    // blocking every install on a cosmetic parse failure.
    var free = 0L
    runCatching {
        val df = Shell.run("df -k ${quote(gzDir.absolutePath)} 2>/dev/null | tail -1")
        Regex("\\[exit=0\\]\\s*(.*)").find(df)?.groupValues?.get(1)
            ?.trim()?.split(Regex("\\s+"))?.getOrNull(3)?.toLongOrNull()?.let { free = it * 1024L }
    }
    // gzip -1 output is typically 60-80% of the raw image; reserve 75% + 64 MB.
    val required = rawSize / 4L * 3L + 67108864L
    if (free > 0L && free < required) return false to "Not enough free space for the compressed image (need ~${formatBytes(required)}, have ${formatBytes(free)})"
    // Sweep old staging payloads from both locations: /data/local/tmp holds
    // leftovers from 1.6.0, and public Download is where 1.6.1 stages.
    cleanupStalePublicGz(publicDownload)
    cleanupStaleTmpGz()
    val gzName = ("dsu-stage-" + stagedName.removeSuffix(".img") + ".img.gz").replace("/", "_")
    val gzFile = File(gzDir, gzName)
    // DSU optimisation: if a previous attempt already produced a valid package
    // for this exact image (user dismissed the installer, slot was busy, …),
    // reuse it instead of spending another 5-15 minutes recompressing multi-GB
    // data. `gzip -t` walks the file without re-encoding, so a truncated or
    // half-written package is rejected and removed before we start over.
    runCatching {
        val existingSize = Regex("\\[exit=0\\]\\s*(\\d+)")
            .find(Shell.run("stat -c %s ${quote(gzFile.absolutePath)} 2>/dev/null || echo 0"))
            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        if (existingSize > 0L) {
            val intact = Shell.run("gzip -t ${quote(gzFile.absolutePath)} >/dev/null 2>&1 && echo BDSOK || echo BDSBAD").contains("BDSOK")
            if (intact) {
                onProgress(88, "Reusing the DSU package already staged…")
                val reused = launchDsuFromGzFile(gzFile, rawSize, userdataArg, onProgress, dsuSlot)
                if (reused.first) return reused
                // The package is valid, so recompressing would produce identical
                // bytes; hand the failure to the caller's backend retry instead.
                onProgress(78, "Staged DSU package was rejected; trying legacy launch")
                return reused
            }
            Shell.run("rm -f ${quote(gzFile.absolutePath)}")
        }
    }
    onProgress(62, "Compressing image for DSU installer (fast mode)…")
    val compressed = compressToStagedGzWithProgress(imageFile, gzFile, rawSize, onProgress)
    if (!compressed.first) {
        runCatching { Shell.run("rm -f ${quote(gzFile.absolutePath)}") }
        onProgress(78, "Documented DSU flow failed; trying legacy launch")
        return false to compressed.second
    }
    // Verify the finished package and make it world-readable before the system
    // service opens it. `gzip -t` walks the whole stream without re-encoding, so
    // a package killed mid-write is caught here instead of failing inside gsid.
    val integrity = Shell.run(
        "test -s ${quote(gzFile.absolutePath)} && gzip -t ${quote(gzFile.absolutePath)} >/dev/null 2>&1 && echo BDSOK || echo BDSBAD"
    )
    if (!integrity.contains("BDSOK")) {
        runCatching { Shell.run("rm -f ${quote(gzFile.absolutePath)}") }
        onProgress(78, "The compressed DSU package was incomplete; trying legacy launch")
        return false to "gzip package failed integrity check (${integrity.trim()})"
    }
    Shell.run("chmod 644 ${quote(gzFile.absolutePath)} 2>/dev/null || true")
    // A file written through `su` inherits root's umask, so it can come out as
    // 0600 even after the fast path. chmod 644 above makes it readable by uid
    // 1000; handing it to system:system additionally helps on OEM builds that
    // enforce DAC ownership before SELinux. Both are best-effort: on FUSE a
    // chown from shell is rejected and the 0644 mode is what actually matters.
    if (Shell.isRootActive()) Shell.run("chown system:system ${quote(gzFile.absolutePath)} 2>/dev/null || true")
    val launched = launchDsuFromGzFile(gzFile, rawSize, userdataArg, onProgress, dsuSlot)
    if (launched.first) return launched
    onProgress(78, "Documented DSU flow failed; trying legacy launch")
    return launched
}

/** Remove old dsu-stage-*.img.gz files from /data/local/tmp (never today's payload). */
private suspend fun cleanupStaleTmpGz() {
    runCatching {
        Shell.run("find /data/local/tmp -maxdepth 1 -name 'dsu-stage-*.img.gz' -mmin +360 -delete 2>/dev/null || true")
    }
}

/**
 * Run the native `gzip -1` compression in a Shizuku shell and poll the output
 * file size while it works. Android has no `pv`, but `stat` is enough to show
 * live MB/s, remaining bytes (estimated from the usual 75% ratio) and an ETA.
 * Launching gzip in the background also lets cancellation kill it instead of
 * leaving a half-written .img.gz behind.
 */
@Suppress("UNREACHABLE_CODE")
private suspend fun compressToStagedGzWithProgress(
    imageFile: File,
    gzFile: File,
    rawSize: Long,
    onProgress: (Int, String) -> Unit
): Pair<Boolean, String> = withContext(Dispatchers.IO) {
    val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
    val token = "bdsu-gzip-${System.nanoTime()}"
    val exitFile = "/data/local/tmp/$token.exit"
    val logFile = "/data/local/tmp/$token.log"
    val startedAt = SystemClock.elapsedRealtime()
    val deadline = startedAt + 45L * 60L * 1000L
    val startCommand = "set -eu; SRC=${quote(imageFile.absolutePath)}; DST=${quote(gzFile.absolutePath)}; test -s \"\$SRC\"; " +
        "command -v gzip >/dev/null 2>&1 || exit 10; rm -f ${quote(exitFile)} ${quote(logFile)}; " +
        // setsid detaches gzip into its own session so a `su` shell that exits
        // right after `echo $!` cannot take the compressor down with it (that
        // killed the payload mid-write in Root mode). Fall back to nohup where
        // setsid is missing, then to a plain subshell.
        "if command -v setsid >/dev/null 2>&1; then DETACH='setsid -w'; elif command -v nohup >/dev/null 2>&1; then DETACH=nohup; else DETACH=; fi; " +
        // The trailing redirection is essential: without it the background
        // subshell inherits Shell.run's stdout pipe and keeps it open until
        // gzip finishes, so the "background" start call would block.
        "( \$DETACH gzip -1 -c \"\$SRC\" > \"\$DST\" 2>${quote(logFile)}; echo \$? > ${quote(exitFile)} ) >/dev/null 2>&1 & echo \$!"
    val started = Shell.run(startCommand)
    if (started.contains("[exit=10]")) return@withContext false to "gzip command not found on this device"
    val pid = Regex("\\[exit=0\\]\\s*(\\d+)").find(started)?.groupValues?.get(1)?.toLongOrNull()
    if (pid == null) return@withContext false to "gzip could not start: $started"
    // gzip -1 output is usually 60-80% of the raw image. The readout is marked
    // with "~" and replaced by the real size when the process finishes.
    val estimatedTotal = (rawSize / 4L * 3L).coerceAtLeast(1L)
    val speedMeter = SpeedMeter()
    var keepOutput = false
    try {
        while (true) {
            delay(1000L)
            currentCoroutineContext().ensureActive()
            val now = SystemClock.elapsedRealtime()
            if (now >= deadline) {
                runCatching { Shell.run("kill $pid 2>/dev/null") }
                return@withContext false to "gzip timed out after 45 minutes"
            }
            val sizeResult = Shell.run("stat -c %s ${quote(gzFile.absolutePath)} 2>/dev/null || echo 0")
            val outSize = Regex("\\[exit=0\\]\\s*(\\d+)").find(sizeResult)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            val pct = (62 + (outSize * 30L / estimatedTotal).toInt().coerceIn(0, 30))
            onProgress(
                pct,
                transferLine(
                    "Compressing image for DSU installer (fast mode)",
                    outSize,
                    estimatedTotal,
                    (now - startedAt).coerceAtLeast(1L),
                    estimated = true,
                    meter = speedMeter
                )
            )
            val exitResult = Shell.run("cat ${quote(exitFile)} 2>/dev/null || true")
            val exitCode = Regex("\\[exit=0\\]\\s*(\\d+)").find(exitResult)?.groupValues?.get(1)?.toIntOrNull()
            if (exitCode != null) {
                // The app may not be allowed to stat a file created by the shell
                // in public Download (scoped storage), so use the size obtained
                // through the shell, with one final stat as a fallback.
                val finalSize = if (outSize > 0L) outSize else {
                    val stat = Shell.run("stat -c %s ${quote(gzFile.absolutePath)} 2>/dev/null || echo 0")
                    Regex("\\[exit=0\\]\\s*(\\d+)").find(stat)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                }
                if (exitCode == 0 && finalSize > 0L) {
                    keepOutput = true
                    onProgress(92, "DSU package ready: ${formatBytes(finalSize)} (${formatBytes(rawSize)} image)")
                    return@withContext true to "ok"
                }
                val log = Shell.run("cat ${quote(logFile)} 2>/dev/null || true")
                return@withContext false to "gzip exit=$exitCode ${log.take(400)}"
            }
            val alive = Shell.run("kill -0 $pid 2>/dev/null && echo alive || echo dead")
            if (alive.contains("dead")) {
                delay(250L)
                val finalExit = Shell.run("cat ${quote(exitFile)} 2>/dev/null || true")
                val code = Regex("\\[exit=0\\]\\s*(\\d+)").find(finalExit)?.groupValues?.get(1)?.toIntOrNull()
                if (code == 0 && outSize > 0L) {
                    keepOutput = true
                    onProgress(92, "DSU package ready: ${formatBytes(outSize)} (${formatBytes(rawSize)} image)")
                    return@withContext true to "ok"
                }
                if (code != null) {
                    val log = Shell.run("cat ${quote(logFile)} 2>/dev/null || true")
                    return@withContext false to "gzip exit=$code ${log.take(400)}"
                }
                return@withContext false to "gzip process ended without an exit code"
            }
        }
    } catch (e: CancellationException) {
        withContext(NonCancellable) {
            runCatching { Shell.run("kill $pid 2>/dev/null") }
            if (!keepOutput) runCatching { Shell.run("rm -f ${quote(gzFile.absolutePath)}") }
        }
        throw e
    } finally {
        // A cancelled coroutine cannot call Shell.run directly, so cleanup uses
        // NonCancellable. On success keepOutput is true and only the scratch
        // files are removed; on failure/cancel the partial .img.gz goes too.
        withContext(NonCancellable) {
            val removeGz = if (keepOutput) "" else " ${quote(gzFile.absolutePath)}"
            runCatching { Shell.run("rm -f ${quote(exitFile)} ${quote(logFile)}$removeGz") }
        }
    }
    return@withContext false to "gzip polling stopped unexpectedly"
}

private suspend fun launchDsuFromStaging(imageFile: File, stagedName: String, rawSize: Long, userdataArg: String, onProgress: (Int, String) -> Unit): Pair<Boolean, String> {
    val dsuSlot = newDsuSlot()
    val documented = launchDsuDocumentedFlow(imageFile, stagedName, rawSize, userdataArg, onProgress, dsuSlot)
    if (documented.first) return documented
    val stageDir = imageFile.parentFile ?: return false to "Staging directory is missing"
    if (!stageDir.exists() && !stageDir.mkdirs()) return false to "Cannot create staging directory: ${stageDir.absolutePath}"
    val quote = { value: String -> "'" + value.replace("'", "'\\''") + "'" }
    val imgPath = imageFile.absolutePath
    val fileUri = Uri.fromFile(imageFile).toString()
    // Snapshot gsid props BEFORE the am start (same as documented flow).
    val preState = Shell.run("getprop gsid.image_installed; getprop ro.gsid.image_running")
    val preInstalled = preState.contains("true", ignoreCase = true)
    val preReadFailures = payloadReadFailures(imageFile.name)
    val command = "set -eu; DIR=${quote(stageDir.absolutePath)}; mkdir -p \"\$DIR\"; IMG=${quote(imgPath)}; test -s \"\$IMG\"; chmod 644 \"\$IMG\" 2>/dev/null || true; am start-activity --user 0 -a android.os.image.action.START_INSTALL -d ${quote(fileUri)} --el KEY_SYSTEM_SIZE $rawSize $userdataArg --es KEY_DSU_SLOT ${quote(dsuSlot)}"
    onProgress(78, "Documented DSU flow unavailable; trying legacy DSU launch")
    val result = Shell.run(command)
    val success = isAmLaunchSuccess(result)
    if (success) {
        val confirmed = confirmDsuLaunchStarted(imageFile, preInstalled, preReadFailures)
        if (!confirmed.first) {
            return false to "Legacy DSU service could not read the image: ${confirmed.second}"
        }
    }
    val errorMsg = result.lowercase(Locale.US)
    val hint = when {
        errorMsg.contains("not found") || errorMsg.contains("unknown command") -> " Hint: DSU service not available on this device."
        errorMsg.contains("permission denied") && Shell.isRootActive() -> " Hint: the DSU service could not read the staged image. Enable Shizuku and retry if this persists."
        errorMsg.contains("permission denied") -> " Hint: Shizuku permission was revoked. Please re-grant permission in Shizuku."
        errorMsg.contains("securityexception") -> " Hint: Security restriction on this device."
        else -> ""
    }
    val finalMsg = if (success) "DSU installer started (legacy path)" else "DSU installer error: ${result.substringAfter("]").trim()}$hint"
    onProgress(if (success) 100 else 90, finalMsg)
    return success to "Legacy launch: $result | Documented flow failed first: ${documented.second}"
}

/**
 * `am start-activity` sometimes exits 0 while printing an error (for example an
 * unresolved component or a security exception). Treat those strings as a
 * failure so the caller can try the legacy intent instead of telling the user
 * the installer started when it did not.
 */
private fun isAmLaunchSuccess(result: String): Boolean {
    if (!result.contains("[exit=0]")) return false
    val lower = result.lowercase(Locale.US)
    return !lower.contains("error:") &&
        !lower.contains("exception") &&
        !lower.contains("unable to resolve intent") &&
        !lower.contains("does not exist")
}

private fun isStorageAccessFailure(result: String): Boolean {
    val lower = result.lowercase(Locale.US)
    return lower.contains("no such file or directory") || lower.contains("permission denied") || lower.contains("read-only file system") || lower.contains("can't create") || lower.contains("cannot create")
}

private fun isAllowedRomUrl(url: String): Boolean = runCatching {
    val uri = Uri.parse(url)
    uri.scheme.equals("https", true) && uri.host.equals("github.com", true) && (uri.path ?: "").contains("/releases/download/")
}.getOrDefault(false)

private fun isValidSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

private fun shortSha(sha256: String): String =
    if (isValidSha256Hex(sha256)) sha256.take(12) + "…" else "unavailable"

private data class FileDigests(val sha256: String, val md5: String)

/** One pass over the file, both digests. Constant memory, 1 MB buffers. */
private suspend fun computeBothDigests(file: File, onProgress: ((Int) -> Unit)? = null): FileDigests = withContext(Dispatchers.IO) {
    val sha = java.security.MessageDigest.getInstance("SHA-256")
    val md5 = java.security.MessageDigest.getInstance("MD5")
    val total = file.length().coerceAtLeast(1L)
    var done = 0L
    var lastReported = -1
    FileInputStream(file).use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) { sha.update(buffer, 0, read); md5.update(buffer, 0, read) }
            done += read
            val pct = (done * 100 / total).toInt().coerceIn(0, 100)
            if (pct != lastReported) { lastReported = pct; onProgress?.invoke(pct) }
        }
    }
    FileDigests(bytesToHex(sha.digest()), bytesToHex(md5.digest()))
}

private fun describeDownloadReason(reason: Int): String = when (reason) {
    DownloadManager.ERROR_INSUFFICIENT_SPACE -> "insufficient storage space"
    DownloadManager.ERROR_DEVICE_NOT_FOUND -> "storage device not found"
    DownloadManager.ERROR_CANNOT_RESUME -> "cannot resume the transfer"
    DownloadManager.ERROR_FILE_ERROR -> "file system error"
    DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "file already exists"
    DownloadManager.ERROR_HTTP_DATA_ERROR -> "HTTP data error"
    DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "too many redirects"
    DownloadManager.ERROR_UNHANDLED_HTTP_CODE -> "unexpected HTTP response"
    else -> "reason code $reason"
}

/** Hash a URI with the given algorithm ("SHA-256" / "MD5") in constant memory. */
private suspend fun computeDigest(context: Context, fileUri: Uri, algorithm: String, onProgress: ((Int) -> Unit)? = null): String? = try {
    val total = runCatching {
        context.contentResolver.openFileDescriptor(fileUri, "r")?.use { it.statSize }
    }.getOrNull() ?: -1L
    context.contentResolver.openInputStream(fileUri)?.use { stream ->
        val digest = java.security.MessageDigest.getInstance(algorithm)
        val buffer = ByteArray(1024 * 1024)
        var done = 0L
        var lastReported = -1
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = stream.read(buffer)
            if (read < 0) break
            if (read > 0) {
                digest.update(buffer, 0, read)
                done += read
            }
            if (total > 0L) {
                val pct = (done * 100L / total).toInt().coerceIn(0, 100)
                if (pct != lastReported) {
                    lastReported = pct
                    onProgress?.invoke(pct)
                }
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.e("bDSU", "$algorithm digest failed", e)
    null
}

private suspend fun verifyDigest(context: Context, fileUri: Uri, algorithm: String, expected: String, onProgress: ((Int) -> Unit)? = null): Boolean =
    computeDigest(context, fileUri, algorithm, onProgress)?.equals(expected, ignoreCase = true) == true

private suspend fun verifySha256(context: Context, fileUri: Uri, expectedSha256: String, onProgress: ((Int) -> Unit)? = null): Boolean =
    verifyDigest(context, fileUri, "SHA-256", expectedSha256, onProgress)

/** API 29-safe replacement for InputStream.readNBytes (added in API 33). */
private fun java.io.InputStream.readAtMost(maxBytes: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 8192))
    val buffer = ByteArray(8192)
    var remaining = maxBytes
    while (remaining > 0) {
        val read = read(buffer, 0, minOf(buffer.size, remaining))
        if (read <= 0) break
        out.write(buffer, 0, read)
        remaining -= read
    }
    return out.toByteArray()
}

/** A checksum published by the release site itself — the ground truth for a build. */
private data class PublishedChecksum(val algorithm: String, val hash: String, val sourceUrl: String)

/**
 * Look for the checksum the publisher hosts next to the image: classic companion
 * files like <image>.sha256 / <image>.md5 and directory-level sha256sums.txt /
 * md5sums.txt / SHA256SUMS / MD5SUMS. Short timeouts, tiny probe reads, any miss
 * just returns null so callers can fall back to the catalog digest.
 */
private suspend fun fetchPublisherChecksum(imageUrl: String, fileName: String): PublishedChecksum? = withContext(Dispatchers.IO) {
    val dir = imageUrl.substringBeforeLast('/', "")
    val candidates = listOf(
        "$imageUrl.sha256",
        "$imageUrl.md5",
        "$imageUrl.sha256sum",
        "$dir/sha256sums.txt",
        "$dir/SHA256SUMS.txt",
        "$dir/md5sums.txt",
        "$dir/checksums.txt"
    ).distinct()
    // Best-effort and time-boxed: the catalog SHA-256 already passed, so a slow
    // or unreachable publisher host must never delay DSU preparation.
    val deadline = System.currentTimeMillis() + 4500L
    for (candidate in candidates) {
        if (System.currentTimeMillis() >= deadline) break
        runCatching {
            val conn = java.net.URL(candidate).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 2500
            conn.readTimeout = 2500
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "bDSU/1.3")
            try {
                if (conn.responseCode != 200) return@runCatching
                // Read at most 64 KB — checksum files never get bigger than that.
                val raw = conn.inputStream.use { it.readAtMost(64 * 1024) }.decodeToString()
                for (line in raw.lines()) {
                    val parts = line.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                    if (parts.size < 2) continue
                    val hash = parts[0].lowercase()
                    val target = parts.last().removePrefix("*").removePrefix("./").substringAfterLast('/')
                    if (target != fileName) continue
                    when {
                        hash.matches(Regex("[0-9a-f]{64}")) -> return@withContext PublishedChecksum("SHA-256", hash, candidate)
                        hash.matches(Regex("[0-9a-f]{32}")) -> return@withContext PublishedChecksum("MD5", hash, candidate)
                    }
                }
            } finally { conn.disconnect() }
        }
    }
    null
}

private fun sanitizeFileName(name: String): String {
    val base = name.substringAfterLast('/').substringAfterLast('\\')
    val cleaned = base.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
    if (cleaned.contains("..") || cleaned.contains("://") || cleaned.contains("~")) {
        return "rom.img.xz"
    }
    return cleaned.take(180).ifBlank { "rom.img.xz" }
}

private fun sanitizePathComponent(name: String): String {
    val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
    if (cleaned.contains("..") || cleaned.contains("/") || cleaned.contains("\\") || cleaned.isEmpty()) {
        return "rom"
    }
    return cleaned.take(100)
}

private fun getLocalRomSha256(context: Context, uri: Uri): String =
    catalogMatchForName(context, queryDisplayName(context, uri))?.sha256 ?: ""

private fun queryDisplayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (c.moveToFirst() && i >= 0) c.getString(i) else "local.img"
    } ?: "local.img"
}.getOrDefault("local.img")

private fun queryDocumentName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(
        uri,
        arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
        null,
        null,
        null
    )?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

private fun queryTreeDisplayName(context: Context, treeUri: Uri): String? = runCatching {
    val documentId = DocumentsContract.getTreeDocumentId(treeUri)
    queryDocumentName(context, DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId))
}.getOrNull()

private fun mimeTypeForRomName(name: String): String = when {
    name.endsWith(".xz", true) -> "application/x-xz"
    name.endsWith(".gz", true) -> "application/gzip"
    else -> "application/octet-stream"
}

/**
 * Copies a completed DownloadManager file into the SAF folder the user chose.
 * DownloadManager cannot write to a content:// tree directly, so the transfer
 * lands in app storage first and is moved here after SHA-256 verification.
 */
private suspend fun exportToDocumentTree(
    context: Context,
    source: Uri,
    treeUri: Uri,
    displayName: String,
    expectedBytes: Long,
    onProgress: (Long, Long) -> Unit
): Pair<Uri, String> = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    // Idempotent export: if a previous attempt finished the copy but the app was
    // killed before clearing the DownloadManager record, reuse the completed
    // document instead of creating a duplicate (1) file on the next launch.
    findExistingExport(context, treeUri, displayName, expectedBytes)?.let { existing ->
        return@withContext existing to (queryDocumentName(context, existing) ?: displayName)
    }
    val parent = DocumentsContract.buildDocumentUriUsingTree(
        treeUri,
        DocumentsContract.getTreeDocumentId(treeUri)
    )

    suspend fun copyInto(destUri: Uri) {
        val input = resolver.openInputStream(source) ?: error("Cannot open the downloaded ROM")
        input.use { inStream ->
            val output = resolver.openOutputStream(destUri, "w")
                ?: error("Cannot write to the selected folder")
            output.use { out ->
                val buffer = ByteArray(1024 * 1024)
                var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = inStream.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        out.write(buffer, 0, read)
                        copied += read
                    }
                    onProgress(copied, expectedBytes)
                }
                out.flush()
                if (expectedBytes > 0L && copied != expectedBytes) {
                    error("Copied ${formatBytes(copied)} of ${formatBytes(expectedBytes)}")
                }
            }
        }
    }

    // Copy under a *.part name first. If the app is killed mid-copy, the next
    // launch deletes the clearly marked partial document instead of leaving a
    // half-written ROM that looks complete.
    val partName = "$displayName.part"
    val partUri = DocumentsContract.createDocument(
        resolver,
        parent,
        "application/octet-stream",
        partName
    ) ?: error("The selected folder did not allow creating a file")
    try {
        copyInto(partUri)
        val renamed = runCatching {
            DocumentsContract.renameDocument(resolver, partUri, displayName)
        }.getOrNull()
        if (renamed != null) {
            return@withContext renamed to (queryDocumentName(context, renamed) ?: displayName)
        }

        // Some cloud providers expose createDocument but not renameDocument.
        // Delete the part file and make one final copy; this is rare and always
        // leaves either a complete file or nothing behind.
        runCatching { DocumentsContract.deleteDocument(resolver, partUri) }
        val finalUri = DocumentsContract.createDocument(
            resolver,
            parent,
            mimeTypeForRomName(displayName),
            displayName
        ) ?: error("The selected folder did not allow creating the final file")
        try {
            copyInto(finalUri)
            finalUri to (queryDocumentName(context, finalUri) ?: displayName)
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, finalUri) }
            throw t
        }
    } catch (t: Throwable) {
        runCatching { DocumentsContract.deleteDocument(resolver, partUri) }
        throw t
    }
}

/**
 * Look for a complete file with the exact final export name. Size is the cheap
 * guard against reusing a stale duplicate; the bDSU SHA-256 check at install
 * time remains the authoritative integrity check.
 */
private fun findExistingExport(context: Context, treeUri: Uri, displayName: String, expectedBytes: Long): Uri? {
    if (expectedBytes <= 0L) return null
    return runCatching {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
            while (cursor.moveToNext()) {
                val name = if (nameIndex >= 0) cursor.getString(nameIndex) ?: "" else ""
                if (!name.equals(displayName, ignoreCase = true)) continue
                val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
                if (size != expectedBytes) continue
                val id = if (idIndex >= 0) cursor.getString(idIndex) else null
                if (id != null) return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
            }
            null
        }
    }.getOrNull()
}

/** Remove partial exports left in the chosen folder by a killed process. */
private fun cleanupPartialExports(context: Context, treeUri: Uri) {
    runCatching {
        val resolver = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val partialIds = mutableListOf<String>()
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val name = if (nameIndex >= 0) cursor.getString(nameIndex) ?: "" else ""
                if (name.contains("bdsu", ignoreCase = true) && name.contains(".part", ignoreCase = true)) {
                    val id = if (idIndex >= 0) cursor.getString(idIndex) else null
                    if (id != null) partialIds += id
                }
            }
        }
        partialIds.forEach { id ->
            runCatching {
                DocumentsContract.deleteDocument(
                    resolver,
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                )
            }
        }
    }
}

private fun isSupportedLocalRomName(name: String): Boolean { val lower = name.trim().lowercase(Locale.US); return lower.endsWith(".img") || lower.endsWith(".img.xz") || lower.endsWith(".img.gz") }
private fun normalizedImageName(name: String): String {
    val clean = sanitizePathComponent(name).ifBlank { "rom.img" }
    val lower = clean.lowercase(Locale.US)
    return when {
        lower.endsWith(".img.xz") || lower.endsWith(".img.gz") -> clean.dropLast(3)
        else -> clean
    }
}

private fun queryDownload(manager: DownloadManager, id: Long): Quad? = manager.query(DownloadManager.Query().setFilterById(id))?.use { c ->
    if (!c.moveToFirst()) return@use null
    Quad(c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)), c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)), c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)), c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)), c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)))
}
private data class Quad(val first: Long, val second: Long, val third: Int, val fourth: String?, val fifth: Int)
private fun safeName(rom: RomOption) = (rom.family + "_" + rom.version + "_" + rom.android).lowercase(Locale.US).replace("[^a-z0-9]+".toRegex(), "_").trim('_')
private fun downloadFileName(rom: RomOption): String { val candidate = Uri.parse(rom.url).path?.substringAfterLast('/')?.takeIf { it.isNotBlank() && it != "download" } ?: safeName(rom) + ".img.xz"; return sanitizeFileName(candidate.substringBefore('?')).ifBlank { safeName(rom) + ".img.xz" } }

/** Split a ROM name into base and compound extension (.img.xz/.img.gz/.img). */
private fun splitRomExtension(name: String): Pair<String, String> = when {
    name.endsWith(".img.xz", true) -> name.dropLast(7) to ".img.xz"
    name.endsWith(".img.gz", true) -> name.dropLast(7) to ".img.gz"
    name.endsWith(".img", true) -> name.dropLast(4) to ".img"
    else -> {
        val dot = name.lastIndexOf('.')
        if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
    }
}

/**
 * File name used for a ROM exported to the user's SAF folder. It always carries
 * the bDSU marker and a short catalog SHA-256 tag, e.g.
 * bDSU-PixelOS-..._bdsu_d159c20669572276.img.xz. The tag lets the app identify
 * the exact catalog build again when the file is picked locally, even if the
 * user later renames the family/version part of the name.
 */
private fun exportFileName(rom: RomOption): String {
    val (base, ext) = splitRomExtension(downloadFileName(rom))
    val cleanBase = sanitizePathComponent(base).ifBlank { "rom" }
    val tag = if (rom.hasSha256) "_bdsu_" + rom.sha256.take(16).lowercase(Locale.US) else ""
    return sanitizeFileName("bDSU-$cleanBase$tag$ext")
}

private fun compactMatchText(value: String): String =
    value.lowercase(Locale.US).replace("[^a-z0-9]+".toRegex(), "")

private fun catalogTagFromName(name: String): String? =
    Regex("(?i)(?:^|[^a-z0-9])bdsu[^a-z0-9]*([0-9a-f]{12,64})(?:[^a-z0-9]|$)")
        .find(name)?.groupValues?.getOrNull(1)?.lowercase(Locale.US)

/**
 * Identify the catalog build a local ROM name refers to. This is deliberately
 * stricter than a substring search: a short SHA tag wins, then the exact
 * original file name, then a unique family/version/date score. Ambiguous names
 * return null so a bDSU-tagged file can never be verified against the wrong ROM.
 */
private fun catalogMatchForName(context: Context, name: String): RomOption? {
    val catalog = RomCatalogStore.load(context)
    val raw = name.substringAfterLast('/').substringAfterLast('\\')
    catalogTagFromName(raw)?.let { tag ->
        val byTag = catalog.filter { it.hasSha256 && it.sha256.lowercase(Locale.US).startsWith(tag) }
        if (byTag.size == 1) return byTag.first()
    }

    val compactName = compactMatchText(raw)
    if (compactName.isBlank()) return null

    val exact = catalog.filter { rom ->
        val base = compactMatchText(splitRomExtension(downloadFileName(rom)).first)
        base.isNotBlank() && compactName.contains(base)
    }
    if (exact.size == 1) return exact.first()

    val scored = catalog.map { rom ->
        val family = compactMatchText(rom.family)
        val arch = compactMatchText(rom.architecture)
        val fileName = compactMatchText(downloadFileName(rom))
        var score = 0
        if (family.isNotBlank() && compactName.contains(family)) score += 20
        // "VoltageOS" is often shortened to "Voltage", "LineageOS" to
        // "Lineage", and so on. A prefix match is weaker than the full family
        // but still enough when combined with a version/variant token.
        val familyPrefix = family.removeSuffix("os")
        if (familyPrefix.length >= 4 && familyPrefix != family && compactName.contains(familyPrefix)) score += 15
        if (arch.isNotBlank() && compactName.contains(arch)) score += 8
        if (fileName.isNotBlank() && (compactName.contains(fileName) || fileName.contains(compactName))) score += 30
        rom.version.split(Regex("[^A-Za-z0-9.]+")).filter { it.isNotBlank() }.forEach { token ->
            val compactToken = compactMatchText(token)
            if (compactToken.length >= 2 && compactName.contains(compactToken)) score += 3
        }
        rom to score
    }.filter { it.second > 0 }.sortedByDescending { it.second }

    val best = scored.firstOrNull() ?: return null
    if (best.second < 15) return null
    if (scored.size > 1 && scored[1].second == best.second) return null
    return best.first
}

private fun isBdsuTaggedName(name: String): Boolean =
    compactMatchText(name).contains("bdsu")

private data class UpdateInfo(val version: String, val url: String)

private fun appVersionName(context: Context): String = runCatching {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName
}.getOrNull().orEmpty().ifBlank { "?" }

private fun normalizedVersion(value: String): String =
    value.trim().removePrefix("v").removePrefix("V")

private fun compareVersions(a: String, b: String): Int {
    fun split(value: String): Pair<List<Int>, List<String>> {
        val v = normalizedVersion(value)
        val core = v.substringBefore('-').substringBefore('+')
        val pre = v.substringAfter('-', "").substringBefore('+')
        return core.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 } to
            pre.split('.').filter { it.isNotBlank() }
    }
    val (left, leftPre) = split(a)
    val (right, rightPre) = split(b)
    for (i in 0 until maxOf(left.size, right.size)) {
        val diff = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 })
        if (diff != 0) return diff
    }
    // Same numeric version: a stable release outranks any prerelease, and
    // prerelease identifiers follow the semver rules (numeric < alphanumeric).
    if (leftPre.isEmpty() && rightPre.isEmpty()) return 0
    if (leftPre.isEmpty()) return 1
    if (rightPre.isEmpty()) return -1
    for (i in 0 until minOf(leftPre.size, rightPre.size)) {
        val l = leftPre[i]
        val r = rightPre[i]
        val ln = l.toIntOrNull()
        val rn = r.toIntOrNull()
        val diff = when {
            ln != null && rn != null -> ln.compareTo(rn)
            ln != null -> -1
            rn != null -> 1
            else -> l.compareTo(r)
        }
        if (diff != 0) return diff
    }
    return leftPre.size.compareTo(rightPre.size)
}

private fun isNewerVersion(latest: String, current: String): Boolean =
    compareVersions(latest, current) > 0

/**
 * Cheap GitHub Releases check. At most one conditional GET every 12 hours; a
 * 304 or a cached version costs no rate limit and produces no UI noise. The
 * function never throws and always falls back to the cached result.
 */
private suspend fun checkForUpdate(context: Context, force: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
    val prefs = context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
    val now = System.currentTimeMillis()
    val lastCheck = prefs.getLong(PREF_UPDATE_CHECKED_AT, 0L)
    val cachedLatest = prefs.getString(PREF_UPDATE_LATEST, null)
    val current = appVersionName(context)
    fun cached(): UpdateInfo? = cachedLatest
        ?.takeIf { isNewerVersion(it, current) }
        ?.let { UpdateInfo(it, "https://github.com/ayzlol/bdsu-adb-dsu/releases/latest") }

    if (!force && now - lastCheck < UPDATE_CHECK_INTERVAL_MS) return@withContext cached()

    val connection = try {
        (java.net.URL(UPDATE_API_URL).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "bDSU-Android/$current")
            setRequestProperty("Accept", "application/vnd.github+json")
            prefs.getString(PREF_UPDATE_ETAG, null)?.let { setRequestProperty("If-None-Match", it) }
        }
    } catch (e: Exception) {
        Log.w("bDSU", "Update check could not start: ${e.message}")
        return@withContext cached()
    }
    try {
        val code = connection.responseCode
        prefs.edit().putLong(PREF_UPDATE_CHECKED_AT, now).apply()
        if (code == java.net.HttpURLConnection.HTTP_NOT_MODIFIED) return@withContext cached()
        if (code != java.net.HttpURLConnection.HTTP_OK) {
            Log.w("bDSU", "Update check HTTP $code")
            return@withContext cached()
        }
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        val tag = Regex("\"tag_name\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        val page = Regex("\"html_url\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1)
        if (tag.isNullOrBlank()) {
            // Do not keep an ETag for a body we failed to parse: the next 304
            // would then suppress this release until it changes again.
            prefs.edit().remove(PREF_UPDATE_ETAG).apply()
            return@withContext cached()
        }
        // Only store the validator once the release data is safely persisted.
        connection.headerFields.entries
            .firstOrNull { it.key.equals("ETag", ignoreCase = true) }
            ?.value?.firstOrNull()
            ?.let { prefs.edit().putString(PREF_UPDATE_ETAG, it).apply() }
        prefs.edit().putString(PREF_UPDATE_LATEST, tag).apply()
        if (!isNewerVersion(tag, current)) return@withContext null
        UpdateInfo(tag, page ?: "https://github.com/ayzlol/bdsu-adb-dsu/releases/latest")
    } catch (e: Exception) {
        Log.w("bDSU", "Update check failed: ${e.message}")
        cached()
    } finally {
        runCatching { connection.disconnect() }
    }
}

private fun openUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun formatBytes(v: Long): String = if (v <= 0) "--" else if (v >= 1024L * 1024 * 1024) String.format(Locale.US, "%.2f GB", v / 1073741824.0) else String.format(Locale.US, "%.0f MB", v / 1048576.0)
private fun formatProgressBytes(v: Long): String = if (v <= 0L) "0 MB" else formatBytes(v)
private fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return if (m > 0) "${m}m ${s}s" else "${s}s"
}
private fun formatSpeed(v: Long): String = if (v <= 0) "-- MB/s" else String.format(Locale.US, "%.1f MB/s", v / 1048576.0)
private fun downloadProgressText(rom: RomOption?, percent: Int, done: Long, total: Long, speed: Long, stalled: Boolean): String {
    val name = listOfNotNull(rom?.family, rom?.version).joinToString(" ").ifBlank { "ROM" }
    val pct = if (percent in 0..100) "$percent% • " else ""
    val bytes = if (total > 0L) "${formatProgressBytes(done)} / ${formatBytes(total)}" else "${formatProgressBytes(done)} downloaded"
    val left = if (total > done) " • ${formatProgressBytes(total - done)} left" else ""
    val remaining = if (total > done && speed > 0L) " • ETA ${eta(done, total, speed)}" else ""
    return "Downloading $name • $pct$bytes • ${formatSpeed(speed)}$left$remaining" + if (stalled) " • stalled" else ""
}
private fun eta(done: Long, total: Long, speed: Long): String {
    if (speed <= 0L || total <= done) return "--"
    val seconds = ((total - done) + speed - 1) / speed
    return when {
        seconds >= 3600 -> "${seconds / 3600}h ${seconds % 3600 / 60}m"
        seconds >= 60 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds}s"
    }
}

/**
 * Sliding-window transfer speed.
 *
 * The old ETA divided total bytes by total elapsed time, so one slow start (or
 * a stalled download) poisoned the estimate for the rest of the run — the app
 * said "20 min" for a 12-minute job. This meter keeps the last ~8 seconds of
 * samples and smooths them with an EMA, so the ETA follows the current rate.
 */
private class SpeedMeter(private val windowMs: Long = 8000L) {
    private val times = ArrayDeque<Long>()
    private val bytes = ArrayDeque<Long>()
    private var smoothed = 0.0

    fun sample(done: Long, now: Long): Long {
        times.addLast(now)
        bytes.addLast(done)
        while (times.size > 2 && now - times.first() > windowMs) {
            times.removeFirst()
            bytes.removeFirst()
        }
        val dt = (times.last() - times.first()).coerceAtLeast(1L)
        val db = (bytes.last() - bytes.first()).coerceAtLeast(0L)
        val instant = db * 1000.0 / dt
        smoothed = if (smoothed <= 0.0) instant else smoothed * 0.7 + instant * 0.3
        return smoothed.toLong()
    }
}

/**
 * One-line transfer readout used by every long byte-moving phase:
 * done / total • live speed • remaining bytes • ETA. [estimated] adds "~" for
 * phases where the total is a heuristic (e.g. gzip output size).
 */
private fun transferLine(
    label: String,
    done: Long,
    total: Long,
    elapsedMs: Long,
    estimated: Boolean = false,
    meter: SpeedMeter? = null
): String {
    val safeDone = done.coerceAtLeast(0L)
    val safeTotal = total.coerceAtLeast(0L)
    val speed = meter?.sample(safeDone, SystemClock.elapsedRealtime())
        ?: if (elapsedMs > 0L) safeDone * 1000L / elapsedMs else 0L
    val marker = if (estimated) "~" else ""
    val totalText = if (safeTotal > 0L) "$marker${formatBytes(safeTotal)}" else "--"
    val leftText = if (safeTotal > 0L) "$marker${formatProgressBytes((safeTotal - safeDone).coerceAtLeast(0L))}" else "--"
    val etaText = if (safeTotal > safeDone && speed > 0L) eta(safeDone, safeTotal, speed) else "--"
    return "$label: ${formatProgressBytes(safeDone)} / $totalText • ${formatSpeed(speed)} • $leftText left • ETA $etaText"
}
