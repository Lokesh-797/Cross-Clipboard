"""The PowerShell that sets the laptop's brightness, checked without a laptop."""
import os
import re
import sys

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "windows"))
import pcactions

scripts = []


def fake_powershell(script):
    scripts.append(script)
    return script.rsplit("Write-Output ", 1)[1].split()[0]


pcactions._ps_eval = fake_powershell


def written(new, old):
    scripts.clear()
    assert pcactions._apply_brightness_value(new, old) == new
    values = re.findall(r"Brightness=\[byte\](\d+)", scripts[0])
    return [int(value) for value in values[:len(values) // 2]]  # the second half is the retry


assert written(60, 50) == [59, 60], written(60, 50)  # up
assert written(50, 60) == [51, 50], written(50, 60)  # down
assert written(100, 90) == [99, 100]
assert written(0, 10) == [1, 0]
assert written(70, None) == [70]
assert written(70, 70) == [70]
print("brightness ok")
