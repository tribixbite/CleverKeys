# GIF Panel Specification

## Overview

Offline GIF panel for CleverKeys keyboard, similar to the emoji panel but displaying animated GIFs from a pre-bundled database. No internet permissions required.

## Status (2026-10-23): SHIPPED — panel, packs, search and insertion are in the release build

The pipeline history below (2025-01 → 2026-02) is kept as written. What actually shipped
differs from the plan in three ways:

- **FTS4, not FTS5.** `gif/GifDatabase.kt` uses FTS4 "for universal Android compatibility —
  FTS5 is not available in android.database.sqlite on all devices/OEM builds". Every FTS5
  mention below is the original plan. Schema V5 adds the `gif_pack_membership` table.
- **Packs are imported, never downloaded.** The app has no `INTERNET` permission. The user picks
  a pack archive with the Storage Access Framework (`ui/settings/io/SettingsGifHandlers.kt`
  `performGifPackImport(uri)` → `GifPackManager.importPackFromUri`). There is no pack download
  manager, no `pack_index.json` discovery and no GitHub-Releases fetch in the app. A ZIP shared
  to or opened with Settings is first classified by its `manifest.json` without extracting it
  (`ui/settings/io/PackArchiveKind.kt`, 2026-12-09): a voice or language pack goes to its own
  import, a ZIP without a recognisable manifest is refused unread. The entries before the manifest
  are expanded only up to the largest importer's cap (512 MiB). A ZIP from another app is imported
  only after the user confirms a prompt naming the pack and the installed pack it would replace
  (`ExternalPackImportDialog.kt`, 2026-12-24); the in-app pickers import directly. The sender's URI
  is opened once, into a private copy (`ui/settings/io/ExternalPackStaging.kt`, 2026-12-25): the
  prompt describes that copy and the confirmed import reads it, with the importer of the kind shown,
  which refuses a manifest with another id. The copy is at most 512 MiB, leaves 64 MiB free, and is
  deleted when the prompt is dismissed or replaced by a newer share, Settings is left, or the import
  ends; the next Settings start deletes what a killed process left. A rotation keeps the prompt, a
  process death drops it. The manifest that counts is the root one; without it, the single one in a
  folder, for language and voice packs only (their importers flatten folders, the GIF one does not).
  Replacing an installed GIF pack from the picker re-reads the document and accepts only the pack the
  "replace?" prompt named. Import order (2026-12-09):
  thumbnails and animations are copied first, then the rows go in one transaction
  (`GifDatabase.swapInPack`) that also removes the pack being replaced; only after the commit are
  the replaced pack's orphaned files deleted. Every copy goes through `ImportFileJournal`, so an
  import that fails anywhere before the commit (any single file included, 2026-12-24) also restores
  the files it had overwritten: the installed pack stays as it was. A replacement keeps the "recently
  used" of the GIFs the new version still has. An archive with two entries for one file, or a
  manifest over 64 KiB, is refused; extracted leftovers of a killed import are deleted by the next
  one after an hour.
- **Several packs at once** (2026-12-28): the picker takes any number of documents. One goes through
  `performGifPackImport` (which can offer "replace?"); several run one after the other as a single
  tracked operation (`performGifPackImports`), each with its own status line (`GifImportStatus.Batch`).
  A failure names its file and does not stop the rest; an installed pack is only reported.
- **Preview-only packs** (2026-12-28, #149): a new pack with no `full/` animations and no `gid:` link
  in its pack.db (`GifDatabase.packHasLinks`) can send nothing. The import returns
  `GifPackImportResult.PreviewOnly` before copying anything and the user is asked, once for all such
  packs of a multi-file import; a pack shared from another app asks in its own prompt.
- **Search order** (2026-12-28, `GifDatabase.executeFtsSearch`): sendable GIFs, then whole-word
  matches, then use count, then id. It ranks every match, so it costs more than the old id order: on the
  130,010-GIF set (SQLite on the dev phone, under load) "cat" 17 → 32 ms, a single letter 146 → 269 ms.
- **Common words** (2026-12-30, `GifDatabase.sanitizeFtsQuery`): MATCH asks for every token, and the packs' `search_text`
  leaves out the pack tools' `STOP_WORDS`. The app drops the same words (`COMMON_WORDS`, pinned to the Python list by
  `GifFtsSanitizerTest`) and the end of a contraction from the MATCH while another word remains; they still count in the
  order, so "oh no" comes before "oh yeah". On the published packs 02-05 and the 130k thumbnails: "this is fine" 0 → 259,
  "thank you" 32 → 1,461. A query of common words only ("how are you") still asks for all of them.
- **Insertion** is `InputConnection.commitContent` of the local animated WebP (API 25+,
  `InputConnectionCompat`, `gif/GifMediaCommit.kt`) with a clipboard fallback when there is no
  connection or URL (`gif/GifInsertPolicy.kt`); thumbnails load from files through
  `gif/GifThumbnailLoader.kt` (no image library since 2026-12-24: Coil brought an HTTP client).
  Thumbnails are ordinary (never `HARDWARE`) bitmaps of at most 600 px on the longer side, cached by
  path; `GifPackManager` calls `GifThumbnailLoader.filesChanged()` after every import, replacement
  and removal, because packs reuse file names and a bind on the main thread must not `stat` a file
  (2026-12-25).
  The category tabs are platform `Button`s: AppCompat widgets log a ThemeUtils error per
  instance in the IME's non-AppCompat theme (`ImePaneWidgetClassesTest`).
- **Grid** (2026-12-24, `GifGridManagerCallbacksTest`): a tap records the use on
  `GifDatabase`'s own scope (`recordGifUsageAsync`), because the same tap closes the pane and
  cancels the grid's coroutines. `onResultsChanged` fires for category loads too (empty query), so
  "No GIFs found" goes when a tab is tapped (`onLoadStarted`) and comes back only if the loaded tab
  is empty; the tab's load and a search cancel each other. The message uses the label colour, or
  black/white where a runtime theme's label cannot be read on its background.
- **Accessibility** (2026-12-24, `PaneAccessibilityJvmTest`, `PaneAccessibilityTest`): tabs act on
  a click (a tap clicks them), each GIF cell and page arrow has a name, an arrow with no page is
  disabled. The page bar is 48dp high on screens at least 480dp tall and 28dp in landscape, where
  the whole pane is about 120dp. The tabs' names are string resources
  (`GifCategory.labelRes`); the database keeps the English `displayName`.

As built (`src/main/kotlin/tribixbite/cleverkeys/gif/`, 12 files): `Gif`, `GifCategory`,
`GifDatabase`, `GifAssetManager`, `GifPackManager`, `GifGridView`, `GifGroupButtonsBar`,
`GifCategoryTapDetector`, `GifInsertPolicy`, `GifMediaCommit`, `GifThumbnailLoader`,
`ImportFileJournal`; layout `res/layout/gif_pane.xml`; the pane is a
`KeyboardReceiver` `PaneType.GIF` content pane opened by `KeyValue.Event.SWITCH_GIF`
(`suggestion-bar-content-pane.md`); settings in `ui/settings/sections/GifPanelSection.kt`.
Original plan status follows.

### Completed (plan, 2026-02-08)
- [x] Giphy API pipeline (118,944 unique GIFs downloaded)
- [x] WebP conversion via ffmpeg (balanced profile: 240px, 10fps, Q55)
- [x] Squoosh optimization (85,954 optimized, avg 46KB, q12 m6 sharp_yuv)
- [x] Thumbnail generation (80px, Q70)
- [x] Kotlin data models (Gif, GifCategory, GifDatabase, GifAssetManager, GifPackManager, GifGridView)
- [x] Pack builder (tar.gz archives with manifest.json, 50MB per pack)
- [x] Pipeline improvements: fixed_width WebP download, adaptive quality, small file skip
- [x] Database builder with slug keyword extraction and pack_id support

### Formerly "Remaining" — all shipped except as noted
- [x] GIF panel layout (`res/layout/gif_pane.xml`)
- [x] Integration with the keyboard content-pane system (`PaneType.GIF`)
- [x] GIF insertion via `commitContent()` + clipboard fallback (`GifInsertPolicy`)
- [x] FileProvider for content URIs
- [~] Pack manager: `GifPackManager` imports packs from a SAF URI; the planned downloader was never built (no INTERNET permission by design)
- [x] Bounded thumbnail loading (32 MB cache, 200 px decode) for memory-safe IME rendering
- Content moderation pass: not tracked here; see `memory/gif-releases-and-legal` notes

---

## Requirements

### Must Have
- [x] Offline-only operation (no INTERNET permission)
- [x] 50,000+ GIFs with keyword/tag metadata (per imported pack set)
- [x] Full-text search — shipped as **FTS4** (see Status)
- [x] Category/group browsing (17 emotion categories)
- [x] Static thumbnails for grid view (memory efficient)
- [ ] Animated preview on selection
- [x] Insert GIF as image to input field (`commitContent`)

### Nice to Have
- [x] Recently used GIFs section (the "Recent" tab, `GifCategory.RECENTLY_USED`, first in `GifGroupButtonsBar`)
- [ ] Favorites/pinned GIFs
- [ ] Skin tone variants (where applicable)
- [ ] GIF quality settings (bandwidth-like for storage)

---

## Data Source: Giphy API

TGIF and other academic datasets were abandoned in favor of Giphy API for better
content quality, richer metadata, and more relevant reaction GIFs.

### Pipeline: `tools/gif_pipeline/pipeline.py`
- **API**: Giphy Search + Trending endpoints (beta key, 100 calls/hr)
- **Categories**: 17 emotion categories (~30 queries each) + trending + popular + viral + universal
- **Download**: Prefers `fixed_width` WebP variant (200px, already WebP, ~80% smaller than original GIF)
- **Processing**: raw download → ffmpeg WebP conversion (if GIF) → squoosh optimization (q12 m6 sharp_yuv)
- **Current stats**: 118,944 downloaded, 85,954 optimized (~3.8GB, avg 46KB/gif)
- **Quality**: P50=36KB, P95=140KB, Max=946KB per optimized file

### Pack Distribution: `tools/gif_pipeline/pack_builder.py`
- **Format**: tar.gz archives containing gifs/, thumbs/, manifest.json
- **Sizing**: 50MB per pack (~1,100 GIFs at avg 46KB)
- **Tiers**: core (top 2K most popular), category-based (per emotion), trending/viral
- **Hosting**: GitHub Releases (max 2GB per asset, no LFS needed)
- **Index**: pack_index.json for app discovery of available packs

---

## Architecture

### File Structure (New Files Only)
```
src/main/kotlin/tribixbite/cleverkeys/gif/
├── Gif.kt                    # Data model (parallel to Emoji.kt)
├── GifCategory.kt            # Category enum with emotion types
├── GifDatabase.kt            # SQLite + FTS4 database handler (plan said FTS5)
├── GifDatabaseHelper.kt      # SQLiteOpenHelper implementation
├── GifGridView.kt            # GridView adapter (parallel to EmojiGridView.kt)
├── GifGroupButtonsBar.kt     # Category buttons (parallel to EmojiGroupButtonsBar.kt)
├── GifSearchManager.kt       # Search coordination
├── GifThumbnailLoader.kt     # Async image loading with caching
├── GifPreviewDialog.kt       # Full-size animated preview
└── GifInsertHelper.kt        # Insert GIF into input field

src/main/assets/
├── gifs.db                   # Pre-built SQLite database (~5MB)
└── gifs/                     # Directory of GIF files
    ├── thumbs/               # Static WebP thumbnails (50KB each avg)
    │   ├── 00001.webp
    │   └── ...
    └── full/                 # Animated WebP files (200KB each avg)
        ├── 00001.webp
        └── ...

res/layout/
└── gif_panel.xml             # GIF panel layout

res/values/
└── gif_categories.xml        # Category names and icons

tools/gif_pipeline/           # Python data processing
├── requirements.txt
├── download_tgif.py          # Download from Hugging Face
├── process_gifs.py           # Convert, resize, generate thumbs
├── build_database.py         # Create SQLite + FTS5 database
└── validate_dataset.py       # Verify integrity
```

### Database Schema

```sql
-- Categories table (17 emotion categories)
CREATE TABLE categories (
    category_id INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    icon TEXT NOT NULL,           -- Category icon emoji
    sort_order INTEGER NOT NULL
);

-- Main GIF metadata table
CREATE TABLE gifs (
    gif_id INTEGER PRIMARY KEY,
    asset_name TEXT NOT NULL UNIQUE,      -- e.g., '00001.webp'
    thumbnail_name TEXT NOT NULL UNIQUE,  -- e.g., '00001_thumb.webp'
    width INTEGER NOT NULL,
    height INTEGER NOT NULL,
    duration_ms INTEGER DEFAULT 0,        -- Animation duration
    file_size INTEGER DEFAULT 0,          -- For storage stats
    created_at INTEGER DEFAULT 0          -- Timestamp
);

-- Many-to-many: GIF to categories
CREATE TABLE gif_category_map (
    gif_id INTEGER NOT NULL,
    category_id INTEGER NOT NULL,
    PRIMARY KEY (gif_id, category_id),
    FOREIGN KEY (gif_id) REFERENCES gifs(gif_id) ON DELETE CASCADE,
    FOREIGN KEY (category_id) REFERENCES categories(category_id) ON DELETE CASCADE
);

-- FTS5 virtual table for search
CREATE VIRTUAL TABLE gifs_fts USING fts5(
    gif_id UNINDEXED,
    search_text,
    content='gifs',
    content_rowid='gif_id'
);

-- Usage tracking (recently used)
CREATE TABLE gif_usage (
    gif_id INTEGER PRIMARY KEY,
    use_count INTEGER DEFAULT 0,
    last_used INTEGER DEFAULT 0,
    FOREIGN KEY (gif_id) REFERENCES gifs(gif_id) ON DELETE CASCADE
);

-- Indexes for performance
CREATE INDEX idx_gif_category ON gif_category_map(category_id);
CREATE INDEX idx_gif_usage ON gif_usage(last_used DESC);
```

### Emotion Categories (from GIFGIF+ research)

| ID | Name | Icon | Example Tags |
|----|------|------|--------------|
| 0 | Recently Used | 🕐 | (dynamic) |
| 1 | Amusement | 😂 | laughing, happy, funny, lol |
| 2 | Anger | 😠 | angry, frustrated, rage, mad |
| 3 | Contempt | 😏 | eye roll, unimpressed, smug |
| 4 | Contentment | 😌 | satisfied, peaceful, relaxed |
| 5 | Disgust | 🤢 | gross, ew, disgusted |
| 6 | Embarrassment | 😳 | facepalm, awkward, cringe |
| 7 | Excitement | 🤩 | excited, yay, celebration |
| 8 | Fear | 😨 | scared, terrified, horror |
| 9 | Guilt | 😔 | sorry, regret, apologize |
| 10 | Happiness | 😊 | happy, smile, joy |
| 11 | Love | 😍 | heart, love, romantic |
| 12 | Pride | 😤 | proud, victory, flex |
| 13 | Relief | 😅 | phew, whew, relieved |
| 14 | Sadness | 😢 | sad, crying, tears |
| 15 | Shame | 😞 | ashamed, hide, disappointed |
| 16 | Surprise | 😲 | shocked, omg, surprised |
| 17 | Approval | 👍 | yes, agree, thumbs up |

---

## Storage Estimates (Actual Measured)

### Per-GIF Storage (optimized via squoosh q12 m6 sharp_yuv)
- **Optimized animated WebP**: avg 46KB (P50=36KB, P95=140KB, max=946KB)
- **Thumbnail** (80px, static WebP): avg ~2KB
- **Average per GIF**: ~48KB total

### Total Storage (86K optimized GIFs)
- **Optimized WebPs**: ~3.8 GB
- **Thumbnails**: ~170 MB
- **Database**: ~7 MB (FTS5)
- **Total**: ~4.0 GB

### Distribution: packs published on GitHub Releases, IMPORTED by the user (no in-app download)
1. **Core Pack** (recommended first install): top 2,000 GIFs (~50MB, 1 pack)
2. **Category Packs**: per-emotion (happy, funny, love, etc.), ~50MB each
3. **Full Collection**: ~78 packs at 50MB each for all 86K GIFs
4. No APK bundling — the user downloads a pack in a browser and imports it with the file picker (SAF)

---

## Implementation Plan

### Phase 1: Data Pipeline [COMPLETE]
1. [x] Giphy API download pipeline (118K GIFs)
2. [x] WebP conversion (ffmpeg libwebp)
3. [x] Squoosh optimization (q12 m6 sharp_yuv, 86K optimized)
4. [x] SQLite FTS5 database builder
5. [x] Pack builder (tar.gz with manifest.json)
6. [x] Kotlin data models (Gif, GifCategory, GifDatabase)
7. [x] Asset/pack managers (GifAssetManager, GifPackManager, GifGridView)

### Phase 2: Pack Generation & Hosting [NEXT]
1. [ ] Generate core pack (top 2K GIFs)
2. [ ] Generate category packs
3. [ ] Rebuild database from optimized/ with Giphy metadata
4. [ ] Upload packs to GitHub Releases
5. [ ] Host pack_index.json for app discovery

### Phase 3: UI Components [SHIPPED]
1. [x] GIF panel XML layout (`gif_pane.xml`)
2. [x] GIF tab in keyboard panel (SWITCH_GIF event)
3. [x] Category browsing (GifGroupButtonsBar.kt)
4. [x] Grid view with bounded thumbnail loading
5. [x] Search bar (FTS4)

### Phase 4: GIF Insertion & Integration [SHIPPED, import instead of download]
1. [x] commitContent() API for GIF insertion
2. [x] FileProvider for content URIs
3. [x] Clipboard fallback for apps that don't support commitContent
4. [x] Recently used tracking (gif_usage table)
5. [x] Pack IMPORT UI in settings (SAF); no download UI

---

## Python Pipeline Tools

### tools/gif_pipeline/
```
pipeline.py         — Continuous Giphy acquisition (download → convert → optimize → cleanup)
process_gifs.py     — GIF to animated WebP conversion via ffmpeg
build_database.py   — SQLite FTS5 database builder with keyword extraction
pack_builder.py     — Generate tar.gz GIF packs for GitHub releases
calc_packs.py       — Quick pack size estimation utility
```

### Pipeline flow
```
Giphy API → fixed_width WebP (200px) → squoosh (q12 m6 sharp_yuv) → optimized/
                                     ↓
                              raw GIF fallback → ffmpeg libwebp → full/ → squoosh → optimized/
```

### Squoosh optimization (squoosh-one.sh)
- Frame extraction: `webpmux -get frame`
- Re-encode each frame: `cwebp -q <adaptive> -m 6 -sharp_yuv`
- Reassemble: `webpmux -frame ... -loop 0`
- Adaptive quality: q12 for <20 frames, q10 for 20-50, q8 for >50
- Skip files <30KB (copy as-is, re-encoding hurts quality)
- Keep-smaller: if output > input, keep input

### Requirements
```
Pillow>=10.0.0
requests>=2.28.0
python-dotenv>=1.0.0
tqdm>=4.0.0
```

---

## Testing Strategy

### Unit Tests
- Database queries and FTS5 search
- Category filtering
- Usage tracking

### Integration Tests
- GIF loading and display
- Thumbnail caching
- Search results accuracy

### Manual Tests
- Scroll performance with 100+ thumbnails
- Memory usage monitoring
- GIF insertion to various apps

---

## Open Questions

1. **Giphy License**: Giphy API TOS allows display in apps; redistribution as
   pre-packaged assets needs legal review for commercial use
2. **Content Moderation**: Pipeline uses `rating=pg-13` filter; may need
   additional NudeNet/CLIP pass for build-time content filtering
3. **Cold Start**: First pack download UX — show placeholder grid? Download progress?
4. **commitContent() Support**: Not all apps support it; need clipboard fallback path

---

## References

- [Giphy API Docs](https://developers.giphy.com/docs/api/)
- [Android commitContent() API](https://developer.android.com/reference/android/view/inputmethod/InputContentInfo)
- [Android FTS5 Documentation](https://www.sqlite.org/fts5.html)
- [Animated WebP Support](https://developers.google.com/speed/webp)
- [libwebp Tools](https://developers.google.com/speed/webp/docs/using)
