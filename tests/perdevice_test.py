import io, os, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

port, shared = int(sys.argv[1]), bytes.fromhex(sys.argv[2])
received, done = {}, {}


class Sink:
    def __init__(self, buf): self.buf = buf
    def write(self, b): self.buf += b
    def close(self): pass


core = crossclip.SyncCore(os.urandom(32), "py-device", "PC", port=port + 1, hosts=[],
                          on_status=lambda s: print("py status:", s),
                          on_file_open=lambda f, n, size: (received.__setitem__(n, bytearray()) or Sink(received[n])),
                          on_file_done=lambda f, n, size, ok, sink: done.__setitem__(n, ok))
core.set_peer_key("java-device", shared)
core.remember_address("java-device", "127.0.0.1")
core.start()
core.peers["java-device"] = ("Java phone", "127.0.0.1", port, time.time())
core._hello("127.0.0.1")  # Java learns our port from a hello sealed with the peer key
time.sleep(1)
data = bytes((i * 13 + 5) & 255 for i in range(1_500_000))
assert core.send_file("127.0.0.1", "sub/dir/from-py.bin", len(data), io.BytesIO(data)), "python sends with peer key"
for _ in range(250):
    if "sub/dir/from-java.bin" in done:
        break
    time.sleep(0.1)
assert done.get("sub/dir/from-java.bin") is True and len(received["sub/dir/from-java.bin"]) == 2_000_000, (done, list(received))
core.stop()
print("PYTHON PERDEVICE OK")
