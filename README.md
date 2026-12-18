# AllPlay Test (Unlisted · NOT live)

Separate test repository for the new AllForU multi-language plugin.
This is **not** part of the AllForU live repo/index yet. After device testing
and approval, the module moves into `allforu-source` and goes live there.

## Add this test repo in CloudStream

```text
https://raw.githubusercontent.com/RVRBEAST76/allforu-allplay-test/main/repo.json
```

The repo is public-but-unlisted so CloudStream can fetch the raw `.cs3`.
Do not share this URL until the final live release.

## What is in test build v5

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
    - Search works in any language; translations/native titles are also queried
  - Direct source links appear for the title/episode:
    - **Every returned link is shown**, sorted with selected-language matches
      first, then Multi/unknown, then other languages, then preferred quality
    - Status line shows exact selected-language count or clearly says no
      selected-language tag and all languages are shown
    - Every URL row has a **▶ PLAY** button right beside it
- Parallel multi-source engine (all adapters run concurrently; candidates share
  a global bounded concurrency and per-source/per-candidate timeouts):
  - **Installed AllForU providers** — reads `APIHolder.allProviders` at request
    time and calls every installed AllForU VOD provider's own
    `search()` / `load()` / `loadLinks()` (movie, series and anime), searching
    title + original title concurrently. This automatically covers all
    installed AllForU VOD plugin families (42 provider families including the
    four AllOtt providers Netflix / Hotstar / Disney / Prime and the
    Stream4Liv OTT movie catalogue) without bundling them again.
    - Live TV / IPTV / sports / M3U / radio / music / comics / SmartTube /
      rating utility providers are intentionally skipped; they are not VOD
      video sources. MovieBox and LaMovie are skipped in the dynamic path
      because AllPlay embeds them directly.
    - Provider isolation: one broken/slow plugin cannot stop the others
      (6-second per-provider search budget, 12 providers searched at once).
  - **MovieBox** — Tamil / Indian languages + English / original audio; all
    audio tracks returned (not hidden by the selected language).
  - **LaMovie** — Spanish movies / series / anime; always queried, links shown
    in the all-language list.
  - **VidSrc** (`vidsrc.buzz`) — additional built-in TMDB-ID source with no
    plugin requirement: reads server list, resolves play API to HLS streams
    concurrently, and marks them as HLS for the player.
  - **Web Scan** — discovers matching movie/series pages by querying
    Google + Bing HTML/RSS + Yahoo + DuckDuckGo + Brave + Startpage + Ecosia +
    Mojeek + Qwant + Yandex in parallel (short cache), scrapes iframes / video /
    source / meta / JSON-LD / inline media URLs from each page, then resolves
    every embed concurrently.
- Host resolver layer:
  - Uses the CloudStream extractor registry for Doodstream, MixDrop,
    Streamtape, Filemoon, Voe, StreamWish, Streamhide, Fembed, LuluStream,
    Vidsrc/2Embed and other app extractors.
  - Extra direct fallbacks for **Doodstream** (`/d/` + `/pass_md5/` flow) and
    **MixDrop** (`MDCore.wurl` / `wurl`) for rotated/unknown mirrors.
  - Direct `.m3u8` / `.mp4` / `.mpd` links and extractor-declared M3U8/DASH
    links are kept with page Referer + browser User-Agent headers and the
    correct player format.
- Play launches the real CloudStream player with the link's headers
  (`Referer` / `User-Agent`) so MovieBox CDN, VidSrc HLS and embed links play.
- Metadata uses the built-in hidden TMDB key; no API key input.
- Fallback details page in CloudStream is lightweight (does not fetch all
  seasons at once).

## How to test v5

1. Add the repository URL above in CloudStream (or update the existing repo).
2. Install / update **AllPlay Test** to version 5.
3. Make sure the AllForU plugins you want to use are installed and loaded in
   CloudStream. The AllPlay footer shows how many AllForU providers are loaded.
4. Open **Settings** (gear icon) or open the AllPlay plugin.
5. In the settings page use **Movies / Series / Anime** tabs and the search bar.
6. Click a poster/title to open details.
7. Pick a language quick chip, or tap **🌐 ALL LANGUAGES** and search e.g.
   `Tamil`, `ta`, `தமிழ்`, `Spanish`, `es`, `Japanese`, `ja`, `anime`, etc.
8. Wait for the scan status to finish; direct URL links appear, with selected
   language matches at the top and all other available links below.
9. Tap **▶ PLAY** beside a link; CloudStream player should open and play.
10. If any detail/link/play error happens, share the CloudStream **COPY LOG**
    and mention title, selected tab, language and episode.

## Notes / limits

- MovieBox links are multi-language; e.g. Tamil titles can expose
  `Tamil (Original)`, `Tamil` and other audio tracks. All are shown now.
- Installed AllForU coverage depends on which AllForU plugins are installed
  and enabled in the same CloudStream app. AllPlay picks them up dynamically
  at request time; newly installed AllForU VOD providers work without updating
  AllPlay.
- Link language labels come from the provider's link names/source labels,
  otherwise the provider's language code, otherwise `Multi`. Some providers do
  not label audio language; those links still appear under the Multi/unknown
  group and are playable.
- Some titles are not present in every provider; the engine shows every link
  it actually found and never hides non-selected-language links.
- VidSrc HLS streams use opaque `/_stream?id=...` URLs; they are explicitly
  marked as HLS, with page referer and browser/mobile headers. A domain change
  at vidsrc.buzz would require updating the VidSrc adapter.
- Web Scan depends on the search engines being reachable from the device;
  engines often bot-challenge datacenter IPs, so all 11 engine endpoints are
  queried in parallel and merged. If every engine is blocked, MovieBox,
  LaMovie, VidSrc and installed AllForU providers still work independently.
- Generic movie-site scraping can only extract what a page exposes (embed
  iframe, direct media URL, inline player config); heavily obfuscated/DRM or
  login-only sites may yield no link.
- Web Scan caches search results for 10 minutes and pages for 4 minutes;
  first search of a new title can take several seconds, repeats are faster.
- Playback and UI were compiled and packaged in this environment; no Android
  device/emulator is available here, so on-device UI/playback verification is
  still required.
- This test build is still unlisted; do not treat it as the final live plugin.

## Build

```bash
ANDROID_HOME=/opt/android-sdk gradle :AllPlay:assembleRelease
```

Package output: `builds/AllPlay-v5.cs3`
Index: `plugins.json`
