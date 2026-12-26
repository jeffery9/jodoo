#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
javac -d out $(find src -name '*.java')
java -cp out scripts/BenchParallel.java
