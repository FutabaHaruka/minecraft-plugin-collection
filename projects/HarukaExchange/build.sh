#!/usr/bin/env bash
# Usage: RUN_TESTS=1 bash build.sh [version] [output.jar]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
RESOURCES="$ROOT/src/main/resources"
VERSION="${1:-$(sed -nE 's/^version: ([^[:space:]]+)[[:space:]]*$/\1/p' "$RESOURCES/plugin.yml")}"
[[ "$VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || { echo "Invalid version: $VERSION" >&2; exit 1; }
OUT="${2:-$ROOT/HarukaExchange-$VERSION.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAR="${JAR:-${JAVA_HOME:+$JAVA_HOME/bin/}jar}"
JAVA="${JAVA:-${JAVA_HOME:+$JAVA_HOME/bin/}java}"

mkdir -p "$ROOT/build-offline" "$(dirname "$OUT")"
BUILD="$(mktemp -d "$ROOT/build-offline/run.XXXXXX")"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/stubs" "$BUILD/classes"
find "$ROOT/stubs" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -d "$BUILD/stubs"
find "$ROOT/src/main/java" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$BUILD/stubs" -d "$BUILD/classes"

if [[ "${RUN_TESTS:-0}" == 1 ]]; then
  mkdir -p "$BUILD/tests"
  find "$ROOT/tests" -name '*.java' -print0 \
    | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$BUILD/stubs:$BUILD/classes" -d "$BUILD/tests"
  "$JAVA" -cp "$BUILD/stubs:$BUILD/classes:$BUILD/tests" LogicTest
fi

cp -R "$RESOURCES/." "$BUILD/classes/"
sed -E "s/^version: .*/version: $VERSION/" "$RESOURCES/plugin.yml" > "$BUILD/classes/plugin.yml"
printf 'Manifest-Version: 1.0\nImplementation-Title: HarukaExchange\nImplementation-Version: %s\n\n' "$VERSION" > "$BUILD/MANIFEST.MF"
"$JAR" cfm "$BUILD/plugin.jar" "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
mv -f "$BUILD/plugin.jar" "$OUT"
echo "Built: $OUT"
