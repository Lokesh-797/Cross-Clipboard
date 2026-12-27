"""Runs the Windows-only calls on a real Windows (CI). A runner has no speakers or laptop screen, so a call may
fail with an OSError; a wrong argument or a crash of the process is a bug and fails the run."""
import ctypes
import os
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import pcactions


def attempt(name, call):
    try:
        print(name, "->", call(), flush=True)
    except OSError as e:
        print(name, "not available here:", e, flush=True)


attempt("power plan brightness", lambda: pcactions._power_plan_brightness([49, 50]))
attempt("flyout window", lambda: pcactions._create_flyout(3))
attempt("native brightness flyout", pcactions.show_native_brightness_flyout)
attempt("volume", lambda: pcactions.show_volume(40))
# the PowerShell scripts must at least be valid: each always answers something
answer = pcactions.focus_search()
print("focus search ->", answer, flush=True)
assert answer == "focused" or answer.startswith("key "), answer
answer = pcactions._myasus_output()
print("myasus ->", answer, flush=True)
assert answer in ("ok", "none"), answer
import json
apps = json.loads(pcactions.installed_apps())
print("start apps ->", len(apps), apps[:3], flush=True)
assert isinstance(apps, list) and all(a["n"] and a["i"] for a in apps)
answer = pcactions.open_app("no-such-app-'\"-anywhere")
print("open missing app ->", answer, flush=True)
assert answer is False, answer
answer = pcactions.open_app("whoami")  # a program name, gone again at once
print("open whoami ->", answer, flush=True)
assert answer is True, answer
# once the list is read, an app from it opens without PowerShell
started = time.monotonic()
assert pcactions._lookup_cached_app(apps[0]["n"]) == apps[0]["i"]
assert pcactions.open_app("Notepad") is True
print("cached launch took", round(time.monotonic() - started, 3), "s", flush=True)
print("windows smoke ok")
