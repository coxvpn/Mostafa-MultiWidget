#!/bin/sh
# Plain-JVM tests for Mostafa MultiWidget: no emulator, no Android SDK, no JUnit.
# Compiles the pure-logic app files against the small stubs in stubs/ and runs
# tests/MainTest.kt. See TESTS.md in the project root.
#
# Needs a JDK 17+ and kotlinc. Point JAVA_HOME / KOTLINC at them, or keep the
# toolchain in ~/workspace/toolchain (jdk21 + kotlinc), which is the default.
set -eu

HERE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
MAIN="$HERE/../../main/java/app/myipwidget"

JAVA_HOME=${JAVA_HOME:-"$HOME/workspace/toolchain/jdk21"}
KOTLINC=${KOTLINC:-"$HOME/workspace/toolchain/kotlinc/bin/kotlinc"}
if [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA="$JAVA_HOME/bin/java"
    export JAVA_HOME
else
    JAVA=java
fi
command -v "$KOTLINC" >/dev/null 2>&1 || KOTLINC=kotlinc

OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT

# App files under test (read-only imports of Prayer/Qibla/Occasions included).
# DetailDialogs/LineChart/UsageChart are Android UI and are not compiled here.
"$KOTLINC" -nowarn -include-runtime -d "$OUT/tests.jar" \
    "$HERE"/stubs/*.kt \
    "$MAIN/PersianDate.kt" \
    "$MAIN/NearCity.kt" \
    "$MAIN/Occasions.kt" \
    "$MAIN/Prayer.kt" \
    "$MAIN/Qibla.kt" \
    "$MAIN/IpLookup.kt" \
    "$MAIN/Rate.kt" \
    "$MAIN/Weather.kt" \
    "$HERE"/tests/*.kt

"$JAVA" -jar "$OUT/tests.jar"
