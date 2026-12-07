# Plan: several albums in one pool

Status: proposed (2026-12-07). Nothing here is built.

Today the frame plays one shared album, plus an optional favorites album. This plan lets the frame play any number
of shared albums (up to a limit) as one pool: a photo from any album is drawn like a photo from any other. It is
separate from `streams-plan.md`, which keeps albums apart and switches between them with a gesture. If streams are
built later, a stream would be a set of albums.

## What an album is

One shared link with its own title, photos, share key, item count, last read time and a `weight`. The weight
defaults to 1.0 and is stored but unused until the drawing algorithm has been tuned (see "Tuning"). There is no
"main" album and no "extra" album: the albums are a list, and the frame plays the union.

The favorites album stays separate. It means "these photos are starred", not "more photos", and its merge (a
favorite hides its twin) runs after the albums are pooled, so a favorite also hides its twin in any album.

## The pool

- Videos are left out, as for favorites.
- The same photo in two albums has a different id in each, so it would show twice. Photos are matched by content key
  (Google's identity for an original file), falling back to the capture time only when exactly one photo has that
  time, the same rule `FavoriteAlbum` uses. The earlier album in the list wins, so the result does not depend on
  which album was read last and a photo keeps its id and play history.
- A photo carries a `source` (which album it came from), set when the album is loaded and never written to JSON. It is
  what click-through share links and, later, the weight read.
- Playback sees one `photos` list, so the deck, memories, collages, pairs, bursts and the blur gate work unchanged.
  History pruning and cache cleanup already work from the combined list.

## What goes away

`mainPhotos`, `mainShare`, `sharedLink`, `albumId` and the "changing album" branch of `sync()`; the single
`fullAlbumCount` and `lastCountCheck` preferences become per-album values in each album's file. Replacing an
album's link becomes remove plus add.

## Files and upgrade

The first album keeps the file name `album.json`, so an update needs no migration and no re-read; later albums are
`album-2.json` and so on. Each file is self-contained (link, title, photos, share key, item count, last read,
weight). The retired signed-in album (an album id with no link) stays as an album with no link: it keeps playing, is
not read again, can be removed, and cannot be added again.

## Managing the list

On the Albums tab of the controls page. Each album is a row with its title, photo count, last read, share of the
pool and **Remove**. There is no per-album refresh: the existing **Refresh albums** button starts a pass at once, as
an add does, and the two-minute pass and hourly refresh do the rest. Links are never shown (they carry the access key); two albums with one title get a
number. "Connect a shared album" becomes "Add an album": the link is checked first with the cheap `sharedCount` request,
so a link that does not open adds nothing. A good link adds the album with a last-known size of -1 and starts a pass
at once (see "Sync"), which reads the new album and checks all the others. Until that read succeeds the album is
listed as "reading" and its photos are not in the pool; if the read fails, the pass retries it like any album whose
size does not match, and the album can be removed meanwhile. The API gets `removeAlbum` (by album id), `sharedAlbum` adds instead of
replacing (the same result when there is one album), and the state snapshot gets an `albums` list.

Removing an album asks for confirmation, and then:

1. its photos leave the pool at once and the deck is rebuilt;
2. its file and cached pictures are deleted (cache cleanup runs now; today it only runs inside a sync);
3. a photo on screen finishes its turn, and back and forward history drops entries that are gone;
4. **its play history is kept for 30 days**, so removing an album by mistake and adding it
   back does not reset what was shown. The ids of a removed album's photos are kept in a small file with the removal
   time, and `PhotoDeck.pruned` treats them as present until it expires.

Removing the last album leaves an empty pool and the setup message, as a fresh install shows. The limit is 5 albums,
because every catalog lives in memory on a slow frame.

## Sync

`sync()` becomes "read one album", called for each album one at a time, so the frame never runs several 15,000-photo
reads at once. New photos in any album get the one-time priority showing.

Today the main album and the favorites album each have their own two-minute timer (`countCheck` and
`favoriteCountCheck`), their own overlap guard, their own last-known size and their own bookkeeping. Both run the same
cheap `sharedCount` check through one `CheckRound`, and they can fire at the same moment. That becomes:

- **One timer and one serial pass.** Every two minutes a single round walks the albums in list order, then the
  favorites album, one `sharedCount` check at a time, each with the usual retries (`CheckSchedule`). One overlap guard
  covers the whole pass. A pass must still end well before the next one starts, so the per-attempt cut-off stays.
- **A changed size queues a read**, and reads run one at a time through the same serial path, so a pass that finds
  two changed albums reads them one after the other.
- **Adding an album starts a pass at once**, without waiting for the timer. A new album's last-known size is -1,
  which no real size equals (an empty album reports 0), so the pass always reads it, and it checks every other
  album while it is there. The timer restarts from that pass, so two passes never run together; a pass already
  running finishes first and the add's pass follows.
- **A read that fails leaves the last-known size unchanged** (-1 for a new album), so the next pass tries again.
  Only a successful read stores the size it was made for.
- **Each album keeps its own last-known size, last check time and last read time in its file**, replacing the
  `fullAlbumCount`, `lastCountCheck`, `observedCount`, `lastFavoriteCountCheck` and `favoriteAlbumCount` values.
- **One failure path.** A failed check logs a `count_error` event naming the album, for every album including
  favorites (today only the main album logs one). A failing album does not stop the pass; the others are still checked.
- **The hourly refresh** reads each album whose last read is older than an hour, one at a time, in the same order.

## Tuning with real data

The simulation is the measuring tool, so the drawing algorithm is tuned offline before anything is wired into the app.

- Catalogs come off the frame with adb, with no read from Google:
  `adb -s 127.0.0.1:5556 exec-out run-as com.framerevive.app cat files/album.json > local/frame-album/album.json`.
  The files hold the share key, so they stay in the ignored `local/` folder and are never printed.
- `AlbumFixture.loadAlbums()` returns a list of `(name, photos, weight)`. `FRAMEREVIVE_ALBUM_DATES` takes a
  comma-separated list of `file[:weight]` and reads either the metadata CSVs or the catalog JSON (`PhotoJson.read`).
  With one file it behaves exactly as now, and the single-album numbers must reproduce.
- The simulation runs the production merge and `PlaybackEngine.buildCycle`, so cross-album duplicates are handled as
  on the frame.
- The report adds, per album: share of the pool, share of slots, photos shown, days reached, and how often a photo
  returns. Once weights exist the same run is repeated at several weights (1, 2, 4) to see what each does to the
  other albums' coverage.
- An album with few photos is drawn in proportion to its size: a 400-photo album beside a 15,500-photo one would be
  about 2.6% of slides. Whether and how the weight changes that is decided from these reports, not in advance.
  Where a weight would act (probably the deck in `PhotoDeck`) is confirmed in Step 0.

## Steps

0. Read `PhotoDeck` and `PhotoLinks`: where a weight would apply, and how click-through picks an album's share key
   (`PhotoLinks.url` takes only an id today).
1. `AlbumSet` and the pure merge (dedupe, order, videos, `source`), with tests that fail without the merge.
2. Multi-album `AlbumFixture` and per-album report; the single-album baseline must match today's numbers.
3. Tune the drawing with real numbers (weight design and defaults), then record them here.
4. Store, per-album sync, the single timer with its serial pass over the albums and favorites, `source` wired
   through, removal with the history keep.
5. Controls page and API, with `FrameWebTest` and `FrameApiTest` cases.
6. Measure deck build ms on the frame (it is 40 to 100 times slower than a Mac) before and after, with one album and
   with two.

## Risks

- `sync()` and `readCatalog()` are the oldest, largest part of `MainActivity`; steps 1 to 3 touch no frame behavior,
  and step 4 should keep single-album behavior identical, checked by the same simulation.
- Memory: five albums of 15,000 photos is more than the frame should hold. The limit and the deck build time are the
  guard; measure in step 6.
- The first two-album numbers use a small album as a stand-in. A real second album can have a very different shape
  (few photos per day, many days), so re-run the report when one is connected.

## Decided (owner, 2026-12-07)

- The limit is 5 albums.
- A removed album's play history is kept for 30 days.
- One timer and one serial pass check every album and the favorites album.

## Open questions

None at the moment.
