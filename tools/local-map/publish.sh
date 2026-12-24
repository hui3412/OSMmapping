#!/usr/bin/env bash
# Usage: tools/local-map/publish.sh path/to/signed.apk
# Puts a signed build on the update page (gh-pages branch). The branch always holds one commit, because every
# release is about 540 MB and git would otherwise keep all of them.
set -euo pipefail
APK=$(realpath "${1:?Give the signed APK}")
HERE=$(cd "$(dirname "$0")" && pwd)
REMOTE=${LOCAL_MAP_REMOTE:-https://github.com/hui3412/OSMmapping.git}
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
python3 "$HERE/updater/make_update.py" "$APK" "$T/site"
cd "$T/site"; touch .nojekyll
OLD=$(git ls-remote "$REMOTE" refs/heads/gh-pages | cut -f1)
git init -q -b gh-pages; git add -A; git commit -q -m "Update page data"
git -c http.postBuffer=700000000 push --force-with-lease=gh-pages:"$OLD" "$REMOTE" gh-pages
echo "Published. The page changes a few minutes after the push."
