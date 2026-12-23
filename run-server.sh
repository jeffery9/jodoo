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
  javac -d out -cp out host/*.java
fi
exec java -cp out jodoo.host.JodooServerMain "${ARGS[@]+"${ARGS[@]}"}"
