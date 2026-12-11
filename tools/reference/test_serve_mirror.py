from http.server import ThreadingHTTPServer
from pathlib import Path
import shutil
import tempfile
import threading
import unittest
import urllib.error
import urllib.request

from serve_mirror import make_handler

FIXTURES = Path(__file__).resolve().parents[2] / "datasets/fixtures"


class FrozenMirrorTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "bundle"
        shutil.copytree(FIXTURES, self.root)
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(self.root))
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self.close_server)
        self.url = "http://127.0.0.1:" + str(self.server.server_port)

    def close_server(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)

    def test_existing_ingestion_pattern_returns_exact_selected_revision(self):
        with urllib.request.urlopen(self.url + "/cache/epub/9000001/pg9000001.txt", timeout=3) as response:
            self.assertEqual((self.root / "raw/9000001-replacement.txt").read_bytes(), response.read())

    def test_paths_outside_the_selected_books_are_not_served(self):
        for path in ["/bundle.json", "/../README.md", "/cache/epub/9000001/pg9000002.txt"]:
            with self.subTest(path=path), self.assertRaises(urllib.error.HTTPError) as error:
                urllib.request.urlopen(self.url + path, timeout=3)
            self.assertEqual(404, error.exception.code)

    def test_changed_source_returns_503_instead_of_wrong_bytes(self):
        (self.root / "raw/9000001-replacement.txt").write_bytes(b"changed")
        with self.assertRaises(urllib.error.HTTPError) as error:
            urllib.request.urlopen(self.url + "/cache/epub/9000001/pg9000001.txt", timeout=3)
        self.assertEqual(503, error.exception.code)


if __name__ == "__main__":
    unittest.main()
