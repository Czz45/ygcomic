# Anime Shelf and Incremental Sources Implementation Plan

> **For agentic workers:** Use executing-plans. One implementer by Chief's instruction; no commit or publication.

**Goal:** Save and reopen shows from the existing shelf, independently import two configs, and hand Chief an isolated 253 APK and two external files.

**Architecture:** Merge and resolve exact saved show keys in Rust. Android stores only shelf key/title/season and reuses existing playback/history; AppRoot shares a shelf store between the existing two tabs and the detail route.

**Tech Stack:** Rust/Serde/JNI, Kotlin/Compose/miuix, Gradle/Android build tools, Windows FFmpeg.

**Spec:** `docs/superpowers/specs/2026-11-27-anime-shelf-design.md`

## Global Constraints

- Preserve the dirty checkout and the untouched public 252 snapshot. No device/emulator, git writes, or external release.
- No embedded book sources or real anime configs. Release ABI arm64-v8a; compile both native ABIs. Match old appId and signer.

## Review Focus

- Broken or over-limit import does not overwrite valid data; old combined JSON still works.
- Cross-source identity is exact: same season collapses, different seasons/ambiguous source-local claims stay separate. Reopen never guesses by title.
- Recreating the shelf preserves membership; removal does not affect history. Unknown route key does not load arbitrary data.
- Preserve newest history across two panes; return closes only the current player. Both book types and footer tabs are untouched.
- APK builds from 252 tree and explicit feature layer; inspect actual ZIP and certificates.

### Task 1: Core import and exact reopen

- [ ] Add Rust tests in `tests/source_import.rs` and `tests/peertube.rs`; fail before `SourceConfig::import(current: Option<&Self>, incoming: &str)` and `locate_show_with(config, show_key, load)` exist.
- [ ] Add `import_sources` and `locate_show` wire operations. Windows CLI `--merge FIRST SECOND QUERY SEASON EPISODE POSITION_MS` calls import for first then second; retain classic combined command.
- [ ] Run full `cargo test --locked --offline --manifest-path rust/anime-engine/Cargo.toml`.

### Task 2: Shelf and Android import

- [ ] Add `AnimeShelfStoreTest.kt`: backing bytes round-trip, same season key dedup, remove exact key, and different/ambiguous keys remain separated. Observe failure before implementing `AnimeShelfStore`.
- [ ] Keep bookmarks in app-private `anime_engine` prefs, connect `AnimeEngine`, `AnimeViewModel`, `AnimePane`, shelf filter/grid and AppRoot route. Use saved key lookup and the same exact episode history. Ensure `importSources` only persists successful merged Rust config.
- [ ] Compile Kotlin and run full :app:testDebugUnitTest.

### Task 3: Build and audit

- [ ] Copy 252 source inputs only; replay explicit anime-owned paths and narrow Home/Shelf/AppRoot/Gradle/R8 patch. Compare baseline/staging inventories and JNI hashes.
- [ ] On staged Rust use the two final external files and assert both real sources decode and the locally failed first source falls back from 60000ms; rebuild JNI with 16 KiB checks.
- [ ] Run staged testDebugUnitTest and assembleRelease. Align/sign staged 253 using corresponding baseline debug signer; inspect arm64 libraries, assets/config fingerprints, namespace, version and cert. Report artifact paths and reproducible commands to Chief.
