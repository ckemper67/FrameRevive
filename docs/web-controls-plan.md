# Controls page: a rethink

Written 2026-11-26, revised 2026-11-29 for the favorites and saved-collage work built since, and for the
decision on five tabs.

**Status (2026-11-29, branch `controls-tabs`).** Built: the five tabs and their addresses; the section-aware
save; one Refresh albums button; the favorites album size check; the JSON interface (`/api/state`,
`/api/settings/<section>`, `/api/action/<name>`, `/api/diagnostics`); every live part of the page drawn by the page
script from the typed state; auto-save for switches, menus and sliders with a Save bar for typed fields; the
Fine tuning fold and two renamed settings. The Home layout fit (step 3: picture and buttons above the fold at 360 px, checked in a 360 px frame in headless Chrome) and a QR code
beside the controls address. Not built: a one-line health notice on every tab and a check on a real phone (step 5). The page no longer works without script: only the Home tab
was ever visible without it, and its live parts are now drawn by the script too.

## What is wrong today

The controls page has three tabs: Everyday, Setup, Debug and updates.

- **Everyday is far too long.** It holds about 25 settings in five cards: the picture and its buttons, the album summary,
  Playback and display (about 11 settings), Sleep schedule (which also holds hand gestures and the star button), Holiday
  decorations, and Photo mix. On a phone that is several screens of scrolling before the reader finds what they came for.
- **Setup is now long too.** It started as "connect an album" and has grown the favorites album, Saved collages, Stars not yet in
  Google, Favorites backup and the controls address.
- **The tabs mix kinds of task.** The frequent job (look at the picture, go next, favorite) sits above rarely used tuning.
- **Favorites are in five places.** The Favorite button and its two status lines (Everyday, top), the share setting (Everyday,
  Photo mix), the favorites album link (Setup), and Saved collages, Stars not yet in Google and the backup (Setup). "Preview
  collage" is under Debug while the collage settings are under Everyday.
- **Hardware settings are in the wrong card.** Hand gestures and the star button sit inside "Sleep schedule".
- **Names describe the code, not the task.** "Photo mix", "Memories window (+/- days)", "Favor newer photos" and "Skip blurry
  photos" need the reader to know how the frame chooses pictures.
- **One big form.** Everything on Everyday saves with one button.

## Who uses it and for what

| Job | How often | Today |
|---|---|---|
| See what is on the frame, go next or back, pause, favorite, open it in Google Photos | Often | Top of Everyday |
| Check the frame is healthy, refresh the album | Sometimes | Top of Everyday and Debug |
| Work through the stars not yet in Google | Sometimes | Setup |
| Brightness, seconds per photo, sleep times | Now and then | Everyday, middle |
| How pictures look: fill, blur, dates, pairs, collages | Rarely | Everyday, middle |
| What it chooses: recent vs memories, favorites share | Rarely | Everyday, bottom |
| See, download or delete a saved collage | Rarely | Setup |
| Connect or change an album, favorites album, favorites backup | Once | Setup |
| Update the app, read diagnostics, pairing help | Rarely | Debug |

The page should make the first rows effortless and keep the last rows out of the way.

## Proposed pages

Five tabs: **Home**, **Display**, **Playlist**, **Albums**, **Advanced**. Their addresses are `#home`, `#display`, `#playlist`, `#albums` and `#advanced`. The tab bar fits one phone width. Albums is a tab of
its own because more albums may be added later.

### 1. Home (the picture controls)

The page the owner lands on. It should fit one phone screen with no scrolling.

- The health line (only expands when something needs attention).
- The picture, its caption, and the Google Photos link on click.
- One row: Previous, Pause or Resume, Next, Favorite (the star fills when the photo is a favorite).
- Playback state ("Playing", "Loading photo").
- One line for the favorites state (the summary and the last favorite action, as today), and Refresh album.
- The album title and the photo and waiting counts shrink to one line that links to Albums.
- No settings, no Save button.

```
+-------------------------------+
| Working normally              |
+-------------------------------+
|        [ the picture ]        |
|  March 4, 2021                |
| [Prev] [Pause] [Next] [*Fav]  |
| Playing - 12 favorites        |
| Family album, 3,204 photos    |
| Refresh album                 |
+-------------------------------+
```

### 2. Display (how the frame looks and behaves)

All the settings about the screen and the box itself, in short cards:

- **Pictures:** seconds per photo, fill the screen, blurred background, gentle transitions, show pairs, photo dates and where
  they go, holiday decorations (with the automatic dates folded).
- **Screen and sleep:** daytime brightness, ambient light sensor, nightly sleep schedule and its two times, the frame clock.
- **Buttons and gestures:** hand gestures and the star button (what a short press does). Moved out of "Sleep schedule".

One Save for the page. "Holiday decorations" and "Buttons and gestures" can fold behind a "More" disclosure if the page is
still too long.

### 3. Playlist (what the frame chooses to show)

The curation settings, written as questions the owner can answer:

- **Your album** (photo counts, recent and memory split, waiting to display) at the top, as it explains the settings below.
- **How much is new:** recent vs memories, the memories window.
- **Favorites:** how often (the share). It also sets how often a saved collage replays, so the note says so. One setting, one
  place, next to the favorites summary.
- **Collages:** on or off, how often, the themes, and Preview collage with its last result (moved from Debug).
- **Fine tuning** (folded): favor newer photos, skip blurry photos, automatic preloading, and the preloading status.

### 4. Albums

Everything about where pictures come from and what the owner has kept. It is a list of cards, so another album can be added
later as one more card.

- **Photo albums:** the connected shared album (title, counts, source, last refreshed, refresh, album errors) and "Connect
  or switch the shared album". The old saved-session notice stays here.
- **Favorites** (a heading, with these in order):
  - The favorites album: link, connect, check again, and its summary.
  - Stars not yet in Google (the collapsed list with links).
  - Saved collages (thumbnail, download, delete).
  - Favorites backup and restore.

Favorites live here because they are the part the owner keeps and, through Google, sources: an album, a to-do list of stars to
add to it, and the owner's saved items. Only the two things that change behavior stay elsewhere: the Favorite button on Now
and the share on Playlist. If albums multiply, Favorites remains one heading below them.

### 5. Advanced

For the rare job and for support.

- Connection and activity, the last gesture and power events, diagnostics and the copy button.
- App update.
- Controls address and HTTPS pairing help.
- Project and downloads, and the recovery card.

## Where the favorites pieces go

| Piece | Today | Proposed |
|---|---|---|
| Favorite button, summary line, last action | Everyday, top | Home |
| Share setting (and saved-collage replay) | Everyday, Photo mix | Playlist |
| Star button (short press does pause or favorite) | Everyday, Sleep card | Display, Buttons and gestures |
| Favorites album link and check | Setup | Albums, Favorites |
| Stars not yet in Google | Setup | Albums, Favorites |
| Saved collages | Setup | Albums, Favorites |
| Favorites backup and restore | Setup | Albums, Favorites |

## Behavior to keep or change

- **Deep links and bookmarks.** Old addresses use `#everyday`, `#setup` and `#debug`. Keep them working: `#everyday` opens
  Home, `#setup` opens Albums, `#debug` opens Advanced. Add `#favorites` as a link to the Favorites heading on Albums. The
  tab script today assumes exactly three tabs (a fixed list of names and `% 3` in the arrow-key handler); it needs to use the
  length of the list.
- **Links inside the page.** The health line sends the owner to "Setup" or "Debug", and some text says "in Setup". Point
  them at Albums and Advanced.
- **Saving.** Toggles and selects save the moment they change, as Android settings do: a short "Saved" note appears, and if
  the save fails the control goes back and says why. Number, time and text fields (seconds, brightness, sleep times, the
  memories window) and the sliders keep a deliberate Save, because a half-typed value must not be saved; a slider saves when
  released. Each page therefore has a Save bar that appears only when one of those fields has changed. Home has none. Albums
  keeps its own buttons (Connect, Refresh shared album, Refresh favorites album, Add these favorites, delete).
- **Safety of the split.** Each settings group already carries a hidden marker field (`playbackSettings`, `sleepSettings`,
  `starSettings`, `holidaySettings` and so on, from the section-aware save, commit `2af4f9c`), and the server only touches
  the fields of a group whose marker is present. Splitting the one form (`displaySettings`) into two therefore does not
  reset anything, as long as each new form carries the marker of every group it contains. Step 1 adds a test that saving Display
  leaves every Playlist setting alone and the reverse.
- **Names.** Rename the settings in plain words: "What to show" style headings, the memories window as "How far back memories
  reach", and so on. Wording can follow after the move.
- **The health line.** Keep it at the top of Home. On the other pages show a one-line version only when something needs
  attention.
- **Live regions.** The page updates some parts in place by id (`favoriteSummary`, `favoriteLog`, `nowShowing`,
  `albumSummary`, `preloadStatus`, `connectionStatus`, `updateStatus` and others). Moving a block must keep its id and the
  script that refreshes it, and a block that appears on two tabs (the favorites summary) needs two ids or a class.

## A JSON layer under the page

Today the server builds the whole page as one HTML string (`FrameWeb.kt`), takes form posts with an `action=` value, and the
page refreshes its live blocks by fetching its own address and picking parts out of the returned HTML. There is no real API:
the HTML is the API. That makes the page hard to test, makes every moved block a risk to the refresh script, and makes
auto-save awkward.

Add a small JSON layer beside the page:

- `GET /api/state` returns what the live blocks need today (health, now showing, playback, favorites summary, album counts,
  connection, update and preload status, diagnostics).
- `POST /api/settings/<section>` saves one settings section, reusing the section-aware save, and returns the saved values or
  the reason it was refused.
- `POST /api/action/<name>` runs the existing actions (next, previous, pause, favorite, refresh, connect and so on).
- The page keeps rendering its first view on the server, so it works before any script runs, and then renders live parts
  from the JSON and sends toggles to the settings endpoint.
- The same rules apply as for the page: HTTPS only, the private key in the link, and no photo URLs, album links or cookies in
  the JSON beyond what the page shows the owner today.

This is worth doing even if there is never an app: it removes the fragile HTML picking, lets the tests check values instead
of text, and makes auto-save a plain request. It goes in right after the tabs move, so the new tabs are built on it.

### A dedicated app

Not planned yet. An app would add finding the frame on the network without a bookmark or `.local` name, pairing without the
fingerprint comparison, notifications ("album needs attention") and a share-sheet entry to favorite from anywhere. It would
also be a second codebase to build, release and keep in step with the frame, and an iPhone would need its own. The page
already works on any phone with nothing installed, and a home-screen shortcut gets most of the convenience. Revisit when
notifications or discovery are wanted; the JSON layer is what an app would use, so building it now keeps that open.

## Decided

- **Five tabs.** Albums is its own tab because more albums may be added.
- **Branch.** The work goes on `controls-tabs`, off `development`.
- **Auto-save** for toggles and selects; a Save bar only for typed fields and sliders (see "Saving").
- **JSON layer** after the tabs move; **no dedicated app** for now.
- **Tab names:** Home, Display, Playlist, Albums, Advanced, with the matching addresses.

## Open questions

1. **Where does brightness live?** It is a screen setting (Display), but the owner may adjust it often and want it on Now.
   A single slider on Home could mirror it.
2. **Saved collages on Albums or on Home?** They are things the owner made on the frame, so Home has a case. Albums is the
   proposal because Home should stay a single screen.

## Plan of work

1. **Move without changing behavior.** Split the one page into the five tabs, keep every field name and action, split the
   settings form in two with the markers each group already has, and add the old-address redirects. Update the web tests,
   including a test that saving one section never changes another.
2. **JSON layer.** Add `/api/state`, `/api/settings/<section>` and `/api/action/<name>` with tests, and move the page's live
   refresh from picking apart HTML to rendering from the JSON. The first view is still rendered by the server.
3. **Make the Home page fit.** Lay out the picture, the one row of buttons and the one-line album summary for a phone, and
   check it at 360 px wide.
4. **Auto-save and wording.** Toggles and selects save on change through the settings endpoint, with the "Saved" note and
   the revert on failure; the Save bar appears only for typed fields. Rename the settings and fold the fine tuning behind
   "More".
5. **Polish.** A one-line health notice on every tab, and a check on a real phone and the frame.

Each step ships on its own and leaves a working page.

## Where it lives

This redesign is for this fork (`development`). Upstream documents a three-tab page (README, `docs/web-controls.md`,
screenshots), so those documents and screenshots need updating as the tabs land. See "What to offer upstream, and in what
order" in `upstreaming-plan.md`.

- The section-aware save (commit `2af4f9c`) changes no behavior for the three-tab page and can be offered on its own.
- Build the redesign on a branch off `development`; if the upstream series changes later, the branch merges back with the
  tab work as a separate set of commits.
