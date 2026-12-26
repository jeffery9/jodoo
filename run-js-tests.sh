#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
ADDON_TEST_JS=""
if [ -f out/jodoo/host/AddonTests.class ]; then
  ADDON_TEST_JS=$(java -cp out jodoo.host.AddonTests js)
fi
if [ -n "$ADDON_TEST_JS" ]; then
  node --test test/js/*.test.js $ADDON_TEST_JS
else
  node --test test/js/*.test.js
fi
