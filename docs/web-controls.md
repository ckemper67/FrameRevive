# Web controls

- **Home** opens first: album health, the picture on the frame, previous/next/pause/resume and favorite, and refresh album.
- **Display**: seconds per photo, brightness and the ambient light sensor, fill the screen, blurred background, gentle transitions, photo dates, show pairs, holiday decorations, the sleep schedule and frame clock, hand gestures and the star button. Save settings to apply.
- **Playlist**: how much is recent or a memory, how often favorites show, collages and their themes, fine tuning, the album card and Preview collage. Save settings to apply.
- **Albums**: connect a shared album link that opens without signing in; the Favorites album, stars not yet in Google, saved collages and the favorites backup.
- **Advanced**: connection/activity details, copy diagnostics, upload and verify an APK, your private bookmark and HTTPS pairing help, recovery steps, and GitHub repository/releases links.

Old addresses ending in `#everyday`, `#setup` and `#debug` open Home, Albums and Advanced; `#favorites` opens the Favorites section of Albums.

Tabs work on phones and with a keyboard. Background status updates preserve unsaved display fields. Copy diagnostics excludes private links, album titles, credentials, and raw error messages. The controls bookmark still contains a private access key; keep it private.

The normal photo mix alternates the 300 newest photos by capture time with previous-year photos within 14 days of today's date. New additions get one priority showing regardless of capture date. Discovery/upload time does not change membership in the recent 300.

0.5.19 includes a Recent/Memories slider, recent count and seasonal window, automatic preloading and occasional collage controls, and a live preload-status panel plus collage preview in Debug. See [the detailed guide](preloading-mix-collages.md).

## Gentle transitions

Display has a **Gentle transitions** switch, enabled by default. The complete photo and blurred background crossfade together over 0.6 seconds once the next image is ready. It applies to collages and manual navigation too. Pause ends the fade on the selected image. Rapid navigation replaces the unfinished fade instead of queuing animations. Android animation settings can shorten or disable the effect.

Signed-in session import, renewal and the signed-in album picker are retired in 0.5.23. Existing saved-session albums display a migration notice; playback and refresh remain temporarily available using the existing encrypted session. Shared-link users do not see that notice.
