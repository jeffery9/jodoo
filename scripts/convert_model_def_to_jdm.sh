#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [ ! -f out/jodoo/core/module/JdmModelClassGenerator.class ]; then
  javac -d out $(find src -name '*.java')
fi
exec java -cp out JdmModelClassGenerateMain "$@"
