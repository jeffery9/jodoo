#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
javac -d out $(find src -name '*.java')
(cd src && find . -type f ! -name '*.java' | while IFS= read -r f; do
  mkdir -p "../out/$(dirname "$f")"; cp "$f" "../out/$f";
done)
if [ -d addons ]; then
  if [ -d out/addons ]; then rm -r out/addons; fi
  ADDON_JAVA=$(find addons -name '*.java' -type f)
  if [ -n "$ADDON_JAVA" ]; then javac -d out -cp out $ADDON_JAVA; fi
  (cd addons && find . -type f | while IFS= read -r f; do
    mkdir -p "../out/addons/$(dirname "$f")"; cp "$f" "../out/addons/$f";
  done)
fi
javac -d out -cp out host/*.java
java -cp out jodoo.host.WasmBuild
java -cp out jodoo.host.EsmBuild
javac -d out-test -cp out $(find test -name '*.java')
java -cp out:out-test jodoo.core.test.TestRunner "$@"
./run-js-tests.sh
