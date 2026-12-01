#!/usr/bin/env bash
# Compiles Machi's own Filament materials (M5) with matc of the library's exact version.
#   tools/filament/materials/*.mat  →  app/src/main/assets/materials/*.filamat
# The .filamat files are committed (matc itself is not in git); rerun after editing a .mat.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
VERSION="$(sed -n 's/^filament = "\(.*\)"/\1/p' "$ROOT/gradle/libs.versions.toml")"
MATC="$ROOT/tools/filament/$VERSION/bin/matc"
OUT="$ROOT/app/src/main/assets/materials"

if [[ ! -x "$MATC" ]]; then
  echo "matc $VERSION not found at $MATC — see tools/filament/README.md" >&2
  exit 1
fi

mkdir -p "$OUT"
for src in "$ROOT"/tools/filament/materials/*.mat; do
  name="$(basename "$src" .mat)"
  # Mobile shaders (ESSL) for the OpenGL ES backend the app uses.
  "$MATC" --platform mobile --api opengl --output "$OUT/$name.filamat" "$src"
  echo "$name.filamat  $(wc -c < "$OUT/$name.filamat" | tr -d ' ') bytes"
done
