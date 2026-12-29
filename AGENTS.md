# Shijuan (`拾卷`) Project Instructions

> Lean project guide (<50 lines). Keep detailed SOPs in modular skills (`shijuan-*`).

## Architecture
- `app/src/main/kotlin/com/storm/shijuan/data/`: Subpackages `core`, `model`, `network`, `notes`, `source/{novel,comic}`, `storage`, `sync`, `tts` (Manifest services stay at `data/` root).
- `app/src/main/kotlin/com/storm/shijuan/ui/`: Subpackages `comic`, `components`, `notes`, `reader`, `settings`, `shelf`, `sources`, `theme` (`ShijuanApp` stays at `ui/` root).
- `app/src/main/kotlin/com/storm/shijuan/widget/`: App widgets (reading calendar & heatmap).
- `app/src/test/kotlin/com/storm/shijuan/`: JVM unit & live source verification tests.

## Verification Commands
- Compile & unit tests (must have 0 Kotlin warnings):
  `./gradlew :app:compileDebugKotlin :app:testDebugUnitTest --no-daemon --console=plain`
- Targeted unit test:
  `./gradlew :app:testDebugUnitTest --tests "com.storm.shijuan.<TestClass>" --no-daemon --console=plain`
- Release APK (NEVER combine `:app:testDebugUnitTest` and `:app:assembleRelease` in one command):
  `./gradlew :app:assembleRelease --no-daemon --console=plain`

## Modular Skills & Workflow
- Large new features: align edge cases first (`/grill-me`), then confirm a concise `/plan` before editing.
- Independent parallel tasks (multi-source probes, multi-screen audits): use `/swarm`.
- Load task-specific skills on demand:
  - `shijuan-release`: version bump, Release APK build/hash, sanitized release notes & publish flow.
  - `shijuan-source-doctor`: novel/comic source debugging, live JVM reproduction & fallback fixes.
  - `shijuan-ui-craft`: 4-theme compatibility (Material 3 / MiuiX / Prism / E-ink) & copy rules.

## Non-Negotiable Rules
1. Git hygiene: commits must use author `stormsnow2233` with ZERO `Co-Authored-By` AI trailers.
2. Repo cleanliness: NEVER stage/push `local.properties`, `publish.py`, `keystore/`, `*.jks`, `*.apk`, `cloudflare/`, `notice-worker/`, `wrangler.toml`, or `.agents/`.
3. UI & copy: preserve all 4 themes (including monochrome E-ink with no forced animations); Settings subtitles must be ≤ 20 Chinese chars and NEVER contain `•`; use `Icons.AutoMirrored` instead of deprecated icons.
4. Public hygiene: Release Notes, README, Wiki, and changelogs must ONLY describe user-facing fixes/features — omit internal/hidden switches and startup/holiday easter eggs.
5. Zero warnings: `:app:compileDebugKotlin` must succeed with 0 warnings before committing.
6. Communication style: reply in concise, direct, casual-friendly Chinese; lead with conclusions and verified facts (commit hash, test counts, SHA-256); skip filler/lecturing; ask before guessing on ambiguous UX or product choices.
