import os, subprocess, sys, threading, time
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

# 1) Python host <-> Python joiner, the joiner sends the SAME request to the host twice (several broadcast addresses)
got = []
h = crossclip.PairHost("123456", b"g" * 32, "py-host", "PC", crossclip.PORT, 48530,
                       on_paired=lambda *a: got.append(("legacy", a)), on_paired_key=lambda *a: got.append(("key", a)))
h.start()
r = crossclip._join_spake2("123456", "py-join", "P2", ["127.0.0.1", "127.0.0.1"], 48530, 8)
for _ in range(50):  # the host reports a moment after it sent its answer
    if got:
        break
    time.sleep(0.1)
assert r and r[4] is True and got and got[0][0] == "key" and got[0][1][3] == r[0], ("python SPAKE2 pairing failed or fell back", r, got)
print("PYTHON SPAKE2 PAIRING OK")

# 2) Python host <-> Java joiner
got2 = []
h2 = crossclip.PairHost("654321", b"g" * 32, "py-host", "PC", crossclip.PORT, 48540,
                        on_paired=lambda *a: got2.append(("legacy", a)), on_paired_key=lambda *a: got2.append(("key", a)))
h2.start()
out = subprocess.run(["java", "-cp", sys.argv[1], "JoinTest", "654321", "48540"], capture_output=True, text=True, timeout=60).stdout
time.sleep(0.5)
assert "JAVA JOIN KEY" in out and got2 and got2[0][0] == "key", (out, got2)
assert out.split("JAVA JOIN KEY")[1].strip() == got2[0][1][3].hex(), (out, got2)
print("JAVA JOINS PYTHON HOST OK")
