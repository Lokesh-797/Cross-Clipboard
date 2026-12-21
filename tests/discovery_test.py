import os, socket, sys, time
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

port, shared = int(sys.argv[1]), bytes.fromhex(sys.argv[2])
_real = socket.socket
class Loop2(_real):  # the "PC" lives on 127.0.0.2 so it can share the UDP port with the "phone" on 127.0.0.1
    def bind(self, addr):
        if addr[1] == port:
            addr = ("127.0.0.2", port if self.type == socket.SOCK_DGRAM else 0)  # discovery only: TCP on any free port
        return super().bind(addr)
crossclip.socket.socket = Loop2
seen = []
core = crossclip.SyncCore(os.urandom(32), "py-device", "PC", port=port, hosts=["127.0.0.1"],
                          on_peer=lambda i, n, ip: seen.append((i, n, ip)), on_status=lambda s: print("py status:", s))
core.set_peer_key("java-device", shared)
core.start()
for _ in range(400):
    if any(i == "java-device" for i, _, _ in seen) and core.online():
        break
    time.sleep(0.1)
assert any(i == "java-device" for i, _, _ in seen), ("python never saw the java device", seen)
print("PYTHON DISCOVERY OK", seen)
core.stop()
