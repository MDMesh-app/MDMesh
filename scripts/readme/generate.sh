#!/bin/sh
# Regenerates every image in docs/readme/ from the console build. See README.md in this folder.
#   ./generate.sh           uses the existing web/dist
#   ./generate.sh --build   builds web/ first
set -e
cd "$(dirname "$0")"
if [ "$1" = "--build" ]; then # as release.yml builds the console's image: with the release agent's signing checksum
  CK=$(../../release/apk-checksum.sh --recorded)
  (cd ../../web && VITE_AGENT_PACKAGE=com.mdmesh.agent VITE_AGENT_CHECKSUM=$CK VITE_AGENT_APK_URL=/files/agent.apk npm run build)
fi
[ -f ../../web/dist/index.html ] || { echo "web/dist not found: run ./generate.sh --build (after npm ci in web/)"; exit 1; }
[ -d node_modules ] || npm install --no-audit --no-fund
PY=${PYTHON:-python3}
[ -x .venv/bin/python ] && PY=.venv/bin/python
"$PY" -c 'import fontTools' 2>/dev/null || {
  echo "The SVG step needs Python with fontTools:"
  echo "  python3 -m venv scripts/readme/.venv && scripts/readme/.venv/bin/pip install -r scripts/readme/requirements.txt"
  exit 1
}
# The console's clock starts at the commit's time, so the same commit gives the same bytes.
SHOTS_EPOCH=${SHOTS_EPOCH:-$(git log -1 --format=%ct)}
export SHOTS_EPOCH
# README images show the newest release everywhere (versions.mjs); the banner gets it from here.
README_NEWEST=$(node -e "import('./versions.mjs').then((m) => console.log(m.NEWEST))")
export README_NEWEST
# docs/readme holds only this script's output: start empty, so an image it no longer makes doesn't stay behind.
rm -f ../../docs/readme/*
node capture.mjs        # console crops, 2x, light + dark   -> .cache/shots/
node compose.mjs        # hero, features, how-it-works parts -> docs/readme/*.webp, .cache/parts/
node pages.mjs          # whole console pages for the docs -> docs/readme/page-*.webp
"$PY" svg/build.py      # banner, how-it-works, architecture -> docs/readme/*.svg
ls -l ../../docs/readme
