# AllPlay Test (Unlisted · NOT live)

Separate test repository for the new AllForU multi-language plugin.
This is **not** part of the AllForU live repo/index yet. After device testing
and approval, the module moves into `allforu-source` and goes live there.

## Add this test repo in CloudStream

```text
https://raw.githubusercontent.com/RVRBEAST76/allforu-allplay-test/main/plugins.json
```

The repo is public-but-unlisted so CloudStream can fetch the raw `.cs3`.
Do not share this URL until the final live release.

## What is in test build v1

- Plugin name: **AllPlay Test** (working name — final name can be changed)
- Full-screen premium setup page:
  - Movies / Series / Anime tabs
  - Separate language and quality preferences per tab
  - TMDB API key field (v3 API key or v4 Read Access Token)
  - Test Connection button
  - Save & Apply
- TMDB metadata:
  - Home rails: Movies, Series, Anime
  - Full title search
  - Movie details, poster, plot, year, rating, genres
  - Series details with real seasons + episodes
- Source-engine scaffold:
  - Source adapter interface, host resolver hook, language/quality ranking
  - 0 adapters registered in v1 (no direct links yet)

## How to test v1

1. Add the repository URL above in CloudStream.
2. Install **AllPlay Test** and open it.
3. Open **Settings** (gear icon or the AllPlay Settings card).
4. Paste a free TMDB API key (or v4 Read Access Token), tap **TEST CONNECTION**.
5. Pick languages and quality for each tab, tap **SAVE & APPLY**.
6. Reopen Home and test Movies / Series / Anime rails, search and details.
7. Playback currently returns no links until source adapters are added.

## Needed for test build v2 (playback)

1. 2–3 source site URLs (Tamil / Spanish / Anime) that should be supported.
2. One sample title page + one sample player/direct-link page per site.
3. Language priority (e.g. Tamil → English → Multi).
4. Confirm the final plugin name (AllPlay is only the working title).

## Build

```bash
ANDROID_HOME=/opt/android-sdk gradle :AllPlay:assembleRelease
```

Package output: `builds/AllPlay-v1.cs3`
Index: `plugins.json`
