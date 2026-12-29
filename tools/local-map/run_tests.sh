#!/bin/bash
# Runs the checks in tools/local-map/tests against the app as it was last compiled, three at a time.
# Usage: tools/local-map/run_tests.sh [name...]   for example: run_tests.sh StopOrder GetOffRules
# UpdateTest needs OLD_APK, NEW_APK and SITE (the folder make_update.py wrote for NEW_APK); without them it is skipped.
# The Fuzz tests use random input, SEED=2 in front gives other input.
# VoicePromptsTest needs LEXICON (lexicon-us-en.txt of kokoro-multi-lang-v1_1); it is looked for in the app's assets.
cd "$(dirname "$0")/../.." || exit 1
VARIANT=${VARIANT:-nightlyFreeOpenglArm64Debug}
G=${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1
jar() { find "$G/$1" -name "$2" 2>/dev/null | head -1; }
K=2.1.20
CLASSES=$(find OsmAnd/build -type d -path "*kotlin-classes/$VARIANT" | head -1)
[ -d "$CLASSES" ] || { echo "Compile the app first (LOCAL_MAP.md, Build)"; exit 1; }
STDLIB=$(jar org.jetbrains.kotlin/kotlin-stdlib "kotlin-stdlib-$K.jar")
COMPILER=$(jar org.jetbrains.kotlin/kotlin-compiler-embeddable "kotlin-compiler-embeddable-$K.jar"):$STDLIB
for m in kotlin-script-runtime:$K kotlin-reflect:$K kotlin-daemon-embeddable:$K; do
	COMPILER=$COMPILER:$(jar org.jetbrains.kotlin/${m%:*} "${m%:*}-${m#*:}.jar")
done
COMPILER=$COMPILER:$(jar org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm "kotlinx-coroutines-core-jvm-1.8*.jar"):$(jar org.jetbrains.intellij.deps/trove4j "trove4j*.jar"):$(jar org.jetbrains/annotations "annotations-13.0.jar")
JAVA_LIB=$(find OsmAnd-java/build/libs -name "OsmAnd-java-master*.jar" 2>/dev/null | head -1)
SHARED_LIB=OsmAnd-shared/build/classes/kotlin/jvm/main:OsmAnd-shared/build/tmp/kotlin-classes/debug # The tests that calculate a route need it
JAVA_CLASSES=$(find OsmAnd/build/intermediates/javac -type d -path "*/$VARIANT/*" -name classes 2>/dev/null | head -1)
CP=$JAVA_LIB:$CLASSES:$JAVA_CLASSES:$STDLIB:$SHARED_LIB:OsmAnd-java/libs/gnu-trove-osmand.jar:$(jar org.json/json "json-*.jar"):$(jar org.mozilla/rhino "rhino-*.jar"):$(jar commons-logging/commons-logging "commons-logging-*.jar"):$(jar com.google.openlocationcode/openlocationcode "openlocationcode-*.jar"):$(find "$G/net.sf.kxml" "$G/kxml2" "$G/xpp3" -name "*.jar" 2>/dev/null | grep -v sources | tr '\n' ':')
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT; mkdir "$OUT/c" "$OUT/log"
java -Xmx2g -cp "$COMPILER" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -nowarn -Xfriend-paths="$CLASSES" -jvm-target 17 \
	-cp "$CP" -d "$OUT/c" tools/local-map/tests/*.kt || { echo "The tests do not compile"; exit 1; }
LEXICON=${LEXICON:-$(find OsmAnd/assets OsmAnd/build -name lexicon-us-en.txt 2>/dev/null | head -1)}

run() {
	local args=() t=$1 start=$SECONDS code
	case $t in
		AvoidedRides|LastRide|LineRuns|LineSearch|MultiStop|NearbyDepartures|OnBoard|PointlessRide|RideFuzz|SensibleTrips|StopDepartures|TightTransfer|TransitFuzz) args=(OsmAnd/assets);;
		RulesFuzz) args=(OsmAnd/assets "$LEXICON");;
		BikeShare|RoadClosed) args=(../resources/test-resources/routing);;
		PlaceGroups) args=(OsmAnd-java/src/main/resources/net/osmand/osm/poi_types.xml);;
		VoicePrompts) [ -f "$LEXICON" ] || { echo "SKIP $t (no LEXICON)"; return 0; }
			args=(../resources/voice/en/en_tts.js OsmAnd/assets "$LEXICON");;
		Update) [ -f "$OLD_APK" ] && [ -f "$NEW_APK" ] && [ -d "$SITE" ] || { echo "SKIP $t (no OLD_APK, NEW_APK and SITE)"; return 0; }
			args=("$OLD_APK" "$SITE" "$NEW_APK" "$OUT/update");;
	esac
	local file=tools/local-map/tests/${t}Test.java
	if [ -f "$file" ]; then
		if grep -q "^package" "$file"; then
			mkdir -p "$OUT/$t" && javac -nowarn -cp "$CP" -d "$OUT/$t" "$file" >"$OUT/log/$t" 2>&1 &&
				java -Xmx1g -ea -cp "$OUT/$t:$CP" "$(sed -n 's/^package \(.*\);/\1/p' "$file").${t}Test" "${args[@]}" >>"$OUT/log/$t" 2>&1
		else
			java -Xmx1g -ea -cp "$CP" "$file" "${args[@]}" >"$OUT/log/$t" 2>&1
		fi
	else
		java -Xmx1g -ea -cp "$OUT/c:$CP" "${t}TestKt" "${args[@]}" >"$OUT/log/$t" 2>&1
	fi
	code=$?
	if [ $code = 0 ]; then echo "OK   $t ($((SECONDS - start)) s)"; else echo "FAIL $t"; grep "^FAIL" "$OUT/log/$t"; tail -15 "$OUT/log/$t"; return 1; fi
}

if [ $# = 0 ]; then set -- $(ls tools/local-map/tests | sed 's/Test\..*//'); fi
failed=0
for t; do
	while [ "$(jobs -rp | wc -l)" -ge 3 ]; do wait -n || failed=1; done
	run "$t" &
done
while [ -n "$(jobs -p)" ]; do wait -n; c=$?; [ $c = 127 ] && break; [ $c = 0 ] || failed=1; done
[ $failed = 0 ] && echo "All passed" || echo "Some failed"
exit $failed
