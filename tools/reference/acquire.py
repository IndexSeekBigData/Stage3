"""Acquire a pinned UTF-8 corpus from an approved Gutenberg mirror.

This command downloads source bytes only. Java prepare performs authoritative
parsing, metadata/language validation and oracle generation afterwards.
"""
import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

CATALOG = "https://www.gutenberg.org/cache/epub/feeds/pg_catalog.csv"
DEFAULT_MIRROR = "https://gutenberg.pglaf.org"
MAX_BOOK = 32 * 1024 * 1024
MAX_CATALOG = 128 * 1024 * 1024
SELECTION_HEADER = ["book_id", "split", "source_url", "raw_path"]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def exact(path, raw):
    path = Path(path)
    if path.exists():
        if path.read_bytes() != raw:
            raise ValueError("Refusing to overwrite changed file: " + str(path))
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, prefix=".acquire-", suffix=".part", delete=False) as stream:
        temporary = Path(stream.name)
        stream.write(raw)
    try:
        temporary.replace(path)
    finally:
        temporary.unlink(missing_ok=True)


def fetch(url, maximum, opener=urllib.request.urlopen):
    request = urllib.request.Request(url, headers={"User-Agent": "InverSeek-Corpus/1.0 (academic offline corpus preparation)"})
    with opener(request, timeout=60) as response:
        # Do not follow a mirror redirect to the human-facing Gutenberg host.
        if urllib.parse.urlsplit(response.geturl()).hostname != urllib.parse.urlsplit(url).hostname:
            raise ValueError("Cross-host redirect rejected: " + response.geturl())
        raw = response.read(maximum + 1)
        if len(raw) > maximum:
            raise ValueError("Download exceeds byte limit")
        return raw


def candidates(raw):
    reader = csv.DictReader(io.StringIO(raw.decode("utf-8-sig"), newline=""))
    if not {"Text#", "Type", "Language"}.issubset(reader.fieldnames or []):
        raise ValueError("Unsupported Gutenberg catalog CSV columns")
    ids = set()
    for row in reader:
        if row["Type"].strip().lower() != "text" or row["Language"].strip().lower() != "en":
            continue
        book_id = int(row["Text#"])
        if 1 <= book_id < 9_000_000:
            ids.add(book_id)
    return sorted(ids)


def acquire(output, count, base_count, pause, mirror, catalog_file=None):
    output = Path(output).resolve()
    if count <= base_count or base_count <= 0 or pause < 2:
        raise ValueError("Require count > base-count > 0 and pause >= 2 seconds")
    host = urllib.parse.urlsplit(mirror)
    if host.scheme != "https" or not host.hostname or host.username or host.query or host.fragment:
        raise ValueError("Mirror must be an HTTPS base URL without credentials/query/fragment")
    if host.hostname.lower() in {"gutenberg.org", "www.gutenberg.org", "dev.gutenberg.org"}:
        raise ValueError("Use an approved download mirror, not the human-facing Gutenberg website")
    output.mkdir(parents=True, exist_ok=True)
    frozen = (output / "selection.csv").exists()
    catalog_path = output / "catalog.csv"
    if not catalog_path.exists():
        raw_catalog = Path(catalog_file).read_bytes() if catalog_file else fetch(CATALOG, MAX_CATALOG)
        exact(catalog_path, raw_catalog)
    raw_catalog = catalog_path.read_bytes()
    configuration = {"schema_version": 1, "count": count, "base_count": base_count,
                     "mirror": mirror.rstrip("/"), "catalog_sha256": sha(raw_catalog)}
    exact(output / "acquisition.json", (json.dumps(configuration, sort_keys=True) + "\n").encode())
    rows = []
    # Bound mirror failures rather than scanning the entire catalog for hours.
    for book_id in candidates(raw_catalog)[:count + max(20, count // 4)]:
        relative = f"raw/{book_id}.txt"
        source_url = f"{mirror.rstrip('/')}/cache/epub/{book_id}/pg{book_id}.txt"
        path = output / relative
        receipt = output / "receipts" / f"{book_id}.json"
        rejected = output / "rejected" / f"{book_id}.json"
        if rejected.exists():
            continue
        if receipt.exists():
            saved = json.loads(receipt.read_text(encoding="utf-8"))
            if saved["source_url"] != source_url or not path.is_file() or sha(path.read_bytes()) != saved["raw_sha256"]:
                raise ValueError("Cached source/receipt mismatch for " + str(book_id))
        else:
            if frozen:
                raise ValueError("Frozen selection has a missing receipt; refusing replacement")
            if path.exists():
                raise ValueError("Source without a completed receipt: " + str(path))
            try:
                raw = fetch(source_url, MAX_BOOK)
                raw.decode("utf-8")
            except urllib.error.HTTPError as error:
                if error.code not in (404, 410):
                    raise
                exact(rejected, (json.dumps({"book_id": book_id, "http_status": error.code, "source_url": source_url}) + "\n").encode())
                continue
            except UnicodeDecodeError:
                exact(rejected, (json.dumps({"book_id": book_id, "reason": "not-utf8", "source_url": source_url}) + "\n").encode())
                continue
            finally:
                time.sleep(pause)
            exact(path, raw)
            exact(receipt, (json.dumps({"book_id": book_id, "source_url": source_url, "raw_sha256": sha(raw)}, sort_keys=True) + "\n").encode())
        rows.append([book_id, "base" if len(rows) < base_count else "addition", source_url, relative])
        if len(rows) % 25 == 0:
            print(f"Verified {len(rows)}/{count} source files", flush=True)
        if len(rows) == count:
            break
    if len(rows) != count:
        raise ValueError(f"Insufficient available UTF-8 sources: {len(rows)}/{count}")
    stream = io.StringIO(newline="")
    writer = csv.writer(stream, lineterminator="\n")
    writer.writerow(SELECTION_HEADER)
    writer.writerows(rows)
    exact(output / "selection.csv", stream.getvalue().encode("utf-8"))
    return {"status": "source-selection-frozen", "source_files": len(rows),
            "selection_sha256": sha((output / "selection.csv").read_bytes()),
            "next": "Run Java prepare; source acquisition alone does not certify corpus semantics."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--count", type=int, default=1200)
    parser.add_argument("--base-count", type=int, default=1000)
    parser.add_argument("--pause", type=float, default=2)
    parser.add_argument("--mirror", default=DEFAULT_MIRROR)
    parser.add_argument("--catalog", type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(acquire(args.out, args.count, args.base_count, args.pause, args.mirror, args.catalog), sort_keys=True))
    except (ValueError, OSError, urllib.error.URLError, KeyError) as error:
        parser.exit(1, "Acquisition failed (no completed selection published): " + str(error) + "\n")


if __name__ == "__main__":
    main()
