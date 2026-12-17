#!/bin/sh
# Protocol and learning tests that run without Android.
set -e
cd "$(dirname "$0")/.."
out=$(mktemp -d)
javac -encoding utf-8 -d "$out" app/src/main/java/helium314/keyboard/cross/SyncCore.java \
    app/src/main/java/helium314/keyboard/cross/LearnedWords.java tests/InteropTest.java
java -Dfile.encoding=UTF-8 -cp "$out" InteropTest ABCD-EFGH-2345 48200 & j=$!
sleep 2
python3 -c "import cryptography" 2>/dev/null || pip install -q cryptography
python3 tests/interop_test.py abcd-efgh-2345 48200
wait $j
