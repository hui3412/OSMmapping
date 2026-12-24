#!/usr/bin/env bash
# Usage: tools/local-map/build.sh 5663
# Set LOCAL_MAP_KEYSTORE to kokoro-personal.p12 and LOCAL_MAP_KEYSTORE_PASS_FILE to signing.pass for a build that
# can update the installed app. Without them it is signed with a debug key and only good for checking that it builds.
set -euo pipefail
VERSION=${1:?Give a version number higher than the last release}
REPO=$(cd "$(dirname "$0")/../.." && pwd); ROOT=$(dirname "$REPO")
export LANG=C.UTF-8 LC_ALL=C.UTF-8 # a resource file name contains "ß"
export ANDROID_HOME=$ROOT/osmand-build/sdk APK_NUMBER_VERSION=$VERSION
if [ -n "${LOCAL_MAP_KEYSTORE:-}" ]; then
	export OSMAND_PERSONAL_KEYSTORE=$LOCAL_MAP_KEYSTORE
	OSMAND_PERSONAL_STORE_PASSWORD=$(cat "$LOCAL_MAP_KEYSTORE_PASS_FILE"); export OSMAND_PERSONAL_STORE_PASSWORD
fi
cd "$REPO"
./gradlew :OsmAnd:assembleNightlyFreeOpenglArm64Debug -PkokoroDemoApk=../kokoro/model-assets.zip \
	"-Dorg.gradle.jvmargs=-Xmx8g -Dfile.encoding=UTF-8" --console=plain
APK=OsmAnd/build/outputs/apk/nightlyFreeOpenglArm64/debug/OsmAnd-nightlyFree-opengl-arm64-debug.apk
"$ANDROID_HOME/build-tools/36.0.0/aapt2" dump badging "$APK" | head -1
"$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --print-certs "$APK" 2>/dev/null | grep SHA-256
echo "$REPO/$APK"
