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
- A photo carries a `source` (the position of its album in the list), set by the merge and never written to JSON. The
  first album's photos are not copied for it. It is what the weight and the per-album report read; click-through links
  do not need it, because `PhotoLinks.url` opens a photo by its library id alone, with no album key.
- Playback sees one `photos` list, so the deck, memories, collages, pairs, bursts and the blur gate work unchanged.
  History pruning and cache cleanup already work from the combined list.

## What goes away

`mainPhotos`, `mainShare`, `sharedLink`, `albumId` and the "changing album" branch of `sync()`; the single
`fullAlbumCount` and `lastCountCheck` preferences become per-album values in each album's file. Replacing an
album's link becomes remove plus add.

## Files and upgrade

The first album keeps the file name `album.json`, so an update needs no migration and no re-read; later albums are
`album-<id>.json` with a short random id that is never reused for another album. Each file is self-contained (link, title, photos, share key, item count, last read,
weight). The retired signed-in album (an album id with no link) stays as an album with no link: it keeps playing, is
not read again, can be removed, and cannot be added again.

## Managing the list

On the Albums tab of the controls page. Each album is a row with its title, photo count, last read, share of the
pool and **Remove**. There is no per-album refresh: the existing **Refresh albums** button starts a pass at once, as
an add does, and the two-minute pass and hourly refresh do the rest. Links are never shown (they carry the access key); two albums with one title get a
number. "Connect a shared album" becomes "Add an album": the link is checked first with the cheap `sharedCount` request,
so a link that does not open adds nothing. A good link is read in full at once, and the album joins the list only when
that read succeeds, so a failed add leaves nothing half-added (the status line says "Loading the new album" meanwhile,
and the others keep playing); a pass then checks the other albums. The API gets `removeAlbum` (by album id), `sharedAlbum` adds instead of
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
- **Adding an album reads it at once**, without waiting for the timer, and starts a pass when the read is over, which
  checks every other album. A pass asked for while one is running waits for it, so two never run together. An album
  with no stored size (below 0) is always read whatever a check says; an empty album reports 0, which is a size.
- **A read that fails leaves the stored size and read time unchanged**, so the next pass tries again. Only a
  successful read stores them. The frame's own album, which has no stored size, takes it from the old `fullAlbumCount`
  setting, so the first start after an update reads nothing.
- **The play order is saved** (`albums-order.txt`, one id per line), because the albums' ids are random and the order
  decides which album keeps a photo that two hold. The legacy album comes first when there is no saved order.
- **Each album keeps its own last-known size, last check time and last read time in its file**, replacing the
  `fullAlbumCount`, `lastCountCheck`, `observedCount`, `lastFavoriteCountCheck` and `favoriteAlbumCount` values.
- **One failure path.** A failed check logs a `count_error` event naming the album, for every album including
  favorites (today only the main album logs one). A failing album does not stop the pass; the others are still checked.
- **The hourly refresh** reads each album whose last read is older than an hour, one at a time, in the same order.

## Tuning with real data

The simulation is the measuring tool, so the drawing algorithm is tuned offline before anything is wired into the app.

- Catalogs come off the frame with adb, with no read from Google:
  `adb -s 127.0.0.1:5556 exec-out run-as com.framerevive.app cat files/album.json > local/frame-album/album.json`,
  then `python3 tools/catalog_to_metadata.py local/frame-album/album.json` writes `album.csv` beside it in the metadata
  format. (Unit tests have no `org.json`, so the simulation reads the CSV, which also holds no link or key.) The
  catalogs hold the share key, so they stay in the ignored `local/` folder and are never printed.
- `AlbumFixture.loadAlbums()` returns a list of albums with their weights. `FRAMEREVIVE_ALBUM_DATES` takes a
  comma-separated list of `file[:weight]`; with one file or none the single-album tests behave exactly as before.
  Run: `FRAMEREVIVE_SECONDS=240 FRAMEREVIVE_AWAKE_HOURS=16 FRAMEREVIVE_ALBUM_DATES=local/frame-album/album.csv,local/frame-album/favorites-album.csv ./gradlew :app:testDebugUnitTest --tests '*RealAlbumSimulation.multiAlbumReport' --rerun -i`.
- The simulation runs the production merge and `PlaybackEngine.buildCycle`, so cross-album duplicates are handled as
  on the frame.
- The report adds, per album: share of the pool, share of slots, photos shown, days reached, and how often a photo
  returns. Once weights exist the same run is repeated at several weights (1, 2, 4) to see what each does to the
  other albums' coverage.
- An album with few photos is drawn in proportion to its size: a 400-photo album beside a 15,500-photo one would be
  about 2.6% of slides. Whether and how the weight changes that is decided from these reports, not in advance.
  Where a weight acts is in "What Step 0 found" below.

## What Step 0 found (2026-12-07)

- Click-through links need no album key (see "The pool"), so a per-album share key is not needed for them.
- `PhotoDeck.deck` already takes a `weight` (an acceptance probability from 0 to 1, used for the recency bias). It acts
  only on photos that have never been shown. Once every photo has been shown, the deck is plain least-recently-shown,
  with no weight, and that is where the frame spends nearly all its time. A multiplier therefore has two jobs: how
  often a never-shown photo is drawn, and how soon a shown photo is due again (for example by scaling the time since
  it was last shown by the album's weight). A probability cannot exceed 1, so a weight above 1 means scaling the others
  down. Step 3 tries both against the real data.
- The memories, favorites and pair-partner pools are built outside the deck (`PhotoSelection.playlist`,
  `PlaybackEngine.favoriteDeck`, `PairPlan`), so the weight has to be checked in each of them, not only in the deck.

## What Step 3 found (2026-12-07)

Measured with the real catalog (15,389 photos in the pool) and a 132-photo trip album dated three years back, at 240 s a
photo and 16 awake hours, steady state (rounds 100 to 300):

| Trip weight | Trip slides a day | Per-photo rate against the main album | Main album slides a day |
| --- | --- | --- | --- |
| 1 | 1.2 | 0.61 | 237 |
| 2 | 3.3 | 1.63 | 236 |
| 4 | 8.8 | 4.5 | 230 |
| 8 | 14.8 | 7.7 | 225 |

- A trip that is only five dense events sits below the main album at weight 1, because a cycle takes at most 3 frames
  of an event. About 3 would give 5 to 7 slides a day (not run).
- In the first pass the weight lifts the share of a never-shown album (27% of the trip shown after 25 days at weight 1,
  82% at weight 8). Inside its memory window an album gets 3% to 4% of the slots at any weight, so weights matter
  least there.
- The weight could not act after the first pass until `Bursts.thin` was fixed: it counted a shown frame as its own
  neighbour, so a burst already shown could not play again when a cycle held more than 3 of its frames. With weight 8 the
  deck picked the trip's frames 26,645 times in 300 rounds and thinning dropped 99% of them. The fix is in its own
  commit and also helps a single album: after 300 rounds the average plan is 191 slots instead of 102, with 50% of the
  deck's picks thinned instead of 74%, and fewer near-identical frames shown together (1.9% against 2.9%).
- Plans still shrink slowly after the whole album has been shown (an event with many frames fills the front of the
  deck and only 3 frames of it get in). That is a separate effect, not addressed here.

## Steps

0. Done: see above.
1. Done: `AlbumPool.merge` (`AlbumPool.kt`) with ten tests in `AlbumPoolTest`.
2. Done: `AlbumFixture.loadAlbums`, `RealAlbumSimulation.multiAlbumReport` and `tools/catalog_to_metadata.py`. The
   single-album code path is unchanged (same ids, same report), but the before and after numbers were not diffed.
3. Done (2026-12-07): `AlbumWeights`, taken by `PhotoDeck.deck`, `PhotoSelection.playlist` and `PlaybackEngine.buildCycle`
   (equal weights change nothing). Results are in "What Step 3 found".
4. Done (2026-12-07): the store and its wiring (4a, on the frame and checked), then the single timer with its serial
   pass, `readAlbum`, add and remove, and the 30-day history keep (4b and 4c).
5. Done (2026-12-07): the Albums tab lists each album with a Remove that asks first, and "Add an album" replaces
   "Connect a shared album"; the API state has an `albums` list and the actions `sharedAlbum` (adds) and
   `removeAlbum`. There is no weight setting on the page yet; every album's weight is 1.0.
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
