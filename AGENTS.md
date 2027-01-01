# AGENTS.md

## Project and scope
- This is a fork of yuliskov/SmartTube for Android TV and TV boxes. Keep upstream compatibility and minimize merge conflicts.
- Follow existing Java, Android XML, Gradle and module conventions. Prefer Java for new history code; use Android's built-in SQLite APIs rather than adding dependencies without a demonstrated need.
- Inspect existing code and nested instructions before editing. The main modules are common and smarttubetv; settings.gradle also references SharedModules, MediaServiceCore and ExoPlayer. Do not modify submodules unnecessarily.

## Fork test builds
- Use only the existing stfdroid flavor for fork test APKs. Keep its applicationId exactly app.smarttube.fdroid and its display name SmartTube History.
- Build only :smarttubetv:assembleStfdroidRelease (or :smarttubetv:assembleStfdroidDebug when explicitly needed). Do not use unqualified assemble tasks or build stable/beta APKs for fork testing.
- Keep upstream ststable and stbeta flavors unchanged. Configure any future fork test CI to select stfdroid only.
- The official F-Droid app cannot coexist with this fork under the same package ID; keep test APK signing consistent across upgrades.

## Persistent watch history (planned feature)
- Preserve Google's explicit playback status as authoritative. Only look up local fallback status when remote status is absent; distinguish absent from explicit zero/reset where the data model allows.
- Keep existing playback-position cache and resume behavior intact. Store durable history separately, keyed by account/profile and video ID, using indexed SQLite queries.
- Collect missing-status IDs per loaded batch and query in bounded batches off the UI thread. Avoid N+1 queries, full database scans and unbounded RAM caches. Invalidate cached misses on writes/imports. Prevent stale results after profile changes or card recycling.
- Support at least 40,000 history entries without automatic eviction. Test larger datasets and low-memory TV devices.
- Import Google Takeout JSON/HTML history additively, with streaming or bounded parsing, validated video IDs, transactions and deduplication. Repeated imports must be safe and must not overwrite exact playback positions with unknown progress.
- Distinguish previously viewed (unknown completion) from known progress; do not fabricate completion or resume positions from Takeout. A local seen marker may use a distinct indicator or documented display convention.
- Record new local playback and observed remote watch status automatically. Explore incremental sync from the existing Google history interface; respect pagination, rate limits and account boundaries. Never claim complete cross-device sync unless verified.
- Keep local history private, on-device, isolated by profile; provide explicit import, export and clear controls. Do not log history contents, tokens or personal data. Do not send imported views to Google automatically.
- Integrate with existing card rendering and settings; preserve D-pad navigation, focus, accessibility, localization and support for the project's existing Android versions.

## Development and verification
- Keep changes focused; separate refactors from feature work. Do not change unrelated playback, networking, dependencies, application IDs, signing or updater behavior without an explicit request.
- Inspect Gradle configuration, build variants, wrapper and CI before choosing build commands. Initialize required submodules when building. Do not invent successful tests or builds.
- Test remote status precedence, local hit/miss, repeated imports, malformed input, profile switching, restart persistence, database migration, cache invalidation, history clearing and smooth scrolling on Android TV. Measure performance rather than assuming timings.
- Preserve upstream license and attribution. Never commit secrets, account data, signing keys, real Takeout files or generated APKs to source control.
- Keep commits descriptive and reviewable. Do not publish releases, tags, or push unrelated changes without an explicit request. Release notes should describe only actual changes in that release.
- Report changed files, test results, limitations and any unverified behavior. Treat this feature description as a plan, not a claim that the feature already exists.
