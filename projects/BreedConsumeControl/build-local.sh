#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
PIXELMON_JAR="${1:?Usage: $0 /path/to/Pixelmon-1.12.2-8.4.2-universal.jar [version] [output.jar]}"
[[ -f "$PIXELMON_JAR" ]] || { echo "Pixelmon JAR not found: $PIXELMON_JAR" >&2; exit 1; }
PIXELMON_JAR="$(cd "$(dirname "$PIXELMON_JAR")" && pwd)/$(basename "$PIXELMON_JAR")"
RESOURCES="$ROOT/src/main/resources"
VERSION="${2:-$(sed -nE 's/^version: ([^[:space:]]+)[[:space:]]*$/\1/p' "$RESOURCES/plugin.yml")}"
[[ "$VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || { echo "Invalid version: $VERSION" >&2; exit 1; }
OUT="${3:-$ROOT/BreedConsumeControl-$VERSION.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAR="${JAR:-${JAVA_HOME:+$JAVA_HOME/bin/}jar}"

mkdir -p "$ROOT/build" "$(dirname "$OUT")"
if [[ -n "${BREED_BUILD_DIR:-}" ]]; then
  # Audit runners retain compiler output in their own disposable directory.
  BUILD="$BREED_BUILD_DIR"
  mkdir "$BUILD"
else
  BUILD="$(mktemp -d "$ROOT/build/run.XXXXXX")"
  trap 'rm -rf "$BUILD"' EXIT
fi
mkdir -p "$BUILD/stubs" "$BUILD/classes"
find "$ROOT/src/offlineStubs/java" "$ROOT/src/compileOnly/java" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -d "$BUILD/stubs"
find "$ROOT/src/main/java" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$BUILD/stubs:$PIXELMON_JAR" -d "$BUILD/classes"
cp -R "$RESOURCES/." "$BUILD/classes/"
sed -E "s/^version: .*/version: $VERSION/" "$RESOURCES/plugin.yml" > "$BUILD/classes/plugin.yml"
printf 'Manifest-Version: 1.0\nImplementation-Title: BreedConsumeControl\nImplementation-Version: %s\n\n' "$VERSION" > "$BUILD/MANIFEST.MF"
"$JAR" cfm "$BUILD/plugin.jar" "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
mv -f "$BUILD/plugin.jar" "$OUT"
echo "Built: $OUT"
