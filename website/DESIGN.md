# bDSU website — design record

A single standalone page (`index.html` + `assets/`), no build step, opens from disk.
Built with the [unslop](https://x.com/heydamir) process by Damir Sokolovsky (CC BY 4.0).

## Audit

### Slop avoided by design

- No hue gradients, gradient text, colored glows, colored shadows, radial washes, blobs, glass or neon borders.
- No emoji used as icons or label decoration; one inline lucide-style icon set at 16–18 px, stroke 1.5, colored like its text role.
- No uppercase tracked section labels; sentence case everywhere.
- No 700–900 weights; hierarchy comes from size and color with 400/500 (600 only on the wordmark).
- No unverified claims: no user counts, ratings, team size, performance or security promises. Every number traces to `README.md`, `RELEASE_NOTES.md`, `ROM_SOURCES.md`, `USER_GUIDE.md` or the release notes.
- No looping motion, no `transition-all`, no hover scale on cards; one short hero entrance, hovers change color/border only.
- No stock or other-product imagery, and no Windows-related image — only the repo's own four screenshots.
- Not everything is a pill: buttons 8 px, icon boxes 10 px, panels 12–16 px, device frames 40/32 and 28/22 (nested radii add up).
- Chrome stays quiet: neutral ink surfaces, one accent used on the dot, step numbers, slot marker, check icons — primary buttons are off-white, not accent.

### Found in the first draft and fixed

The `website/` folder held an earlier draft with good bones but several factual and craft failures. All corrected:

1. **"No account, no telemetry"** — invented, nothing in the repo supports it. Removed.
2. **"A mismatch is refused and the file is deleted"** — the repo says rejected, not deleted. Now "rejected, never installed".
3. **"The Play Store build is frozen and does not work on Android 16"** — the Android 16 claim is invented. Now only "the Play Store build is frozen, so use the GitHub build".
4. **Root described as a shipped feature** — the brief says optional root support (Magisk, KernelSU, APatch) is *being added*, with automatic fallback to Shizuku. Reworded to match.
5. **Unverifiable per-family build counts** (e.g. Evolution X listed as 2 while the app's own screenshot shows 7) — replaced with the 11 family names plus each family's Android versions from `ROM_SOURCES.md`, and the aggregate 29 builds / 11 families only.
6. **Wrong alt text** — the settings screenshot was described as showing "SD card staging options". Corrected to what it actually shows: version 1.5.0, optional root, staged-image cleanup, Wi-Fi only download, Use phone colors.
7. **"Boot a different Android tonight"** — hype-adjacent. Replaced with the product-specific "Pick a build and reboot into it".
8. **Two-sentence headline with periods** — replaced with one period-free headline.
9. **Missing real features** — live progress (bytes, MB/s, ETA), Wi-Fi-only downloads, persistent/temporary userdata, the process-wide install engine + foreground service + cancel action, Material You colors, the release version and date were all absent. All added.
10. Dead CSS (`.brand svg`), duplicated inline styles in the footer, missing `scroll-margin-top` for anchored sections — cleaned up.
11. **Collapsed split visuals** — the catalog and settings phones rendered 0×0 in the first draft: `.split .visual` had `justify-self:center` with no width, and the img's `width:100%`/`height:auto` created a cyclic fit-content that collapsed. Fixed with an explicit 224 px wrapper width, verified in the browser (hero escaped the bug because it sets `width:100%`).

## Direction

- **Product.** bDSU installs GSI ROMs through Android's own Dynamic System Update pipeline — pick, verify, stage, reboot — for people who want to try a ROM without flashing.
- **Character.** Exact, calm, terminal-adjacent.
- **World.** The shell at night: ADB sessions, digests, boot slots. Near-black surfaces tinted cool like the app's own dark theme, with one light blue taken from the app's Material You accent.
- **Moments.** The real main screen in a phone frame in the hero, and the real catalog drawer beside the family list. The product itself is the visual; nothing generated.
- **Signature.** The two-slot DSU marker — one slot filled, one empty: "dsu slot active · stock untouched" — plus mono type for every figure, version and meta line.

## Passes

1. **Spacing.** Everything on the 4 px grid: 64 px header, 96/88 hero and section rhythm (64 on mobile), 32/40/48/64 gaps, 20 px tops under hairlines for stats and steps, 44 px buttons, 36 px icon boxes, 32 px page padding (20 on phones). Equal things share sizes: all family rows one height, all steps one rhythm.
2. **Color.** One cool ink ramp — page `#0b0d14`, card `#10141c`, raised `#181d28` — with hairlines at 8/16 % of the text color. Three text roles: `#e9edf4`, `#a6adbb`, `#767e8f`. One accent, `#5ec8f0`, from the app's own theme, used sparingly; on dark it clears contrast comfortably. Primary buttons are off-white with dark text.
3. **Icons.** Inline lucide paths only: GitHub mark, arrow-up-right, menu, four check marks, shield-check, rotate-ccw, triangle-alert, timer. One size per context, stroke 1.5, colored like surrounding text.
4. **Copy.** Headline "Try a GSI without flashing your phone" — what it does, for whom, no hype. All copy sourced from the repo: 29 builds / 11 families, SHA-256 checked twice, 64 GB guard, live bytes/MB/s/ETA, process-wide engine, Wi-Fi-only by default, persistent or temporary userdata, Material You, ~2 MB APK, Android 10+ (API 29), v1.5.0 (2026-12-08), GPL-3.0-or-later, unlocked bootloader, GitHub-build Shizuku, optional root with automatic Shizuku fallback. Short labels end without periods; only multi-sentence paragraphs keep them.
5. **Type.** System sans stack plus system mono for meta, figures, family Android versions and the footer note — the page must open offline from disk, so no webfonts. Weights 400/500 (600 wordmark). Hero 40–60 px at −0.025 em; small text keeps default tracking. `tabular-nums` on stats, step numbers and counts.
6. **Layout.** Asymmetric hero (copy left, phone right), three-stat row with hairline tops, three steps, catalog split with the real family table, 2×2 safety grid, reversed requirements split with the settings screenshot, CTA band, footer. Content capped at 1180 px. Below 860 px everything stacks in reading order and the nav collapses into a `<details>` menu.
7. **Details.** Nested radii add up (40/8→32, 28/6→22, 16/12, 10, 8, 4). Counts and meta are quiet mono, not pills. A visible focus ring, a skip link, aria-labelled navs, `scroll-margin-top` for anchors, `theme-color` and minimal OG tags.
8. **Visuals.** Only the repo's four real screenshots, copied into `assets/`, plus the real launcher icon as the brand mark and a full favicon set (`favicon.ico`, 16/32 px PNGs, 180 px apple-touch-icon, 192/512 px manifest icons, `site.webmanifest`). `01-main-screen.jpg` (755×1600) is the hero at high priority; the catalog, settings and easter-egg captures are shown small as evidence rather than blown up. No generated imagery — the product is the visual.
9. **Motion.** One 420–500 ms fade-and-rise on the hero with a 60 ms stagger, one easing curve; hover/press change color, border or a 2 px press scale. `prefers-reduced-motion` disables all of it. Nothing loops.

## Notes

- The catalog, settings and easter-egg captures are 720–757×1600, so they display at ≤224 px. Re-exporting at 1080×2400 would let those sections carry larger phones.
- Per-family build counts are deliberately omitted: the app screenshot and `ROM_SOURCES.md` disagree on some families, and the aggregate 29/11 is the verifiable number.
- Root support is worded exactly as "being added, with automatic fallback to Shizuku" per the brief; if it ships, the sentence in the requirements note is the only one to update.
- No image generation was used and no image prompts were needed.
