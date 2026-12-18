# AllPlay Test (Unlisted · NOT live)

Separate test repository for the AllForU multi-language plugin.
This is **not** part of the AllForU live repo/index yet. After device testing
and approval, the module moves into `allforu-source` and goes live there.

## Add this test repo in CloudStream

```text
https://raw.githubusercontent.com/RVRBEAST76/allforu-allplay-test/main/repo.json
```

The repo is public-but-unlisted so CloudStream can fetch the raw `.cs3`.
Do not share this URL until the final live release.

## What is in test build v6

- Plugin name: **AllPlay Test** (working name — final name can be changed)
- **No separate Home catalogue / Home rails.** Everything is inside the
  full-screen AllPlay settings page.
- In-settings browser:
  - Movies / Series / Anime tabs with TMDB poster grid
  - Search bar for movie / series / anime
  - Click a poster/title → title details (poster, plot, year, rating, genres)
  - Series/Anime season + episode chips
  - Quality chips (Auto, 480p, 720p, 1080p, 4K)
  - **197 languages** (196 ISO / regional languages + Multi):
    - Quick chips for popular languages, plus **🌐 ALL LANGUAGES** button
    - Searchable picker by language name, ISO code, or native script
    - Selected-language translation / localized TMDB title is searched first
  - Direct source links appear after TMDB details (including aliases and IMDb
    id) are loaded:
    - **Every returned link is shown**, sorted with selected-language matches
      first, then Multi/unknown, then other languages, then preferred quality
    - Status line shows exact selected-language count or clearly says no
      selected-language tag and all languages are shown
    - Every URL row has a **▶ PLAY** button right beside it

## v6 source fixes (the main changes)

- **TMDB metadata repaired.** The old built-in TMDB key was expired. AllPlay
  now uses a valid v4 Read Access Token first and automatically rotates to a
  valid v3 API key if needed. Details now include **alternative titles,
  translations and IMDb id**, and every source receives those aliases.
- **Installed AllForU providers now actually load.** The dynamic source reads
  the active runtime registry (`APIHolder.apis`) **and** the legacy
  `APIHolder.allProviders`, unions/deduplicates them, then searches each
  installed AllForU VOD provider. MovieBox/LaMovie are skipped in the dynamic
  path because AllPlay embeds them directly.
- **Provider search no longer discards partial results.** Each query has its
  own timeout and results are kept as they arrive; a slow query/provider cannot
  wipe out links that already came back. 16 providers are searched in parallel.
- **Alias-aware matching and TMDB matching.** Selected-language title, English
  title, original title, translations and alternative titles are all queried
  and scored (accent/punctuation normalized, year/episode aware). This fixes
  titles such as `Ley y Orden` / `Malcolm`.
- **LaMovie repaired.** Only the requested movie or season/episode is looked up
  instead of downloading every season; alias/punctuation query variants are
  tried; anime movies are no longer treated as series; Voe is retained and the
  **Vimeos POST challenge is now solved** (`X-XVS-Playback` header included).
- **Web Scan rebuilt.**
  - Primary discovery uses **SearXNG JSON** (`searxng.world` plus fallbacks);
    normal engines (Google/Bing/Yahoo/DDG/Brave/Startpage/Ecosia/Mojeek/Qwant/
    Yandex) still run in parallel. Low-quality SearXNG noise is filtered, while
    direct OK.ru/Dailymotion results are kept.
  - Queries include the selected-language alias, streaming query, `1x1`-style
    episode query and a direct `ok.ru` query.
  - Results are ranked by title/alias, year, episode, streaming words and known
    playable hosts. Search hits that clearly advertise a different episode are
    rejected rather than returning the wrong episode.
  - Pages are scraped for iframes, `data-*` player attributes, JSON-LD, inline
    script URLs and raw `.m3u8/.mp4/.mpd` links; one nested embed level is
    followed.
- **New direct resolvers:** OK.ru (VIDEOEMBED → HLS), Dailymotion
  (player metadata → HLS/MP4), Vimeos (POST challenge → HLS) and Voe, in
  addition to the CloudStream extractor registry.
- **VidSrc completely removed** from the source registry, link list, UI and
  docs.
- **Metadata before scan.** The in-settings search now waits for enriched TMDB
  details (aliases/translations) and the first season/episode list before
  scanning, so the first scan already uses the best query set.

## How to test v6

1. Add/update the repository URL above in CloudStream.
2. Install or update **AllPlay Test** to version 6.
3. Make sure the AllForU VOD plugins you want are installed and loaded in the
   same CloudStream app. The AllPlay footer shows the detected provider count.
4. Open **Settings** (gear icon) or open the AllPlay plugin.
5. Use **Movies / Series / Anime** tabs and the search bar.
6. Click a poster/title; wait for details and the first source scan.
7. Pick a language quick chip or **🌐 ALL LANGUAGES**; choosing a language
   re-runs the scan with its localized title.
8. Pick a season/episode for series/anime.
9. Tap **▶ PLAY** beside any link.
10. If a title returns no link, share CloudStream **COPY LOG** with the title,
    tab, language and season/episode. The log includes
    `AllPlay/Engine`, `AllPlay/Installed`, `AllPlay/WebScan` diagnostics.

## Notes / limits

- Installed AllForU coverage depends on which plugins are installed and loaded.
  AllPlay picks them up dynamically; newly installed VOD providers work without
  updating AllPlay.
- Link language labels come from provider link names/source labels, otherwise
  the provider language, otherwise `Multi`. Providers that do not label audio
  still appear under Multi/unknown and are playable.
- Some titles are not present in every source. AllPlay shows every link it
  actually found and does not hide non-selected-language links.
- Web Scan depends on search engines/sites being reachable from the device.
  SearXNG and some engines can be blocked or rate-limited per IP. MovieBox,
  LaMovie, Vimeos/OK.ru/Dailymotion and installed AllForU providers work
  independently.
- Generic scraping can only extract what a page exposes. DRM, login-only,
  CAPTCHA or heavily obfuscated players may still return no link.
- Playback and UI are compiled and packaged here; no Android device/emulator is
  available in this environment, so on-device verification is required.
- This test build remains unlisted. AllOtt v12 and the production repo/index
  are untouched.

## Build

```bash
ANDROID_HOME=/opt/android-sdk gradle :AllPlay:assembleRelease
```

Package output: `builds/AllPlay-v6.cs3`
Index: `plugins.json`