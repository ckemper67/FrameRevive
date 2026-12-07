"""Tests for catalog_to_metadata.py: a catalog carrying a link and key is converted to metadata with neither.

Run: python3 -I -m unittest discover -s tools -p 'test_*.py'
"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import album_metadata as am  # noqa: E402
import catalog_to_metadata as ct  # noqa: E402

SECRET = "SecretAccessKey99"
CATALOG = {
    "albumId": "shared", "title": "Test", "sharedLink": "https://photos.app.goo.gl/" + SECRET, "shareBase": "https://photos.google.com/share/X",
    "shareKey": SECRET, "syncedAt": 5,
    "photos": [
        {"id": "p1", "url": "https://lh3.example/p1", "takenMs": 1000, "offsetMs": -3600000, "discoveredMs": 7, "w": 400, "h": 300, "k": "key1", "a": 99},
        {"id": "p2", "url": "https://lh3.example/p2", "takenMs": 2000, "offsetMs": 0, "v": True},
    ],
}


class CatalogToMetadataTest(unittest.TestCase):
    def test_rows_keep_every_column_and_default_the_missing_ones(self):
        photos = ct.convert(CATALOG)
        self.assertEqual(photos[0], am.Photo(1000, -3600000, "p1", 400, 300, "key1", False, 99))
        self.assertEqual(photos[1], am.Photo(2000, 0, "p2", 0, 0, "", True, 0))

    def test_the_file_written_reads_back_and_holds_no_link_or_address(self):
        with tempfile.TemporaryDirectory() as d:
            source = os.path.join(d, "album.json")
            with open(source, "w") as f:
                json.dump(CATALOG, f)
            self.assertEqual(ct.main(["x", source]), 0)
            text = open(os.path.join(d, "album.csv")).read()
            self.assertNotIn(SECRET, text)
            self.assertNotIn("http", text)
            self.assertEqual(len(am.read_csv(os.path.join(d, "album.csv"))), 2)

    def test_a_file_that_is_not_a_catalog_is_refused(self):
        with self.assertRaises(am.AlbumError):
            ct.convert({"title": "no photos"})


if __name__ == "__main__":
    unittest.main()
