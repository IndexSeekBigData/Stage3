"""Serve exactly the frozen raw files through the inherited ingestion URL pattern."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re

from verify_bundle import CONTRACT, bundle_path, load_corpus, read_json, sha256


def make_handler(root, manifest="generation-updated.json"):
    root = Path(root).resolve()
    bundle = read_json(bundle_path(root, "bundle.json"))
    if bundle["schema_version"] != 1:
        raise ValueError("Unsupported bundle schema")
    descriptors = [g for g in bundle["generations"] if g["manifest"] == manifest]
    if len(descriptors) != 1:
        raise ValueError("Choose one generation manifest recorded in bundle.json")
    descriptor = descriptors[0]
    generation_path = bundle_path(root, manifest)
    if sha256(generation_path.read_bytes()) != descriptor["generation_id"]:
        raise ValueError("Generation checksum mismatch")
    corpus_hash, rows = load_corpus(root, bundle["corpus_manifest"])
    generation = read_json(generation_path)
    if generation["schema_version"] != 1 or generation["contract_id"] != CONTRACT:
        raise ValueError("Unsupported generation contract")
    if generation["corpus_manifest_sha256"] != corpus_hash:
        raise ValueError("Corpus manifest checksum mismatch")
    allowed = {}
    for book in generation["books"]:
        row = rows[(book["book_id"], book["revision"])]
        if book["body_sha256"] != row["body_sha256"]:
            raise ValueError("Generation body reference mismatch")
        if book["book_id"] in allowed:
            raise ValueError("Duplicate mirror book")
        allowed[book["book_id"]] = (bundle_path(root, row["raw_path"]), row["raw_sha256"])

    class FrozenMirror(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/health":
                data = json.dumps({"generation_id": descriptor["generation_id"], "books": len(allowed)}).encode()
                self.respond(200, data, "application/json")
                return
            match = re.fullmatch(r"/cache/epub/([1-9][0-9]*)/pg([1-9][0-9]*)\.txt", self.path)
            if not match or match[1] != match[2] or int(match[1]) not in allowed:
                self.respond(404, b"Not found\n", "text/plain")
                return
            path, checksum = allowed[int(match[1])]
            try:
                data = path.read_bytes()
                if sha256(data) != checksum:
                    raise ValueError("Source modified after mirror startup")
            except (OSError, ValueError):
                self.respond(503, b"Frozen source unavailable\n", "text/plain")
                return
            self.respond(200, data, "text/plain; charset=utf-8", checksum)

        def respond(self, status, data, content_type, checksum=None):
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            if checksum:
                self.send_header("ETag", '"' + checksum + '"')
            self.end_headers()
            self.wfile.write(data)

    return FrozenMirror


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bundle", type=Path, required=True)
    parser.add_argument("--generation", default="generation-updated.json")
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8090)
    args = parser.parse_args()
    with ThreadingHTTPServer((args.bind, args.port), make_handler(args.bundle, args.generation)) as server:
        print(f"Frozen corpus mirror: http://{args.bind}:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
