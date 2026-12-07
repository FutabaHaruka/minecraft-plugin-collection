#!/usr/bin/env bash
# Usage: bash build.sh [version] [output.jar] (JDK 17+)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
RESOURCES="$ROOT/src/main/resources"
DESCRIPTOR="$RESOURCES/META-INF/mods.toml"
VERSION="${1:-$(sed -nE 's/^version="([^"]+)"[[:space:]]*$/\1/p' "$DESCRIPTOR")}"
[[ "$VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || { echo "Invalid version: $VERSION" >&2; exit 1; }
OUT="${2:-$ROOT/immortalers_delight_recipe_fix-1.20.1-forge-$VERSION.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAR="${JAR:-${JAVA_HOME:+$JAVA_HOME/bin/}jar}"

mkdir -p "$ROOT/build-offline" "$(dirname "$OUT")"
BUILD="$(mktemp -d "$ROOT/build-offline/run.XXXXXX")"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/stubs" "$BUILD/classes"
find "$ROOT/stubs" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" --release 17 -encoding UTF-8 -d "$BUILD/stubs"
find "$ROOT/src/main/java" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" --release 17 -encoding UTF-8 -cp "$BUILD/stubs" -d "$BUILD/classes"
cp -R "$RESOURCES/." "$BUILD/classes/"
sed -E "s/^version=\"[^\"]+\".*/version=\"$VERSION\"/" "$DESCRIPTOR" > "$BUILD/classes/META-INF/mods.toml"
sed -E "s/^Implementation-Version: .*/Implementation-Version: $VERSION/" "$ROOT/MANIFEST.MF" > "$BUILD/MANIFEST.MF"
"$JAR" cfm "$BUILD/mod.jar" "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
mv -f "$BUILD/mod.jar" "$OUT"
echo "Built: $OUT"
