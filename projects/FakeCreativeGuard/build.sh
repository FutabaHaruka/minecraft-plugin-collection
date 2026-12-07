#!/usr/bin/env bash
# Usage: bash build.sh [version] [output.jar]
# SPIGOT_JAR and PROTOCOLLIB_JAR may point to the pinned dependencies locally.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
RESOURCES="$ROOT/src/main/resources"
VERSION="${1:-$(sed -nE 's/^version: ([^[:space:]]+)[[:space:]]*$/\1/p' "$RESOURCES/plugin.yml")}"
[[ "$VERSION" =~ ^[A-Za-z0-9][A-Za-z0-9._+-]*$ ]] || { echo "Invalid version: $VERSION" >&2; exit 1; }
OUT="${2:-$ROOT/FakeCreativeGuard-$VERSION.jar}"
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAR="${JAR:-${JAVA_HOME:+$JAVA_HOME/bin/}jar}"

LIBS="$ROOT/libs"
SPIGOT="${SPIGOT_JAR:-$LIBS/spigot-api-1.12.2.jar}"
PROTOCOL="${PROTOCOLLIB_JAR:-$LIBS/ProtocolLib-4.8.0.jar}"
SPIGOT_URL="https://hub.spigotmc.org/nexus/content/repositories/snapshots/org/spigotmc/spigot-api/1.12.2-R0.1-SNAPSHOT/spigot-api-1.12.2-R0.1-20180712.012057-156.jar"
PROTOCOL_URL="https://github.com/dmulloy2/ProtocolLib/releases/download/4.8.0/ProtocolLib.jar"
SPIGOT_SHA256="22ca0ff290aa2d3066348d623e9c8998e58a49f2fee91bc06e3de96b2544e909"
PROTOCOL_SHA256="95d73b881b5184bbc9629b8b1a6828f0996b754bcaa37197f2d478031cce1683"

mkdir -p "$ROOT/build-offline" "$(dirname "$OUT")"
BUILD="$(mktemp -d "$ROOT/build-offline/run.XXXXXX")"
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/classes"

verify_sha256() {
  local file="$1" expected="$2" result
  if command -v sha256sum >/dev/null; then
    result="$(sha256sum < "$file")"
  else
    result="$(shasum -a 256 < "$file")"
  fi
  if [[ "${result%% *}" != "$expected" ]]; then
    echo "SHA-256 mismatch: $file" >&2
    return 1
  fi
}

resolve_dependency() {
  local file="$1" url="$2" expected="$3" supplied="$4"
  if [[ -f "$file" ]]; then
    verify_sha256 "$file" "$expected"
    return
  fi
  if [[ -n "$supplied" ]]; then
    echo "Dependency JAR not found: $file" >&2
    return 1
  fi
  local download="$BUILD/$(basename "$file")"
  printf 'Downloading %s\n' "$(basename "$file")"
  curl --fail --silent --show-error --location --retry 3 --connect-timeout 20 --max-time 120 --output "$download" "$url"
  verify_sha256 "$download" "$expected"
  mkdir -p "$LIBS"
  mv -f "$download" "$file"
}

resolve_dependency "$SPIGOT" "$SPIGOT_URL" "$SPIGOT_SHA256" "${SPIGOT_JAR:-}"
resolve_dependency "$PROTOCOL" "$PROTOCOL_URL" "$PROTOCOL_SHA256" "${PROTOCOLLIB_JAR:-}"
find "$ROOT/src/main/java" -name '*.java' -print0 \
  | xargs -0 "$JAVAC" -source 8 -target 8 -encoding UTF-8 -cp "$SPIGOT:$PROTOCOL" -d "$BUILD/classes"
cp -R "$RESOURCES/." "$BUILD/classes/"
sed -E "s/^version: .*/version: $VERSION/" "$RESOURCES/plugin.yml" > "$BUILD/classes/plugin.yml"
printf 'Manifest-Version: 1.0\nImplementation-Title: FakeCreativeGuard\nImplementation-Version: %s\n\n' "$VERSION" > "$BUILD/MANIFEST.MF"
"$JAR" cfm "$BUILD/plugin.jar" "$BUILD/MANIFEST.MF" -C "$BUILD/classes" .
mv -f "$BUILD/plugin.jar" "$OUT"
echo "Built: $OUT"
