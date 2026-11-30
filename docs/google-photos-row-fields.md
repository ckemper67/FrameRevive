# What Google sends for each photo of an album

Google publishes no documentation for the rows a shared album page returns. Everything here comes from two places:
what the app and `tools/album_metadata.py` already parse, and the parsers of the open-source clients by xob0t (MIT
licence; see `tools/GOOGLE_PHOTOS_CLIENT_LICENSE.txt`), read on 2026-11-30:

- `Google-Photos-Toolkit`, `src/api/parser.ts` (and test samples under `tests/fixtures/parser/`)
- `google_photos_web_client`, `gpwc/parser.py`
- `gpmc` (mobile API client): searched its protocol definitions for labels, categories and tags; only a "set caption"
  call turned up.

This is an unofficial interface and can change without notice. A position is "confirmed" when a client parser names it
and our census agrees; "guess" when only the values suggest a meaning.

## Our census

`tools/album_row_shapes.py` (read-only, nothing written to disk) counts every position in each photo's row. The first
run was on the favorites album: 261 photos. Positions are written as the row index, then an index inside it; the object
at the end of the row (index 9 in these rows) is the "extras" block, written `9.{key}`.

| Position | Meaning | Status |
|---|---|---|
| 0 | photo id (media key) | confirmed |
| 1.0, 1.1, 1.2 | picture address, width, height | confirmed |
| 2 | capture time, ms | confirmed |
| 3 | content key ("dedup key"): same for the same original file in any album | confirmed |
| 4 | time zone offset, ms | confirmed |
| 5 | time added to the album, ms | confirmed |
| 7 (lists) | ownership and source flags; a 27 means the photo is not the viewer's own | partly confirmed |
| 12 / 13 | first value 20 = partial upload / archived flag | named by clients, not seen in our rows |
| 9.{76647426} | video: duration (ms) first, then sizes | confirmed (2 of 261) |
| 9.{146008172} | live photo: duration (ms) at 1, video address at 3 | confirmed (6 of 261) |
| 9.{163238866} | favorite flag (first value) | named by clients; absent from all 261 rows |
| 9.{396644657} | short caption (text first) | named by clients; absent from all 261 rows |
| 9.{129168200} | location: coordinates and a place name | named by clients; absent from all 261 rows |
| 9.{225032867} | trash time | named by clients, not relevant to an album |
| 9.{318563170} | storage used and whether the original quality was kept | named by clients, not seen |
| 1.9.0 | number from 138 KB to 15 MB on 121 of 261 photos (a list at 1.9 holds it); probably the file size in bytes | guess |
| 6.0 | the same text value on all 261 photos: an album-wide id, so not who added each photo | measured; probably the album's own key |
| 9.{525000002}.0.0 | another single value shared by all 261 photos, longer than 6.0 | measured; album-wide, meaning unknown |
| 9.{101428965}.1 | a different 8-character text code on every photo (starts "vcu" or "vcv" in this album); looks like a sort or sequence token | guess |
| 9.{83148624}, 9.{139842850}, 9.{15}, 1.10, 1.11 | not named by any parser we read | unknown |

## Tags and labels

None of the three clients has a field for tags or content labels, and none appears in our rows. Google's own categories
(people, pets, screenshots, receipts and so on) are used in account searches, not in a shared album page. See
`docs/curation-plan.md` for what the older Google Photos app did with them.

## What would need an account, not a shared link

The per-photo "item info" request returns the filename, file size, camera details, full description, location, upload
source and owner. The clients call it with a signed-in session; the album listing the frame reads does not carry it.

## The favorite flag

The favorite flag (9.{163238866}) is a property of the signed-in viewer's library. It is absent from all 261 rows of
the shared favorites album, which the frame reads without an account. Reading it would need the signed-in route
(`GoogleSessionCookies`), and then the favorites would not need a separate shared album. Not tried; it would have to be
checked against a signed-in response before anything is built on it, and it uses the same unofficial interface.

## Reproducing the census

```
export FRAMEREVIVE_ALBUM_LINK='https://photos.app.goo.gl/...'
python3 tools/album_row_shapes.py                       # shapes, with ids and addresses hidden
python3 tools/album_row_shapes.py --show-hidden         # also the most common ids, keys and text (review before sharing)
```

Picture addresses are never printed. Keep the output in `local/`, which git ignores.
