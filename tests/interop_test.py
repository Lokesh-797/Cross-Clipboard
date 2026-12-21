import os, queue, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

# both sides use one port in real use; on a single machine they need different numbers,
# so Python sends to Java by address and receives Java's replies by TCP.
pin, port = sys.argv[1], int(sys.argv[2])
time.sleep(0.5)
assert crossclip.join("000000" if pin != "000000" else "111111", "py-device", "PC", ["127.0.0.1"], port + 10, 1.5) is None, "wrong PIN must not pair"
joined = crossclip.join(pin, "py-device", "PC", ["127.0.0.1"], port + 10, 10)
assert joined and len(joined[0]) == 32 and joined[1] == "Java phone", joined
assert len(joined) == 5 and joined[4] is True, ("pairing fell back to the legacy PIN protocol", joined)
print("PAIRING OK")
got = queue.Queue()
got_events = queue.Queue()
received, done = {}, {}


class Sink:
    def __init__(self, buf): self.buf = buf
    def write(self, b): self.buf += b
    def close(self): pass

core = crossclip.SyncCore(joined[0], "py-device", "PC", port=port + 1, hosts=[],
                          on_clip=lambda n, t: got.put((n, "text", t)), on_image=lambda n, m, d: got.put((n, "image", d)),
                          on_status=lambda s: print("py status:", s),
                          on_file_open=lambda f, n, size: (received.__setitem__(n, bytearray()) or Sink(received[n])),
                          on_file_done=lambda f, n, size, ok, sink: done.__setitem__(n, ok),
                          on_queue=lambda f, items: got_events.put(("queue", f, list(items))),
                          on_cancel=lambda f, n: got_events.put(("cancel", f, n)))
core.start()
core.peers["java"] = ("Java phone", "127.0.0.1", port, time.time())
wrong = crossclip.SyncCore(os.urandom(32), "x", "x", port=port + 2)
wrong.running, wrong.peers = True, dict(core.peers)
wrong.send("must be ignored")
time.sleep(1)
core.send("from python: हैलो")
core.send_image("image/png", bytes(300000))
items = [got.get(timeout=10), got.get(timeout=10)]
text_msg = next((x for x in items if x[1] == "text"), None)
img_msg = next((x for x in items if x[1] == "image"), None)
assert text_msg and text_msg[0] == "Java phone" and text_msg[2] == "reply: नमस्ते 👋\nline two", items
assert img_msg and len(img_msg[2]) == 200000 and any(img_msg[2]), items
data = bytes((i * 31 + 7) & 255 for i in range(3_300_000))
import io
assert core.send_file("127.0.0.1", "incoming.bin", len(data), io.BytesIO(data)), "python sends file"
for _ in range(100):
    if "from-java.bin" in done:
        break
    time.sleep(0.1)
assert done.get("from-java.bin") is True and len(received["from-java.bin"]) == 5_500_000, done
core.send_queue("127.0.0.1", [("queued.bin", 1234)])
core.send_cancel("127.0.0.1", "queued.bin")
core.send_cancel("127.0.0.1", None)
evs = [got_events.get(timeout=10) for _ in range(3)]
assert ("queue", "Java phone", [("jqueued.bin", 5678)]) in evs, evs
assert ("cancel", "Java phone", "jqueued.bin") in evs, evs
assert ("cancel", "Java phone", None) in evs, evs
core.stop()
print("PYTHON OK")
