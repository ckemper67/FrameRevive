#!/usr/bin/env python3
r"""Show what Google sends for each photo of a shared album, beyond what the frame keeps: a census of every field.

Why: to see whether the rows carry tags, labels, places, captions or camera details. For each position in a photo's row
this prints how many photos have it, the kinds of value, and a few short example values. Addresses, ids, keys and long
strings are never shown (only their length), and nothing is written to disk. Read-only, standard library only, and it
fetches exactly as tools/album_metadata.py does.

    export FRAMEREVIVE_ALBUM_LINK='https://photos.app.goo.gl/...'     # or the favorites album's link
    python3 tools/album_row_shapes.py [--link-env NAME] [--max-photos 400]
"""
import argparse
import collections
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import album_metadata as am  # noqa: E402

EXAMPLES = 6
SHOW_HIDDEN = False   # --show-hidden: list ids, keys and long text with counts. Addresses (http...) are never listed.
_HIDDEN = re.compile(r"https?:|^AF1Q|^[A-Za-z0-9_-]{30,}$")


def walk(value, path, census, depth=0):
    """Adds every value under `path` to the census, as a dotted position (lists by index, objects by key)."""
    entry = census[path]
    entry["count"] += 1
    if isinstance(value, list) and depth < 6:
        entry["kinds"]["list"] += 1
        for index, item in enumerate(value):
            walk(item, "%s.%d" % (path, index) if path else str(index), census, depth + 1)
    elif isinstance(value, dict) and depth < 6:
        entry["kinds"]["object"] += 1
        for key, item in value.items():
            walk(item, "%s.{%s}" % (path, key), census, depth + 1)
    elif value is None:
        entry["kinds"]["null"] += 1
    elif isinstance(value, bool):
        entry["kinds"]["bool"] += 1
    elif isinstance(value, (int, float)):
        entry["kinds"]["number"] += 1
        entry["low"] = value if "low" not in entry else min(entry["low"], value)
        entry["high"] = value if "high" not in entry else max(entry["high"], value)
    elif isinstance(value, str):
        entry["kinds"]["text"] += 1
        if _HIDDEN.search(value):
            entry["hidden"] += 1
            if SHOW_HIDDEN and not value.startswith(("http:", "https:")):
                entry["values"][value] += 1
        elif len(entry["examples"]) < EXAMPLES and value not in entry["examples"]:
            entry["examples"].append(value[:40])
    else:
        entry["kinds"][type(value).__name__] += 1


def census_of(rows):
    census = collections.defaultdict(lambda: {"count": 0, "kinds": collections.Counter(), "examples": [], "hidden": 0, "values": collections.Counter()})
    for row in rows:
        walk(row, "", census)
    return census


def report(census, total):
    lines = ["%d photos read. Positions in each photo's row (count, kinds, examples; ids, addresses and long text are hidden):" % total]
    for path in sorted(census, key=lambda p: [int(x) if x.isdigit() else x for x in re.split(r"\.", p)] if p else []):
        if not path:
            continue
        e = census[path]
        parts = ["%s  x%d" % (path, e["count"]), "/".join("%s:%d" % kv for kv in e["kinds"].most_common())]
        if "low" in e:
            parts.append("range %s..%s" % (e["low"], e["high"]))
        if e["examples"]:
            parts.append("e.g. " + " | ".join(e["examples"]))
        if e["hidden"]:
            parts.append("%d hidden" % e["hidden"])
        if e["values"]:
            top = ", ".join("%s x%d" % kv for kv in e["values"].most_common(5))
            parts.append("%d distinct; most common: %s" % (len(e["values"]), top))
        lines.append("  " + "  ".join(parts))
    return "\n".join(lines)


def main(argv=None, fetcher=None):
    parser = argparse.ArgumentParser(description="Census of the fields in an album's photo rows.")
    parser.add_argument("--link-env", default=am.LINK_ENV)
    parser.add_argument("--max-photos", type=int, default=400, help="stop after this many photos (default 400)")
    parser.add_argument("--show-hidden", action="store_true", help="also list the ids, keys and long text values (most common five per position, with counts); addresses stay hidden. Review the output before sharing it.")
    args = parser.parse_args(argv)
    global SHOW_HIDDEN
    SHOW_HIDDEN = args.show_hidden
    secrets = set()
    try:
        link = os.environ.get(args.link_env, "").strip()
        if not link:
            raise am.AlbumError("Set %s to the shared album link first." % args.link_env)
        raw = []
        am.fetch_photos(fetcher or am.Fetcher(), link, None, secrets, {}, None, raw)
        print(report(census_of(raw[:args.max_photos]), min(len(raw), args.max_photos)))
        return 0
    except am.AlbumError as error:
        print("Error: " + am.scrub(str(error), secrets), file=sys.stderr)
        return 1
    except Exception as error:
        print("Error: unexpected %s while reading the album." % type(error).__name__, file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
