"""Corruption and relationship checks for the reference bundle validator."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

from verify_bundle import bundle_path, read_json, sha256, verify

FIXTURES = Path(__file__).resolve().parents[2] / "datasets" / "fixtures"


class ReferenceIntegrityTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name) / "bundle"
        shutil.copytree(FIXTURES, self.root)

    def write_json(self, relative, obj):
        (self.root / relative).write_text(json.dumps(obj, sort_keys=True, separators=(",", ":")) + "\n",
                                          encoding="utf-8", newline="\n")

    def change_generation(self, transform):
        bundle = read_json(self.root / "bundle.json")
        descriptor = bundle["generations"][1]
        generation = read_json(self.root / descriptor["manifest"])
        transform(generation)
        self.write_json(descriptor["manifest"], generation)
        descriptor["generation_id"] = sha256((self.root / descriptor["manifest"]).read_bytes())
        self.write_json("bundle.json", bundle)

    def test_valid_bundle_has_two_generations_and_four_revisions(self):
        result = verify(self.root)
        self.assertEqual((4, 2), (result["document_revisions"], result["generations"]))

    def test_modified_raw_bytes_are_rejected(self):
        source = next((self.root / "raw").glob("*.txt"))
        source.write_bytes(source.read_bytes() + b"changed")
        with self.assertRaisesRegex(ValueError, "Raw document checksum"):
            verify(self.root)

    def test_duplicate_book_in_one_generation_is_rejected(self):
        self.change_generation(lambda g: g["books"].append(g["books"][0]))
        with self.assertRaisesRegex(ValueError, "Duplicate/invalid generation book"):
            verify(self.root)

    def test_unknown_revision_is_rejected_even_with_new_manifest_hash(self):
        self.change_generation(lambda g: g["books"][0].update(revision="0" * 64))
        with self.assertRaisesRegex(ValueError, "unknown document revision"):
            verify(self.root)

    def test_generation_hash_change_is_rejected(self):
        path = self.root / "generation-base.json"
        path.write_bytes(path.read_bytes() + b" ")
        with self.assertRaisesRegex(ValueError, "Generation checksum"):
            verify(self.root)

    def test_query_change_is_rejected(self):
        path = self.root / "queries.json"
        path.write_bytes(path.read_bytes() + b" ")
        with self.assertRaisesRegex(ValueError, "Query-set checksum"):
            verify(self.root)

    def test_wrong_expected_page_is_rejected(self):
        expected = read_json(self.root / "expected-base.json")
        expected["cases"][0]["page"] = []
        self.write_json("expected-base.json", expected)
        with self.assertRaisesRegex(ValueError, "pagination mismatch"):
            verify(self.root)

    def test_old_generation_remains_separate_from_replacement(self):
        old = read_json(self.root / "generation-base.json")
        new = read_json(self.root / "generation-updated.json")
        self.assertEqual([b["book_id"] for b in old["books"]], [b["book_id"] for b in new["books"]])
        self.assertNotEqual(old["books"][0]["revision"], new["books"][0]["revision"])
        verify(self.root)

    def test_path_escape_and_absolute_paths_are_rejected(self):
        for path in ["../outside.txt", "/etc/passwd", "C:/outside.txt", "raw\\file.txt"]:
            with self.subTest(path=path), self.assertRaises(ValueError):
                bundle_path(self.root, path)

    def test_duplicate_json_keys_are_rejected(self):
        (self.root / "bundle.json").write_text('{"schema_version":1,"schema_version":2}', encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "Duplicate JSON key"):
            verify(self.root)


if __name__ == "__main__":
    unittest.main()
