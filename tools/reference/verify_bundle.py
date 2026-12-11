"""Check reference artifact integrity without downloading or rewriting files.

This is a format/integrity validator, not a replacement for the Java search oracle.
Only Python's standard library is needed. See datasets/README.md for the contract.
"""
import argparse
import csv
import hashlib
import io
import json
import math
from pathlib import Path, PurePosixPath
import re

CONTRACT = "inverseek-search-v1"
FIELDS = ["book_id", "revision", "split", "source_url", "raw_path", "raw_sha256",
          "body_sha256", "title", "author", "language", "year"]
HEX = re.compile(r"[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def hex_digest(value):
    return isinstance(value, str) and HEX.fullmatch(value) is not None


def identifier(value):
    return type(value) is int and 1 <= value <= 10_000_000


def bundle_path(root, relative):
    require(isinstance(relative, str) and relative and "\\" not in relative,
            "Expected a relative POSIX bundle path")
    parts = PurePosixPath(relative)
    require(not parts.is_absolute() and ".." not in parts.parts and ":" not in relative,
            "Unsafe bundle path: " + relative)
    resolved = (root / relative).resolve()
    require(resolved.is_relative_to(root.resolve()), "Bundle path escapes root")
    require(resolved.is_file(), "Missing bundle file: " + relative)
    return resolved


def json_object(pairs):
    obj = {}
    for key, value in pairs:
        require(key not in obj, "Duplicate JSON key: " + key)
        obj[key] = value
    return obj


def read_json(path):
    def reject_constant(value):
        raise ValueError("Invalid JSON numeric constant: " + value)
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=json_object,
                      parse_constant=reject_constant)


def load_corpus(root, relative):
    path = bundle_path(root, relative)
    raw = path.read_bytes()
    require(not raw.startswith(b"\xef\xbb\xbf") and b"\r" not in raw,
            "Corpus manifest must use UTF-8 without BOM and LF endings")
    reader = csv.DictReader(io.StringIO(raw.decode("utf-8"), newline=""))
    require(reader.fieldnames == FIELDS, "Incorrect corpus CSV header")
    documents = {}
    order = []
    for row in reader:
        require(set(row) == set(FIELDS) and all(v is not None for v in row.values()),
                "Malformed corpus CSV row")
        require(row["book_id"].isdigit(), "Invalid corpus book ID")
        book_id = int(row["book_id"])
        require(identifier(book_id), "Corpus book ID outside supported range")
        require(row["split"] in {"base", "addition", "replacement"}, "Invalid split")
        for field in ["revision", "raw_sha256", "body_sha256"]:
            require(hex_digest(row[field]), "Invalid checksum in " + field)
        require(row["revision"] == row["raw_sha256"], "Revision must equal raw SHA-256")
        require(row["year"] == "", "This corpus contract requires null year")
        require(not row["language"] or re.fullmatch(r"[a-z]{2,3}", row["language"]),
                "Invalid normalized language")
        require(row["source_url"].startswith(("https://", "http://", "fixture://")),
                "Missing source URL")
        key = (book_id, row["revision"])
        require(key not in documents, "Duplicate corpus revision")
        source = bundle_path(root, row["raw_path"]).read_bytes()
        source.decode("utf-8")
        require(sha256(source) == row["raw_sha256"], "Raw document checksum mismatch")
        # body_sha256 is checked for relationship/format only here. The Java
        # parser/oracle must recompute it; Python parsing must not redefine it.
        documents[key] = row
        order.append(key)
    require(documents and order == sorted(order), "Corpus must be nonempty and sorted")
    return sha256(raw), documents


def load_queries(root, relative, digest):
    path = bundle_path(root, relative)
    require(sha256(path.read_bytes()) == digest, "Query-set checksum mismatch")
    data = read_json(path)
    require(data["schema_version"] == 1 and data["contract_id"] == CONTRACT,
            "Unsupported query contract")
    queries = {}
    for query in data["queries"]:
        qid = query["query_id"]
        require(isinstance(qid, str) and qid and qid not in queries, "Duplicate/invalid query ID")
        require(isinstance(query["q"], str) and query["q"].strip(), "Empty fixture query")
        require(type(query["offset"]) is int and query["offset"] >= 0, "Invalid offset")
        require(type(query["limit"]) is int and 1 <= query["limit"] <= 100, "Invalid limit")
        require(isinstance(query["filters"], dict), "Invalid filters")
        queries[qid] = query
    require(queries, "Empty query set")
    return queries


def validate_expected(root, relative, generation_id, query_hash, queries, book_ids):
    data = read_json(bundle_path(root, relative))
    require(data["schema_version"] == 1 and data["contract_id"] == CONTRACT,
            "Unsupported expected-result contract")
    require(data["generation_id"] == generation_id, "Expected-result generation mismatch")
    require(data["query_set_sha256"] == query_hash, "Expected-result query checksum mismatch")
    cases = data["cases"]
    require(len(cases) == len(queries), "Incomplete expected cases")
    seen = set()
    for case in cases:
        qid = case["query_id"]
        require(qid in queries and qid not in seen, "Unknown/duplicate expected query")
        seen.add(qid)
        results = case["all_results"]
        require(type(case["total"]) is int and case["total"] == len(results),
                "Expected total differs from full membership")
        ids = []
        previous = None
        for result in results:
            book_id, score = result["book_id"], result["score"]
            require(identifier(book_id) and book_id in book_ids and book_id not in ids,
                    "Invalid/duplicate expected book")
            require(type(score) in (int, float) and math.isfinite(score) and score > 0,
                    "Invalid expected score")
            key = (-score, book_id)
            require(previous is None or previous <= key, "Expected results not ranked")
            previous = key
            ids.append(book_id)
        query = queries[qid]
        page = results[query["offset"]:query["offset"] + query["limit"]]
        require(case["page"] == page, "Expected pagination mismatch")


def verify(root):
    root = Path(root).resolve()
    bundle = read_json(bundle_path(root, "bundle.json"))
    require(bundle["schema_version"] == 1, "Unsupported bundle schema")
    corpus_hash, documents = load_corpus(root, bundle["corpus_manifest"])
    query_hash = bundle["query_set_sha256"]
    require(hex_digest(query_hash), "Invalid query digest")
    queries = load_queries(root, bundle["queries"], query_hash)
    generations = set()
    for descriptor in bundle["generations"]:
        path = bundle_path(root, descriptor["manifest"])
        generation_id = sha256(path.read_bytes())
        require(generation_id == descriptor["generation_id"], "Generation checksum mismatch")
        require(generation_id not in generations, "Duplicate generation")
        parent = descriptor["parent_generation_id"]
        require(parent is None or parent in generations, "Unknown/forward generation parent")
        data = read_json(path)
        require(data["schema_version"] == 1 and data["contract_id"] == CONTRACT,
                "Unsupported generation contract")
        require(data["corpus_manifest_sha256"] == corpus_hash, "Corpus manifest checksum mismatch")
        ids = []
        for book in data["books"]:
            book_id = book["book_id"]
            require(identifier(book_id) and book_id not in ids, "Duplicate/invalid generation book")
            row = documents.get((book_id, book["revision"]))
            require(row is not None, "Generation refers to unknown document revision")
            require(book["body_sha256"] == row["body_sha256"], "Body checksum reference mismatch")
            ids.append(book_id)
        require(ids and ids == sorted(ids), "Generation book IDs must be nonempty and sorted")
        validate_expected(root, descriptor["expected"], generation_id, query_hash, queries, set(ids))
        generations.add(generation_id)
    require(generations, "Empty generation list")
    return {"document_revisions": len(documents), "generations": len(generations),
            "queries": len(queries), "validation": "format-and-integrity-only"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(verify(args.bundle), sort_keys=True))
    except (ValueError, KeyError, TypeError, OSError, csv.Error) as error:
        parser.exit(1, "Reference validation failed: " + str(error) + "\n")


if __name__ == "__main__":
    main()
