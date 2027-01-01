# AGENTS.md

## Project and scope
- This is a fork of yuliskov/SmartTube for Android TV and TV boxes. Keep upstream compatibility and minimize merge conflicts.
- Follow existing Java, Android XML, Gradle and module conventions. Prefer Java for new history code; use Android's built-in SQLite APIs rather than adding dependencies without a demonstrated need.
- Inspect existing code and nested instructions before editing. The main modules are common and smarttubetv; settings.gradle also references SharedModules, MediaServiceCore and ExoPlayer. Do not modify submodules unnecessarily.

## Branch strategy
- Keep master aligned with yuliskov/SmartTube master; never commit fork-specific changes there.
- Develop and build SmartTube History on history. Merge upstream updates into history after syncing master, preserving the History version and signing configuration.
- Create feature/* or fix/* branches from clean master for upstream contributions. Port only relevant code; exclude fork branding, signing, versioning and CI changes from upstream pull requests.
- Never force-push history or rewrite published work without explicit approval.

## Fork test builds
- Use only the existing stfdroid flavor for fork test APKs. Keep its applicationId exactly app.smarttube.fdroid and its display name SmartTube History.
- Build only :smarttubetv:assembleStfdroidRelease using the dedicated History signing key. Debug builds must use that same key if intended for installation over History. Do not use unqualified assemble tasks or build stable/beta APKs for fork testing.
- Keep upstream ststable and stbeta flavors unchanged. The manual GitHub Actions workflow .github/workflows/CI.yml on history builds stfdroid only. Select history when dispatching test builds.
- CI must require HISTORY_KEYSTORE_BASE64, restore the dedicated keystore temporarily, verify APK signatures against its certificate, and clean up signing files. Never silently fall back to a newly generated debug key.
- For each new distributable test APK, increment the stfdroid-only versionCode by at least one relative to the last distributed build and increment the History suffix of versionName (e.g. 33.08-history1). Set the values before building; retry failed builds with the same version. Do not increment for documentation-only changes or ordinary commits. Preserve monotonic versionCode across upstream updates. Record the successful build version and commit; do not claim a version was built until CI succeeds.
- The official F-Droid app cannot coexist with this fork under the same package ID; keep test APK signing consistent across upgrades.

## Persistent watch history (planned feature)
- Preserve Google's explicit playback status as authoritative. Only look up local fallback status when remote status is absent; distinguish absent from explicit zero/reset where the data model allows.
- The local fallback marker is fixed blue (#2196F3). Store a binary seen marker for observed remote or local playback of at least 90% and retain the last active local profile on logout; do not combine accounts. Never record private playback or previews.
- Keep existing playback-position cache and resume behavior intact. Store durable history separately, keyed by account/profile and video ID, using indexed SQLite queries.
- Defer browse history work to the selected and next row; when navigating sidebar headers wait 1000 ms and cancel obsolete work. Process playlists in blocks of at most 100 videos. Collect missing-status IDs per active viewport and query in bounded batches off the UI thread. Keep existing 2,000-entry positive/negative cache semantics, using Boolean values; playback writes remain immediate. Avoid N+1 queries, full database scans and unbounded RAM caches. Invalidate cached misses on writes/imports. Prevent stale results after profile changes or card recycling.
- Support at least 40,000 history entries without automatic eviction. Test larger datasets and low-memory TV devices.
- Import Google Takeout JSON/HTML history additively, with streaming or bounded parsing, validated video IDs, transactions and deduplication. Repeated imports must be safe and must never change native playback positions. Preserve valid original Takeout timestamps and merge duplicate markers using the oldest known timestamp. Subsequent playback must not advance the oldest recorded timestamp. If a date cannot be parsed, use the import timestamp only for new records.
- Local history is binary: store only profile, video ID and oldest recorded timestamp. All local seen markers use a full blue bar; it does not represent actual completion or resume position. Import Takeout entries as seen even when completion is unknown. Ignore legacy backup progress; preserve all existing markers and timestamps during database migration.
- Record new local playback and observed remote watch status automatically. Allow opt-in, read-only startup capture of the latest 50/100/200 history items (default off, limit 100), once per process when signed in. Check local membership before remote progress for startup and explicit history browsing; ordinary browse surfaces check the 90% threshold first, preserve existing timestamps, and stop on profile change or disabled sync. Do not implement full history synchronization.
- Keep local history private, on-device, isolated by profile; provide explicit import, export and clear controls. Do not log history contents, tokens or personal data. Do not send imported views to Google automatically.
- Integrate with existing card rendering and settings; preserve D-pad navigation, focus, accessibility, localization and support for the project's existing Android versions.

## Development and verification
- Keep changes focused; separate refactors from feature work. Do not change unrelated playback, networking, dependencies, application IDs, signing or updater behavior without an explicit request.
- Inspect Gradle configuration, build variants, wrapper and CI before choosing build commands. Initialize required submodules when building. Do not invent successful tests or builds.
- Test remote status precedence, local hit/miss, repeated imports, malformed input, profile switching, restart persistence, database migration, cache invalidation, history clearing and smooth scrolling on Android TV. Measure performance rather than assuming timings.
- Preserve upstream license and attribution. Never commit secrets, account data, signing keys, real Takeout files or generated APKs to source control.
- Keep commits descriptive and reviewable. Do not publish releases, tags, or push unrelated changes without an explicit request. Release notes should describe only actual changes in that release.
- Report changed files, test results, limitations and any unverified behavior. Treat this feature description as a plan, not a claim that the feature already exists.
