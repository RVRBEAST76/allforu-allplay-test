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

## What is in test build v4

- Plugin name: **AllPlay Test** (working name — final name can be changed)
- **No separate Home catalogue / Home rails.** Everything is inside the
  full-screen AllPlay settings page.
- In-settings browser:
  - Movies / Series / Anime tabs with TMDB poster grid
  - Search bar for movie / series / anime
  - Click a poster/title → title details (poster, plot, year, rating, genres)
  - Series/Anime season + episode chips
  - Language chips (Tamil, English, Hindi, Telugu, Malayalam, Kannada,
    Spanish, Japanese, Korean, Multi)
  - Quality chips (Auto, 480p, 720p, 1080p, 4K)
  - Selecting a language immediately loads direct URL links
  - Every URL row has a **▶ PLAY** button right beside it
- Parallel multi-source engine (all adapters run concurrently; candidates are
  resolved with bounded concurrency and per-source/per-candidate timeouts):
  - **MovieBox** — Tamil / Indian languages + English / original audio
  - **LaMovie** — Spanish movies / series / anime
  - **Web Scan** — discovers matching movie/series pages by querying
    Google + Bing HTML/RSS + Yahoo + DuckDuckGo in parallel (with short
    cache), scrapes iframes / video / source / meta / JSON-LD / inline media
    URLs from each page, then resolves every embed concurrently.
- Host resolver layer:
  - Uses the CloudStream extractor registry for Doodstream, MixDrop,
    Streamtape, Filemoon, Voe, StreamWish, Streamhide, Fembed, LuluStream,
    Vidsrc/2Embed and other app extractors.
  - Extra direct fallbacks for **Doodstream** (`/d/` + `/pass_md5/` flow) and
    **MixDrop** (`MDCore.wurl` / `wurl`) for rotated/unknown mirrors.
  - Direct `.m3u8` / `.mp4` / `.mpd` links are kept with page Referer +
    browser User-Agent headers.
- Play launches the real CloudStream player with the link's headers
  (`Referer` / `User-Agent`) so MovieBox CDN and embed links play.
- Metadata uses the built-in hidden TMDB key; no API key input.
- Fallback details page in CloudStream is now lightweight (does not fetch all
  seasons at once).

## How to test v4

1. Add the repository URL above in CloudStream (or update the existing repo).
2. Install / update **AllPlay Test** to version 4.
3. Open **Settings** (gear icon) or open the AllPlay plugin.
4. In the settings page use **Movies / Series / Anime** tabs and the search bar.
5. Click a poster/title to open details.
6. Select a language (e.g. **Tamil**); direct URL links appear in the list.
7. Tap **▶ PLAY** beside a link; CloudStream player should open and play.
8. If any detail/link/play error happens, share the CloudStream log.

## Notes / limits

- MovieBox links are multi-language; e.g. Tamil titles can expose
  `Tamil (Original)` and `Tamil` tracks.
- Some titles are not present in MovieBox/LaMovie or may not have the selected
  language; the UI shows available languages as a fallback.
- LaMovie links use CloudStream's built-in extractor registry.
- Web Scan depends on the search engines being reachable from the device;
  Google/Bing often bot-challenge datacenter IPs, so Bing RSS / Yahoo /
  DuckDuckGo are queried in parallel and merged.  If every engine is blocked,
  MovieBox and LaMovie still work independently.
- Generic movie-site scraping can only extract what a page exposes (embed
  iframe, direct media URL, inline player config); heavily obfuscated/DRM or
  login-only sites may yield no link.  Web Scan filters out unrelated results
  and adult hosts, and labels unknown-language links so they still appear
  under the selected language fallback.
- Web Scan caches search results for 10 minutes and pages for 4 minutes;
  first search can take a few seconds, repeat searches are faster.
- This test build is still unlisted; do not treat it as the final live plugin.

## Build

```bash
ANDROID_HOME=/opt/android-sdk gradle :AllPlay:assembleRelease
```

Package output: `builds/AllPlay-v4.cs3`
Index: `plugins.json`
