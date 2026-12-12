#!/usr/bin/env bash
set -euo pipefail

scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
mkdir -p "$scratch/plugin/scripts" "$scratch/export/1.1.0"
cp "$(dirname "$0")/sync-contract.sh" "$scratch/plugin/scripts/"
export_dir="$scratch/export/1.1.0"
dest="$scratch/plugin/src/test/resources/ulticloud/developer-client/1.1.0"
python3 - "$export_dir" <<'PY'
import hashlib, json, pathlib, sys
export = pathlib.Path(sys.argv[1])
fixture = b"fixture\n"
(export / "fixture.txt").write_bytes(fixture)
manifest = json.dumps({"files": {"fixture.txt": hashlib.sha256(fixture).hexdigest()}}).encode()
(export / "MANIFEST.json").write_bytes(manifest)
(export.parent / "RELEASES.json").write_text(json.dumps({"frozen": {"1.1.0": hashlib.sha256(manifest).hexdigest()}}))
PY
bash "$scratch/plugin/scripts/sync-contract.sh" "$export_dir"
cp -R "$export_dir" "$scratch/expected"
diff -r "$scratch/expected" "$dest"
printf '\n' >> "$export_dir/MANIFEST.json"
if bash "$scratch/plugin/scripts/sync-contract.sh" "$export_dir" > "$scratch/error" 2>&1; then
    echo 'Expected a frozen manifest hash mismatch' >&2
    exit 1
fi
cat "$scratch/error"
grep -qi 'manifest.*sha256 mismatch' "$scratch/error"
diff -r "$scratch/expected" "$dest"
