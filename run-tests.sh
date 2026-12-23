#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
javac -d out src/jodoo/core/*.java
javac -d out-test -cp out $(find test -name '*.java')
java -cp out:out-test jodoo.core.test.TestRunner "$@"
