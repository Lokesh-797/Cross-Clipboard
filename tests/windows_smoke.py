"""Runs the Windows-only calls on a real Windows (CI). A runner has no speakers or laptop screen, so a call may
fail with an OSError; a wrong argument or a crash of the process is a bug and fails the run."""
import ctypes
import os
import sys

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
print("windows smoke ok")
