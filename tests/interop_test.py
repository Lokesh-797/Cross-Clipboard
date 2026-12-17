import os, queue, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

# both sides use one port in real use; on a single machine they need the same number for discovery,
# so here Python only sends to Java by address and receives Java's reply by TCP.
got, port = queue.Queue(), int(sys.argv[2])
core = crossclip.SyncCore(sys.argv[1], "py-device", "PC", port=port + 1, hosts=[],
                          on_clip=lambda n, t: got.put((n, t)), on_status=lambda s: print("py status:", s))
core.start()
core.peers["java"] = ("Java phone", "127.0.0.1", port, time.time())
wrong = crossclip.SyncCore("WRONG-CODE-0000", "x", "x", port=port + 2)
wrong.running, wrong.peers = True, dict(core.peers)
wrong.send("must be ignored")
time.sleep(1)
core.send("from python: हैलो")
name, text = got.get(timeout=10)
assert name == "Java phone" and text == "reply: नमस्ते 👋\nline two", (name, text)
print("PYTHON OK")
