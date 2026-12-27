#!/bin/sh
# Protocol and learning tests that run without Android.
set -eu
set -x
cd "$(dirname "$0")/.."
out=$(mktemp -d)
javac -encoding utf-8 -d "$out" app/src/main/java/helium314/keyboard/cross/Spake2.java \
    app/src/main/java/helium314/keyboard/cross/SyncCore.java \
    app/src/main/java/helium314/keyboard/cross/LearnedWords.java tests/InteropTest.java tests/PerDeviceTest.java tests/DiscoveryTest.java tests/JoinTest.java tests/SessionTest.java
timeout 90 java -Dfile.encoding=UTF-8 -cp "$out" InteropTest 246810 48200 & j=$!
trap 'kill "$j" 2>/dev/null || true; rm -rf "$out"' EXIT
sleep 2
python3 -c "import cryptography" 2>/dev/null || timeout 60 pip install -q cryptography
timeout 90 python3 -u tests/interop_test.py 246810 48200
wait "$j"
# per-device keys: different group keys, only the paired peer key is shared
pk=$(python3 -c "import os;print(os.urandom(32).hex())")
timeout 90 java -Dfile.encoding=UTF-8 -cp "$out" PerDeviceTest 48300 "$pk" & j2=$!
trap 'kill "$j" "$j2" 2>/dev/null || true; rm -rf "$out"' EXIT
sleep 2
timeout 90 python3 -u tests/perdevice_test.py 48300 "$pk"
wait "$j2"
# discovery without remembered addresses (what happens right after pairing)
pk=$(python3 -c "import os;print(os.urandom(32).hex())")
timeout 90 java -Dfile.encoding=UTF-8 -cp "$out" DiscoveryTest 48400 "$pk" & j3=$!
trap 'kill "$j" "$j2" "$j3" 2>/dev/null || true; rm -rf "$out"' EXIT
sleep 1
timeout 60 python3 -u tests/discovery_test.py 48400 "$pk"
wait "$j3"
timeout 90 python3 -u tests/pairhost_test.py "$out"
# live session used by remote control and camera share
pk=$(python3 -c "import os;print(os.urandom(32).hex())")
timeout 60 python3 -u tests/session_test.py 48500 "$pk" & j4=$!
sleep 2
timeout 60 java -cp "$out" SessionTest 48500 "$pk"
wait "$j4"
python3 tests/brightness_test.py
python3 tests/volume_test.py
echo "run.sh done"
