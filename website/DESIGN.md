# bDSU website — design record (v2)

A single standalone page (`index.html` + `assets/`), no build step, opens from disk, deploys to GitHub Pages as-is (workflow in `.github/workflows/pages.yml`). Built with the [unslop](https://x.com/heydamir) process by Damir Sokolovsky (CC BY 4.0).

v1 is archived at `.archive/index-v1.html` with its own record at `.archive/DESIGN-v1.md`.

## What changed from v1

The v1 page was correct but quiet: one hero entrance and nothing else, no Linux/Android character beyond a mono meta line. v2 keeps the verified copy and the real screenshots, and rebuilds the page as a device session:

- **Terminal-first hero.** The phone screenshot sits in a frame with a live `bdsu · session` terminal card overlapping its corner; the session lines stream in with a progress bar. No decorative background behind it.
- **Terminal card.** A small `bdsu · session` panel overlaps the phone: stock slot untouched, second slot available, shell `shizuku | root`.
- **Install log.** The "how it works" steps sit next to a `bdsu · install log` panel with `[ ok ]` phases and a waiting line for Android's own confirmation.
- **A/B slot section.** New section: `slot_a` is the stock system, `slot_b` takes the GSI; the `slot_b` bar fills once when scrolled into view, and a caption says `reboot → back to slot_a`.
- **Shell details.** One Prism-highlighted snippet (vendored Prism.js + bash, MIT) showing the documented `su -c` root contract: a plain `uid 0` shell, no manager-specific flags.

## Audit

### Unslop scanner

`python3 scripts/devibe_scan.py website/index.html` → **0 findings, vibe score 0**.

### Deliberate choices (not defaults)

- **Color:** one accent, `#5ec8f0`, taken from the app's own blue theme. Android green is *not* used as decoration; `[ ok ]` green and `[ .. ]` amber appear only inside log output, where a real terminal uses them semantically. A prism-warp hero was tried and removed on the owner's request (it read as stray lines next to the phone); the page is now strictly ink + one accent + terminal semantics.
- **Type:** system sans for reading, system mono for the machine voice (meta, logs, slots, family versions). No webfonts: the page opens offline and adds zero font bytes.
- **Theme:** Linux/Android through structure, not mascots — shell prompt, `[ ok ]` lines, A/B slots, `su -c`, package/digest language. No Tux or Android robot drawings.
- **Prism:** Prism.js (vendored) highlights the one shell snippet; no prismatic visual remains in the layout.

### Tells avoided

No hue gradient hero, no gradient heading text, no neon glow, no emoji as icons, no glassmorphism, no stock imagery, no generic centered hero + three cards, no uppercase tracked labels, no all-pill UI, no `transition-all`.

### Facts

Copy is sourced from `README.md`, `RELEASE_NOTES.md`, `ROM_SOURCES.md`, `USER_GUIDE.md` and `MODIFICATIONS.txt`. Two v1 claims were removed because the repo does not support them: the `~2 MB` APK figure (only stated for 1.4.1, not 1.5.0) and "use the GitHub build of Shizuku" (only present in v1 itself). The 64 GB guard replaced the APK stat.

## Direction

- **Product.** bDSU installs GSI ROMs through Android's own Dynamic System Update pipeline — pick, verify, stage, reboot.
- **Character.** A boot console that is calm about what it knows. Exact numbers, no hype.
- **World.** The shell at night: prompts, digests, boot slots, a console beside the phone.
- **Moments.** The four real screenshots in phone frames; the terminal card beside the main one; the slot table.
- **Signature.** `[ ok ]` markers in mono, and the two-slot diagram.

## Passes

1. **Spacing.** 4 px grid: 64 px header, 88/64 section rhythm, 32/40/48/56/64 gaps, 44 px buttons, 32 px page padding (20 on phones).
2. **Color.** Ink ramp `#0a0c11` page / `#0f131a` card / `#171c26` raised, hairlines at 8/16 % of text, three text roles `#e8ecf3` / `#9aa3b2` / `#7d8697` (the muted role was raised from `#6b7484` after a contrast audit — AA on the page background), accent `#5ec8f0`, semantic log colors only inside terminal output.
3. **Icons.** Inline lucide paths only (GitHub, arrow-up-right, menu, check, shield, rotate, alert, clock), 16–18 px, stroke 1.5, colored like their text role.
4. **Copy.** v1's audited sentences kept. New lines only for the slot section and log states, both traceable to the docs.
5. **Type.** System stacks; weights 400/500 (600 wordmark only); hero `clamp(40–58px)` at −0.03 em; `tabular-nums` on stats and slot keys.
6. **Layout.** Asymmetric hero (copy left, phone + terminal right), stat strip, how-it-works split, slot split, catalog split, safety 2×2, requirements split, easter egg, CTA, footer. Capped at 1180 px; below 860 px everything stacks in reading order and nav collapses into `<details>`.
7. **Details.** Nested radii add up (40/8→32, 28/6→22, 12, 10, 8). Focus ring, skip link, aria-labels, `scroll-margin-top`, theme-color, OG tags. `overflow-x: clip` keeps the overlapping terminal card from creating a scrollbar.
8. **Visuals.** Only the repo's own four screenshots and launcher icon. No generated imagery.
9. **Motion.** A small shared vocabulary, all with the same easing: hero rise stagger; hero terminal lines stream in with a progress bar; install-log lines stream in with a stage bar and a blinking cursor when the card enters view; stat counters count up on view; `slot_b` bar fills on view; section reveals via IntersectionObserver; a 2 px scroll-progress bar; hover arrows and nav indices. The blinking cursor is the only loop. `prefers-reduced-motion` removes all animation and transition and shows every element in its final state.

## Weight

- `index.html` ≈ 42 KB, Prism vendor ≈ 25 KB, screenshots ≈ 204 KB (re-encoded from the 1.7.2 captures: the main screen at 560 px wide, the catalog and settings shots at 448 px wide = 2× their display size; originals stay in `screenshots/`), icons ≈ 25 KB.
- Whole `website/` folder ≈ 360 KB. The 1 GB limit is not remotely at risk.

## Notes

- The 1.7.2 screenshots are 720×1468–1483, so the small ones display at ≤224 px. The easter egg section keeps the 1.5.0 capture because the overlay is unchanged. Re-exporting at 1080×2400 would let those sections carry larger phones.
- Site language is English to match the repo and the app; the product copy is already English.
- Per-family build counts stay omitted; the 31 builds / 11 families aggregate matches `website/catalog.json` and the 1.7.2 app screenshot.
- Process: a research subagent produced the verified fact sheet, a design subagent proposed the direction, and the final page was reviewed by a fresh subagent; their findings were reconciled against the repo by hand.
