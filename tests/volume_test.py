"""The slider's steps for getting Windows' own volume flyout, checked without Windows."""
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import pcactions

done = []
pcactions.set_volume = lambda percent: done.append(("set", percent))
pcactions._tap_volume_key = lambda up: done.append(("key", "up" if up else "down"))

pcactions.show_volume(70)
assert done == [("set", 68), ("key", "up"), ("set", 70)], done
done.clear()
pcactions.show_volume(0)
assert done == [("set", 2), ("key", "down"), ("set", 0)], done

done.clear()
for percent in range(10, 41):  # a fast drag
    pcactions.request_volume(percent)
deadline = time.time() + 5
while pcactions._volume_pending[0] is not None and time.time() < deadline:
    time.sleep(0.02)
assert done[-1] == ("set", 40), done[-3:]
assert len(done) < 31 * 3, "old values were not skipped"
print("volume ok")
