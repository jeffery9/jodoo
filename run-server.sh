#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

COMPILE=1
ARGS=()
for arg in "$@"; do
  case "$arg" in
    --no-compile) COMPILE=0 ;;
    *) ARGS+=("$arg") ;;
  esac
done

if [[ "$COMPILE" -eq 1 ]]; then
  javac -d out $(find src -name '*.java')
  cp release.py out/release.py
  (cd src && find . -type f ! -name '*.java' | while IFS= read -r f; do
    mkdir -p "../out/$(dirname "$f")"; cp "$f" "../out/$f";
  done)
  if [ -d addons ]; then
    if [ -d out/addons ]; then rm -r out/addons; fi
    ADDON_JAVA=$(find addons -path '*/tests' -prune -o -name '*.java' -type f -print)
    if [ -n "$ADDON_JAVA" ]; then javac -d out -cp out $ADDON_JAVA; fi
    (cd addons && find . -path '*/tests' -prune -o -type f -print | while IFS= read -r f; do
      mkdir -p "../out/addons/$(dirname "$f")"; cp "$f" "../out/addons/$f";
    done)
  fi
  javac -d out -cp out host/*.java
  java -cp out jodoo.host.WasmBuild
fi
exec java -cp out jodoo.host.JodooServerMain "${ARGS[@]+"${ARGS[@]}"}"
