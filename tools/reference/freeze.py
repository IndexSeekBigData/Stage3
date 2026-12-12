"""Freeze small reference metadata and a portable archive after Java validation."""
import argparse
from datetime import datetime, timezone
import gzip
import json
from pathlib import Path
import tempfile
import zipfile

from verify_bundle import bundle_path, read_json, sha256, verify


def freeze(bundle, report_path, output, archive, base_count=1000, updated_count=1200, query_count=200):
    bundle, output, archive = Path(bundle).resolve(), Path(output).resolve(), Path(archive).resolve()
    if output == bundle or output.is_relative_to(bundle) or archive.is_relative_to(bundle) or archive.is_relative_to(output):
        raise ValueError("Keep frozen metadata and the archive outside the input bundle and separate from each other")
    report = read_json(Path(report_path))
    status = verify(bundle)
    metadata = read_json(bundle / "bundle.json")
    if report.get("status") != "passed" or report.get("validation") != "generated-and-cross-checked-with-sql":
        raise ValueError("A successful Java preparation report is required")
    if (report.get("base_books"), report.get("added_books"), report.get("queries")) != (base_count, updated_count - base_count, query_count):
        raise ValueError("Java report counts do not match the requested reference")
    if status["queries"] != query_count or len(metadata["generations"]) != 2:
        raise ValueError("Expected two generations and the fixed query count")
    corpus = bundle_path(bundle, metadata["corpus_manifest"])
    queries = bundle_path(bundle, metadata["queries"])
    if report["corpus_manifest_sha256"] != sha256(corpus.read_bytes()) or report["query_set_sha256"] != sha256(queries.read_bytes()):
        raise ValueError("Java report does not identify this corpus and query set")
    counts = [len(read_json(bundle_path(bundle, g["manifest"]))["books"]) for g in metadata["generations"]]
    if counts != [base_count, updated_count]:
        raise ValueError("Generation book counts differ from the reference")
    query_data = read_json(queries)
    requests = query_data["queries"]
    frequency_bands = query_data.get("frequency_bands")
    if base_count >= 1000 and frequency_bands and frequency_bands.get("fallback_used"):
        raise ValueError("Full reference workload has unavailable document-frequency bands")
    unique = len({json.dumps({k: v for k, v in q.items() if k not in {"query_id", "category"}}, sort_keys=True) for q in requests})
    if unique != query_count:
        raise ValueError("Reference requests must be distinct before freezing")
    if output.exists() and any(output.iterdir()):
        raise ValueError("Frozen metadata output must be empty")
    if archive.exists():
        raise ValueError("Archive already exists; refusing replacement")
    files = {metadata["corpus_manifest"], metadata["queries"], "bundle.json"}
    for generation in metadata["generations"]:
        files.update([generation["manifest"], generation["expected"]])
    output.mkdir(parents=True, exist_ok=True)
    artifacts = []
    for relative in sorted(files):
        raw = bundle_path(bundle, relative).read_bytes()
        compressed = relative.startswith("expected-") and len(raw) > 512 * 1024
        stored = gzip.compress(raw, mtime=0) if compressed else raw
        filename = relative + ".gz" if compressed else relative
        (output / filename).write_bytes(stored)
        artifacts.append({"path": relative, "stored_path": filename, "sha256": sha256(raw),
                          "stored_sha256": sha256(stored), "bytes": len(raw), "encoding": "gzip" if compressed else "identity"})
    # Include exactly the reference artifacts and their raw inputs, never work DBs.
    import csv
    with corpus.open(encoding="utf-8", newline="") as stream:
        raw_inputs = {row["raw_path"]: row["raw_sha256"] for row in csv.DictReader(stream)}
    raw_paths = set(raw_inputs)
    expected_hashes = {artifact["path"]: artifact["sha256"] for artifact in artifacts}
    expected_hashes.update(raw_inputs)
    archive.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=archive.parent, suffix=".zip.part", delete=False) as stream:
        temporary = Path(stream.name)
    try:
        with zipfile.ZipFile(temporary, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as packed:
            for relative in sorted(files | raw_paths):
                info = zipfile.ZipInfo(relative, date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                original = bundle_path(bundle, relative).read_bytes()
                if sha256(original) != expected_hashes[relative]:
                    raise ValueError("Reference changed during export: " + relative)
                packed.writestr(info, original)
        # Verify the archive's decoded bytes against the original frozen bundle.
        with zipfile.ZipFile(temporary) as packed:
            for relative in sorted(files | raw_paths):
                if sha256(packed.read(relative)) != expected_hashes[relative]:
                    raise ValueError("Archive verification failed: " + relative)
        temporary.replace(archive)
    finally:
        temporary.unlink(missing_ok=True)
    archive_hash = sha256(archive.read_bytes())
    record = {"schema_version": 1, "recorded_at_utc": datetime.now(timezone.utc).isoformat(),
              "validation": "java-preparation-report-plus-reference-and-archive-integrity",
              "base_books": base_count, "updated_books": updated_count, "query_cases": query_count,
              "distinct_requests": unique, "document_revisions": status["document_revisions"],
              "frequency_bands": frequency_bands,
              "corpus_manifest_sha256": report["corpus_manifest_sha256"], "query_set_sha256": report["query_set_sha256"],
              "generations": metadata["generations"], "files": artifacts,
              "portable_archive": {"filename": archive.name, "sha256": archive_hash, "bytes": archive.stat().st_size,
                                   "tracked_in_git": False},
              "scope": "Reference inputs and oracle only; no distributed deployment or benchmark certified."}
    (output / "reference.json").write_text(json.dumps(record, sort_keys=True, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")
    (output / "java-preparation-report.json").write_text(json.dumps(report, sort_keys=True, indent=2) + "\n", encoding="utf-8", newline="\n")
    return record


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--java-report", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--archive", type=Path, required=True)
    parser.add_argument("--base-count", type=int, default=1000)
    parser.add_argument("--updated-count", type=int, default=1200)
    parser.add_argument("--queries", type=int, default=200)
    args = parser.parse_args()
    try:
        result = freeze(args.bundle, args.java_report, args.out, args.archive, args.base_count, args.updated_count, args.queries)
        print(json.dumps({"status": "frozen", "corpus_manifest_sha256": result["corpus_manifest_sha256"],
                          "archive_sha256": result["portable_archive"]["sha256"]}, sort_keys=True))
    except (ValueError, KeyError, OSError, zipfile.BadZipFile) as error:
        parser.exit(1, "Freeze failed: " + str(error) + "\n")


if __name__ == "__main__":
    main()
