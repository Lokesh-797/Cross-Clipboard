#!/bin/sh
# Protocol and learning tests that run without Android.
set -eu
set -x
cd "$(dirname "$0")/.."
out=$(mktemp -d)
javac -encoding utf-8 -d "$out" app/src/main/java/helium314/keyboard/cross/Spake2.java \
    app/src/main/java/helium314/keyboard/cross/SyncCore.java \
    app/src/main/java/helium314/keyboard/cross/LearnedWords.java tests/InteropTest.java
timeout 90 java -Dfile.encoding=UTF-8 -cp "$out" InteropTest 246810 48200 & j=$!
trap 'kill "$j" 2>/dev/null || true; rm -rf "$out"' EXIT
sleep 2
python3 -c "import cryptography" 2>/dev/null || timeout 60 pip install -q cryptography
timeout 90 python3 -u tests/interop_test.py 246810 48200
wait "$j"
echo "run.sh done"
