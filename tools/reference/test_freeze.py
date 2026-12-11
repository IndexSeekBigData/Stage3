import gzip
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from freeze import freeze
from verify_bundle import read_json, sha256

FIXTURES = Path(__file__).resolve().parents[2] / "datasets/fixtures"


class FrozenArtifactTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        bundle = read_json(FIXTURES / "bundle.json")
        self.report = {"status": "passed", "validation": "generated-and-cross-checked-with-sql", "base_books": 3,
                       "added_books": 0, "queries": 12,
                       "corpus_manifest_sha256": sha256((FIXTURES / "corpus-manifest.csv").read_bytes()),
                       "query_set_sha256": bundle["query_set_sha256"]}
        self.report_path = self.root / "report.json"

    def run_freeze(self):
        self.report_path.write_text(json.dumps(self.report), encoding="utf-8")
        return freeze(FIXTURES, self.report_path, self.root / "frozen", self.root / "reference.zip", 3, 3, 12)

    def test_archive_contains_exact_inputs_and_frozen_files_are_verifiable(self):
        record = self.run_freeze()
        with zipfile.ZipFile(self.root / "reference.zip") as archive:
            self.assertEqual((FIXTURES / "raw/9000001-base.txt").read_bytes(), archive.read("raw/9000001-base.txt"))
            for artifact in record["files"]:
                stored = (self.root / "frozen" / artifact["stored_path"]).read_bytes()
                raw = gzip.decompress(stored) if artifact["encoding"] == "gzip" else stored
                self.assertEqual(artifact["sha256"], sha256(raw))
                self.assertEqual(raw, archive.read(artifact["path"]))

    def test_report_for_another_corpus_is_rejected(self):
        self.report["corpus_manifest_sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "does not identify"):
            self.run_freeze()
        self.assertFalse((self.root / "reference.zip").exists())

    def test_existing_frozen_output_is_not_overwritten(self):
        self.run_freeze()
        with self.assertRaises(ValueError):
            self.run_freeze()


if __name__ == "__main__":
    unittest.main()
