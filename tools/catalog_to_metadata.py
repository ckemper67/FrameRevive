#!/usr/bin/env python3
r"""Turn an album catalog pulled from the frame into the metadata file the playback simulation reads.

The frame keeps each album it plays as a JSON catalog (album.json, favorites-album.json) in the app's private folder.
Pulling that file with adb gives the frame's own copy of the album with no read from Google:

    adb -s 127.0.0.1:5556 exec-out run-as com.framerevive.app cat files/album.json > local/frame-album/album.json
    python3 tools/catalog_to_metadata.py local/frame-album/album.json           # writes local/frame-album/album.csv

The catalog also holds the album's link and access key, so it stays in the folder git ignores and this script never
prints them: only the photo columns of album_metadata.py's file are copied (`takenMs,offsetMs,id,width,height,key,video,addedMs`),
which carry no addresses. Standard library only.
"""
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import album_metadata as am  # noqa: E402


def convert(catalog):
    """The catalog's photos as album_metadata rows, in the catalog's order."""
    rows = catalog.get("photos")
    if not isinstance(rows, list):
        raise am.AlbumError("That file is not an album catalog (it has no photo list).")
    out = []
    for p in rows:
        out.append(am.Photo(int(p["takenMs"]), int(p.get("offsetMs", 0)), p["id"], int(p.get("w", 0)), int(p.get("h", 0)),
                            p.get("k", ""), bool(p.get("v", False)), int(p.get("a", 0))))
    return out


def main(argv):
    if len(argv) not in (2, 3):
        print("Usage: python3 tools/catalog_to_metadata.py <catalog.json> [output.csv]")
        return 2
    source = argv[1]
    target = argv[2] if len(argv) == 3 else os.path.splitext(source)[0] + ".csv"
    try:
        with open(source, encoding="utf-8") as f:
            photos = convert(json.load(f))
    except (OSError, ValueError, KeyError, am.AlbumError) as e:
        print("Could not read the catalog: %s" % (e.args[0] if e.args else type(e).__name__))
        return 1
    am.write_csv(target, photos)
    print("%d photos (%d with a content key, %d videos) written to %s" % (
        len(photos), sum(1 for p in photos if p.key), sum(1 for p in photos if p.video), target))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
