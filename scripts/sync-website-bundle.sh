#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 /path/to/hcu-chronicle-hub" >&2
  exit 2
fi

WEBSITE_ROOT="$(cd "$1" && pwd)"
NATIVE_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="$NATIVE_ROOT/app/src/main/assets/web"

if [[ ! -f "$WEBSITE_ROOT/package.json" || ! -f "$WEBSITE_ROOT/src/main.tsx" ]]; then
  echo "The supplied path does not look like the BanterLore website repository." >&2
  exit 2
fi

npm --prefix "$WEBSITE_ROOT" run build
if [[ ! -f "$WEBSITE_ROOT/dist/index.html" ]]; then
  echo "Website build completed without dist/index.html; refusing to overwrite Android assets." >&2
  exit 1
fi

rm -rf "$DEST"
mkdir -p "$DEST"
cp -a "$WEBSITE_ROOT/dist/." "$DEST/"

# The Android host may cold-start at /post/<id>; pin any relative resource URLs to the SPA root.
python3 - "$DEST/index.html" <<'PY'
from pathlib import Path
import sys

index = Path(sys.argv[1])
html = index.read_text(encoding="utf-8")
if "<base " not in html.lower():
    html = html.replace("<head>", '<head>\n    <base href="/" />', 1)
index.write_text(html, encoding="utf-8")
PY

python3 - "$DEST" <<'PY'
from pathlib import Path
import re
import sys

root = Path(sys.argv[1])
html = (root / "index.html").read_text(encoding="utf-8")
refs = re.findall(r'(?:src|href)=["\'](/?assets/[^"\']+)', html)
missing = [ref for ref in refs if not (root / ref.lstrip("/")).is_file()]
if missing:
    raise SystemExit("Missing packaged website asset(s): " + ", ".join(missing))
print(f"Synced website bundle: {len(list(root.rglob('*')))} entries; {len(refs)} HTML asset references verified.")
PY
