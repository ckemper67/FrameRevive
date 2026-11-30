# Web controls

- **Home** opens first: album health, the picture on the frame, previous/next/pause/resume and favorite, and refresh album.
- **Display**: seconds per photo, brightness and the ambient light sensor, fill the screen, blurred background, gentle transitions, photo dates, show pairs, holiday decorations, the sleep schedule and frame clock, hand gestures and the star button. Save settings to apply.
- **Playlist**: how much is recent or a memory, how often favorites show, collages and their themes, fine tuning, the album card and Preview collage. Save settings to apply.
- **Albums**: connect a shared album link that opens without signing in; the Favorites album, stars not yet in Google, saved collages and the favorites backup.
- **Advanced**: connection/activity details, copy diagnostics, upload and verify an APK, your private bookmark and HTTPS pairing help, recovery steps, and GitHub repository/releases links.

When the connection is lost the page retries with growing waits (5 seconds, 10, 20 ... up to 2 minutes), stops while the browser reports it is offline or the tab is hidden, and reconnects at once when the connection returns or the tab is shown again. On the frame, the album and favorites size checks start a new round every two minutes whatever happened before. A failed attempt is retried up to two more times inside the round after a short, growing wait (about 1 to 2 seconds, then 2 to 4), and every attempt is cut off after 20 seconds in all, so a round is over well before the next begins. A failing check never makes the next round come later.

The page has an icon (the FrameRevive mark) for browser tabs and for a phone's home screen: add the page to the home screen from your phone's browser menu and it uses that icon. The icon files are served without the key, since a browser asks for them without one; they are in `app/src/main/assets` (`icon-192.png`, `icon-512.png`), drawn from `tools/icon/frame-icon.svg`.

The pairing help on Advanced explains how to trust the frame on an Android phone, with a **Download certificate** link (see `security-pairing.md`).

The controls address on Advanced has a QR code beside it: scan it with a phone to open the controls there. It is drawn on the frame by the same encoder as the code on the frame's own screen, and nothing leaves the frame. On a phone the page is compact: Home has no heading, a healthy status is one line, and the picture and the four buttons (previous, pause or resume, next, favorite) fit on one screen.

Saving: switches, menus and sliders save the moment you change them, and the page says "Saved." If the frame refuses a value it says why and puts the control back. Typed fields (seconds, brightness, sleep times, the memory window, photos between collages) wait for **Save settings**, which appears at the bottom of the page when one of them differs from what is saved. A switch is always saved together with the rest of its group as it was last saved, so a number you are still typing is never saved by accident.

Old addresses ending in `#everyday`, `#setup` and `#debug` open Home, Albums and Advanced; `#favorites` opens the Favorites section of Albums.

Tabs work on phones and with a keyboard. Background status updates preserve unsaved display fields. A health notice appears above the tabs only when something needs attention (no album, or a failing refresh). The Advanced tab's Download log gives a summary of the frame's state followed by everything it recorded; it leaves out the controls key, cookies and private album links, but includes error messages and photo ids. The controls bookmark still contains a private access key; keep it private.

The normal photo mix alternates the 300 newest photos by capture time with previous-year photos within 14 days of today's date. New additions get one priority showing regardless of capture date. Discovery/upload time does not change membership in the recent 300.

0.5.19 includes a Recent/Memories slider, recent count and seasonal window, automatic preloading and occasional collage controls, and a live preload-status panel plus collage preview in Debug. See [the detailed guide](preloading-mix-collages.md).

## Gentle transitions

Display has a **Gentle transitions** switch, enabled by default. The complete photo and blurred background crossfade together over 0.6 seconds once the next image is ready. It applies to collages and manual navigation too. Pause ends the fade on the selected image. Rapid navigation replaces the unfinished fade instead of queuing animations. Android animation settings can shorten or disable the effect.

Signed-in session import, renewal and the signed-in album picker are retired in 0.5.23. Existing saved-session albums display a migration notice; playback and refresh remain temporarily available using the existing encrypted session. Shared-link users do not see that notice.

## JSON interface

The page's data is also available as JSON, at the same HTTPS address and with the same private key (`?key=...`):

- `GET /api/state` returns the frame's state as data: numbers, booleans, ids and times, with no worded text. Times are milliseconds since 1970 and are `null` when the event has not happened.
- `POST /api/settings/<section>` saves one settings section: `playback`, `brightness`, `ambient`, `background`, `transition`, `date`, `pair`, `sleep`, `gesture`, `star`, `holiday` or `mix`. Send the whole section, form-encoded as the page's forms do (a checkbox is on when its field is present). A request that leaves out a required field is refused, so a partial post cannot reset a setting.
- `POST /api/action/<name>` runs an action: `next`, `previous`, `pause`, `resume`, `favorite`, `refresh`, `sharedAlbum`, `favoritesAlbum`, `checkFavoritesAlbum`, `deleteCollage`, `importFavorites`, `previewCollage`, `allowInstalls`, `installApk`, `discardApk` or `releaseOwner`.

The page itself uses only these routes, plus the picture routes and the APK upload (`POST /?key=<key>&action=uploadApk`). The old form post to the page address is gone: any other `POST` to it gets 404.
- Replies are `{"ok":true,"message":"..."}` or `{"ok":false,"message":"..."}`, with a 400 status when a save or action fails.

Names in the state are the app's own: the stored preference key (`lastSuccessfulSync`, `playbackPaused`, `nextWAKE`), otherwise the form field, flag or state key the page uses (`photoCount`, `slideFavorite`), otherwise the name in the code (`deckMs`, `collagesChosen`). The state never includes the controls address, the certificate fingerprint, the favorites backup or the lists of starred photos and saved collages. It carries the shared album's link (`sharedLink`), which includes the album's share key as the page does, so treat the state like the page. The Google Photos address of each photo on screen (`photoTiles`) is the library address, `https://photos.google.com/photo/<id>`, with no key. Photo links in the page (the picture, and the stars not yet in Google) use that address: it opens the photo in your Google account, in the browser or the Photos app, so you need to be signed in as someone who can see it. `GET /api/diagnostics` returns the diagnostics report as text, and is fetched only when it is wanted.

