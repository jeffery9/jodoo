#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
javac -d out $(find src -name '*.java')
cp release.py out/release.py
(cd src && find . -type f ! -name '*.java' | while IFS= read -r f; do
  mkdir -p "../out/$(dirname "$f")"; cp "$f" "../out/$f";
done)
javac -d out -cp out host/*.java
if [ -d addons ]; then
  if [ -d out/addons ]; then rm -r out/addons; fi
  ADDON_JAVA=$(find addons -path '*/tests' -prune -o -name '*.java' -type f -print)
  if [ -n "$ADDON_JAVA" ]; then javac -d out -cp out $ADDON_JAVA; fi
  (cd addons && find . -path '*/tests' -prune -o -type f -print | while IFS= read -r f; do
    mkdir -p "../out/addons/$(dirname "$f")"; cp "$f" "../out/addons/$f";
  done)
fi
if [ -d test/fixtures/addons ]; then
  (cd test/fixtures/addons && find . -type f -print | while IFS= read -r f; do
    mkdir -p "../../../out/addons/$(dirname "$f")"; cp "$f" "../../../out/addons/$f";
  done)
fi
java -cp out jodoo.host.WasmBuild
java -cp out jodoo.host.EsmBuild
javac -d out-test -cp out $(find test -name '*.java')
ADDON_TEST_JAVA=$(java -cp out jodoo.host.AddonTests java)
if [ -n "$ADDON_TEST_JAVA" ]; then javac -d out-test -cp out:out-test $ADDON_TEST_JAVA; fi
java -cp out:out-test jodoo.core.test.TestRunner "$@"
./run-js-tests.sh
