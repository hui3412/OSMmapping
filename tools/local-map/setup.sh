#!/usr/bin/env bash
# Prepares everything the build needs next to this checkout. Safe to run again. Linux, JDK 21, about 15 GB free.
set -euo pipefail
REPO=$(cd "$(dirname "$0")/../.." && pwd); ROOT=$(dirname "$REPO")
RES_COMMIT=dae4ff75025cdb8c032ba8e81b5ae68ee177d785
SHERPA=https://github.com/k2-fsa/sherpa-onnx/releases/download

# 1. OsmAnd resources, with this project's e-bike routing and voice changes
if [ ! -d "$ROOT/resources/.git" ]; then
	# In a folder of its own first, so that a lost connection does not look like a finished one the next time
	T=$ROOT/resources.part; rm -rf "$T"; git init -q "$T"
	git -C "$T" fetch -q --depth 1 https://github.com/osmandapp/OsmAnd-resources.git $RES_COMMIT
	git -C "$T" checkout -q FETCH_HEAD
	git -C "$T" apply "$REPO/tools/local-map/resources.patch"
	mv "$T" "$ROOT/resources"
fi

# 2. Android SDK
SDK=$ROOT/osmand-build/sdk
if [ ! -d "$SDK/platforms/android-36" ]; then
	mkdir -p "$SDK/cmdline-tools"; T=$(mktemp -d)
	curl -fsSLo "$T/clt.zip" https://dl.google.com/android/repository/commandlinetools-linux-9862592_latest.zip
	unzip -q "$T/clt.zip" -d "$T"; rm -rf "$SDK/cmdline-tools/latest"; mv "$T/cmdline-tools" "$SDK/cmdline-tools/latest"
	(yes || true) | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null
	"$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-36" "build-tools;36.0.0" "platform-tools"
	rm -rf "$T"
fi

# 3. Offline voice: runtime library and Kokoro model
AAR=$ROOT/osmand-build/sherpa-onnx-2.0.2.aar
[ -f "$AAR" ] || { curl -fsSLo "$AAR.part" $SHERPA/v2.0.2/sherpa-onnx-2.0.2.aar; mv "$AAR.part" "$AAR"; }
VOICE=$ROOT/kokoro/model-assets.zip
if [ ! -f "$VOICE" ]; then
	T=$ROOT/kokoro/tmp; mkdir -p "$T/assets"
	curl -fsSL $SHERPA/tts-models/kokoro-multi-lang-v1_1.tar.bz2 | tar -xj -C "$T/assets"
	(cd "$T" && python3 -c "
import os, zipfile
with zipfile.ZipFile('../model-assets.part', 'w') as z:
    for d, _, files in os.walk('assets'):
        for f in files: z.write(os.path.join(d, f))")
	mv "$ROOT/kokoro/model-assets.part" "$VOICE"; rm -rf "$T"
fi
echo "Ready. Next: tools/local-map/build.sh <version number>"
