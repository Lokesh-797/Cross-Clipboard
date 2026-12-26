import os, sys, threading
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import crossclip

port, key = int(sys.argv[1]), bytes.fromhex(sys.argv[2])
done = threading.Event()
result = []


def on_session(device_id, name, ip, kind, channel):
    assert (device_id, kind) == ("java-device", "input"), (device_id, kind)
    channel.command("ok")
    count, frame = 0, 0
    while True:
        record, body = channel.receive()
        count += 1
        if record == crossclip.R_FRAME:
            frame = len(body)
        elif body == b"done":
            break
    channel.command(f"got {count} {frame}")
    result.append(count)
    done.set()


core = crossclip.SyncCore(key, "py-device", "PC", port=port, on_status=lambda s: print("py status:", s))
core.on_session = on_session
core.start()
ok = done.wait(40)
core.stop()
assert ok and result == [52], result
print("PYTHON SESSION OK")
