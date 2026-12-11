import csv
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

import acquire

CATALOG = b'Text#,Type,Language,Title\n3,Text,en,Three\n1,Text,en,One\n2,Text,en,Two\n4,Text,fr,Four\n5,Sound,en,Five\n'


class AcquisitionTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "mirror"

    def fake_fetch(self, url, maximum):
        if url == acquire.CATALOG:
            return CATALOG
        return ("Synthetic UTF-8 bytes for " + url + "\n").encode()

    def run_acquisition(self):
        return acquire.acquire(self.root, 3, 2, 2, "https://mirror.example.invalid")

    @patch("acquire.time.sleep")
    def test_completed_acquisition_resumes_without_network_and_keeps_split(self, sleep):
        with patch("acquire.fetch", side_effect=self.fake_fetch):
            first = self.run_acquisition()
        with patch("acquire.fetch", side_effect=AssertionError("Unexpected repeat download")):
            second = self.run_acquisition()
        self.assertEqual(first["selection_sha256"], second["selection_sha256"])
        rows = list(csv.DictReader(io.StringIO((self.root / "selection.csv").read_text())))
        self.assertEqual(["1", "2", "3"], [r["book_id"] for r in rows])
        self.assertEqual(["base", "base", "addition"], [r["split"] for r in rows])

    @patch("acquire.time.sleep")
    def test_transient_failure_does_not_freeze_selection(self, sleep):
        def network(url, maximum):
            if url == acquire.CATALOG:
                return CATALOG
            raise urllib.error.HTTPError(url, 503, "Unavailable", {}, None)
        with patch("acquire.fetch", side_effect=network), self.assertRaises(urllib.error.HTTPError):
            self.run_acquisition()
        self.assertFalse((self.root / "selection.csv").exists())
        with patch("acquire.fetch", side_effect=self.fake_fetch):
            self.run_acquisition()

    @patch("acquire.time.sleep")
    def test_frozen_bytes_cannot_be_silently_substituted(self, sleep):
        with patch("acquire.fetch", side_effect=self.fake_fetch):
            self.run_acquisition()
        (self.root / "raw/1.txt").write_bytes(b"corrupt")
        with patch("acquire.fetch", side_effect=AssertionError("Must not redownload")), self.assertRaisesRegex(ValueError, "receipt mismatch"):
            self.run_acquisition()

    def test_human_facing_host_and_fast_polling_are_rejected(self):
        for mirror, pause in [("https://www.gutenberg.org", 2), ("https://mirror.example.invalid", 0)]:
            with self.subTest(mirror=mirror), self.assertRaises(ValueError):
                acquire.acquire(self.root, 3, 2, pause, mirror)

    def test_catalog_selection_is_sorted_english_text_only(self):
        self.assertEqual([1, 2, 3], acquire.candidates(CATALOG))

    def test_exact_write_refuses_a_changed_artifact(self):
        path = self.root / "test.json"
        acquire.exact(path, b"one")
        acquire.exact(path, b"one")
        with self.assertRaises(ValueError):
            acquire.exact(path, b"two")
        self.assertEqual(b"one", path.read_bytes())


if __name__ == "__main__":
    unittest.main()
