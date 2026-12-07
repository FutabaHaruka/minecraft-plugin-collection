#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
RESOURCES="$ROOT/src/main/resources"
VERSION="${1:-$(sed -nE 's/^version: ([^[:space:]]+)[[:space:]]*$/\1/p' "$RESOURCES/plugin.yml")}"
[[ "$VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || { echo "Invalid version: $VERSION" >&2; exit 1; }
OUT="${2:-$ROOT/CrownControl-$VERSION.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAR="${JAR:-${JAVA_HOME:+$JAVA_HOME/bin/}jar}"

mkdir -p "$ROOT/build-offline" "$(dirname "$OUT")"
BUILD="$(mktemp -d "$ROOT/build-offline/run.XXXXXX")"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/stubs" "$BUILD/classes" "$BUILD/classes/META-INF"
find "$ROOT/src/offlineStubs/java" -name '*.java' -print0 | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -d "$BUILD/stubs"
find "$ROOT/src/compileOnly/java" -name '*.java' -print0 | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$BUILD/stubs" -d "$BUILD/stubs"
find "$ROOT/src/main/java" -name '*.java' -print0 | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$BUILD/stubs" -d "$BUILD/classes"
cp -R "$RESOURCES/." "$BUILD/classes/"
cp "$ROOT/LICENSE" "$BUILD/classes/META-INF/LICENSE"
sed -E "s/^version: .*/version: $VERSION/" "$RESOURCES/plugin.yml" > "$BUILD/classes/plugin.yml"
printf 'Manifest-Version: 1.0\nImplementation-Title: CrownControl\nImplementation-Version: %s\n\n' "$VERSION" > "$BUILD/MANIFEST.MF"
"$JAR" cfm "$BUILD/plugin.jar" "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
mv -f "$BUILD/plugin.jar" "$OUT"
echo "Built: $OUT"
