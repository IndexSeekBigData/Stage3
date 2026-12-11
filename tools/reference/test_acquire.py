import csv
import gzip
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

    def fake_fetch(self, url, maximum, **kwargs):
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
        def network(url, maximum, **kwargs):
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

    def test_http_compression_preserves_source_bytes_and_checks_decoded_limit(self):
        class Response(io.BytesIO):
            headers = {"Content-Encoding": "gzip"}
            def geturl(self):
                return "https://mirror.example.invalid/book.txt"
        raw = "Original UTF-8 bytes: café\n".encode("utf-8")
        opener = lambda request, timeout: Response(gzip.compress(raw))
        self.assertEqual(raw, acquire.fetch("https://mirror.example.invalid/book.txt", 100, opener))
        with self.assertRaisesRegex(ValueError, "byte limit"):
            acquire.fetch("https://mirror.example.invalid/book.txt", 4, opener)

    def test_worker_count_cannot_change_selection_order_or_overfetch(self):
        import threading
        def source(url, maximum, **kwargs):
            if url == acquire.CATALOG:
                return CATALOG + b'6,Text,en,Six\n7,Text,en,Seven\n'
            return self.fake_fetch(url, maximum, **kwargs)
        with patch("acquire.fetch", side_effect=source):
            acquire.acquire(self.root, 3, 2, 2, "https://mirror.example.invalid", workers=1)
        # Force the second response to complete before the first. The selected
        # rows must still use ID order, with no request for eligible IDs 6 or 7.
        second_done = threading.Event()
        def out_of_order(url, maximum, **kwargs):
            if url.endswith("/pg1.txt") and not second_done.wait(timeout=2):
                raise AssertionError("Expected the second download worker")
            result = source(url, maximum, **kwargs)
            if url.endswith("/pg2.txt"):
                second_done.set()
            return result
        other = self.root.parent / "parallel"
        with patch("acquire.fetch", side_effect=out_of_order):
            acquire.acquire(other, 3, 2, 2, "https://mirror.example.invalid", workers=2)
        self.assertEqual((self.root / "selection.csv").read_bytes(), (other / "selection.csv").read_bytes())
        self.assertEqual(3, len(list((other / "receipts").glob("*.json"))))

    def test_two_workers_share_one_admission_interval(self):
        from concurrent.futures import ThreadPoolExecutor
        now = [0.0]
        starts = []
        def clock():
            return now[0]
        def sleep(delay):
            now[0] += delay
        def open_request(request, timeout):
            starts.append(now[0])
            return object()
        opener = acquire.RateLimitedOpener(2, open_request, clock, sleep)
        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(lambda x: opener(x, timeout=60), range(4)))
        self.assertEqual([0, 2, 4, 6], starts)


if __name__ == "__main__":
    unittest.main()
