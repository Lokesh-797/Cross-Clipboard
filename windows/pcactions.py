"""Windows things the remote control does that have no key: volume, brightness, ASUS laptop switches, MyASUS."""
import base64
import ctypes
import os
import struct
import subprocess
import sys
import threading
import time
import uuid

NO_WINDOW = 0x08000000
_audio_lock = threading.Lock()


def _guid(text):
    ole32 = ctypes.windll.ole32
    ole32.CLSIDFromString.argtypes = [ctypes.c_wchar_p, ctypes.c_void_p]
    ole32.CLSIDFromString.restype = ctypes.c_long
    guid = (ctypes.c_byte * 16)()
    hr = ole32.CLSIDFromString(text, ctypes.byref(guid))
    if hr < 0:
        raise OSError(f"CLSIDFromString failed {hr & 0xFFFFFFFF:08X}")
    return guid


def _call(obj, index, types, *args):
    """Calls method number [index] of a COM object."""
    table = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
    fn = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *types)(table[index])
    result = fn(obj, *args)
    if result < 0:
        raise OSError(f"COM error {result & 0xFFFFFFFF:08X}")


def _endpoint(role=0):
    """IAudioEndpointVolume of the default speakers; role 0=eConsole, 1=eMultimedia."""
    ole32 = ctypes.windll.ole32
    ole32.CoInitializeEx.argtypes = [ctypes.c_void_p, ctypes.c_uint32]
    ole32.CoInitializeEx.restype = ctypes.c_long
    ole32.CoCreateInstance.argtypes = [
        ctypes.c_void_p, ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)
    ]
    ole32.CoCreateInstance.restype = ctypes.c_long
    hr = ole32.CoInitializeEx(None, 0)  # COINIT_APARTMENTTHREADED
    need_uninit = hr in (0, 1)  # S_OK or S_FALSE
    if hr < 0 and (hr & 0xFFFFFFFF) != 0x80010106:  # RPC_E_CHANGED_MODE is fine to reuse
        raise OSError(f"CoInitializeEx failed {hr & 0xFFFFFFFF:08X}")
    out = ctypes.POINTER(ctypes.c_void_p)
    enumerator, device, volume = ctypes.c_void_p(), ctypes.c_void_p(), ctypes.c_void_p()
    try:
        result = ole32.CoCreateInstance(
            ctypes.byref(_guid("{BCDE0395-E52F-467C-8E3D-C4579291692E}")), None, 23,
            ctypes.byref(_guid("{A95664D2-9614-4F35-A746-DE8DB63617E6}")), ctypes.byref(enumerator))
        if result < 0:
            raise OSError(f"no audio service ({result & 0xFFFFFFFF:08X})")
        try:
            _call(enumerator, 4, (ctypes.c_int, ctypes.c_int, out), 0, role, ctypes.byref(device))  # eRender
            try:
                _call(device, 3, (ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p, out),
                      ctypes.byref(_guid("{5CDF2C82-841E-4546-9722-0CF74078229A}")), 23, None, ctypes.byref(volume))
            finally:
                _call(device, 2, ())
        finally:
            _call(enumerator, 2, ())
        return volume, need_uninit
    except Exception:
        if need_uninit:
            ole32.CoUninitialize()
        raise


_audio_role = [0]


def set_volume(percent):
    percent = max(0, min(100, int(percent)))
    last_err = None
    with _audio_lock:
        roles = (_audio_role[0], 1 - _audio_role[0])
        for role in roles:
            try:
                endpoint, need_uninit = _endpoint(role)
                try:
                    _call(endpoint, 7, (ctypes.c_float, ctypes.c_void_p), ctypes.c_float(percent / 100.0), None)
                    if percent > 0:  # moving the slider unmutes, like the Windows slider
                        _call(endpoint, 14, (ctypes.c_int, ctypes.c_void_p), 0, None)
                    _audio_role[0] = role
                    return
                finally:
                    _call(endpoint, 2, ())
                    if need_uninit:
                        ctypes.windll.ole32.CoUninitialize()
            except Exception as e:
                last_err = e
    if last_err is not None:
        raise last_err


_volume_pending = [None]  # the slider value still being applied
_volume_event = threading.Event()
_volume_worker = [None]
_volume_report = [lambda problem: None]


def _tap_volume_key(up):
    vk = 0xAF if up else 0xAE
    ctypes.windll.user32.keybd_event(vk, 0, 1, 0)
    ctypes.windll.user32.keybd_event(vk, 0, 3, 0)


def show_volume(percent):
    """Sets the volume so that Windows shows its own flyout: 2% short of it, then one volume key press.

    Setting the level through Core Audio shows nothing; only the keys do. The exact value is written again
    afterwards, in case the key's step was not exactly 2%.
    """
    up = percent >= 2
    set_volume(percent - 2 if up else percent + 2)
    _tap_volume_key(up)
    time.sleep(0.03)  # the key is handled asynchronously
    set_volume(percent)


def request_volume(percent, report=lambda problem: None):
    """Returns at once; a worker applies the latest slider value, skipping the ones it was too slow for."""
    _volume_report[0] = report
    _volume_pending[0] = max(0, min(100, int(percent)))
    _volume_event.set()
    if _volume_worker[0] is None or not _volume_worker[0].is_alive():
        _volume_worker[0] = threading.Thread(target=_volume_loop, daemon=True)
        _volume_worker[0].start()


def _volume_loop():
    while True:
        _volume_event.wait()
        _volume_event.clear()
        while _volume_pending[0] is not None:
            target = _volume_pending[0]
            try:
                show_volume(target)
            except Exception as e:
                _volume_report[0](f"Volume could not be changed: {e}")
            if _volume_pending[0] == target:
                _volume_pending[0] = None


def get_volume():
    pending = _volume_pending[0]
    if pending is not None:  # half way through a change the real level is not the one to report
        return pending
    last_err = None
    with _audio_lock:
        roles = (_audio_role[0], 1 - _audio_role[0])
        for role in roles:
            try:
                endpoint, need_uninit = _endpoint(role)
                try:
                    level = ctypes.c_float()
                    _call(endpoint, 9, (ctypes.POINTER(ctypes.c_float),), ctypes.byref(level))
                    _audio_role[0] = role
                    return int(round(level.value * 100))
                finally:
                    _call(endpoint, 2, ())
                    if need_uninit:
                        ctypes.windll.ole32.CoUninitialize()
            except Exception as e:
                last_err = e
    if last_err is not None:
        raise last_err
    return 0


def caps_lock():
    """True when the PC's Caps Lock is currently toggled ON."""
    if os.name != "nt":
        return False
    return bool(ctypes.windll.user32.GetKeyState(0x14) & 1)


def touchpad_enabled():
    """Returns True/False for Windows Precision Touchpad state, or None if unavailable."""
    if os.name != "nt":
        return None
    try:
        import winreg
        path = r"Software\Microsoft\Windows\CurrentVersion\PrecisionTouchPad\Status"
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, path, 0, winreg.KEY_READ) as key:
            val, _ = winreg.QueryValueEx(key, "Enabled")
            return bool(val)
    except Exception:
        return None


_ps_lock = threading.Lock()
_ps_proc = None


def _start_ps():
    global _ps_proc
    _ps_proc = subprocess.Popen(
        ["powershell", "-NoProfile", "-NonInteractive", "-NoLogo", "-Command", "-"],
        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
        text=True, bufsize=1, creationflags=NO_WINDOW
    )
    return _ps_proc


def _ps_eval(script, marker="__CROSS_END__"):
    """Runs a command in a persistent PowerShell process so repeated calls take ~30ms instead of ~1s."""
    global _ps_proc
    with _ps_lock:
        for attempt in range(2):
            try:
                proc = _ps_proc
                if proc is None or proc.poll() is not None:
                    proc = _start_ps()
                proc.stdin.write(script + f"\nWrite-Output '{marker}'\n")
                proc.stdin.flush()
                lines = []
                while True:
                    line = proc.stdout.readline()
                    if not line:
                        raise OSError("PowerShell closed")
                    line = line.strip()
                    if line == marker:
                        return "\n".join(lines)
                    lines.append(line)
            except Exception:
                try:
                    if _ps_proc is not None:
                        _ps_proc.kill()
                except Exception:
                    pass
                _ps_proc = None
                if attempt == 1:
                    raise


_brightness_cache = [None]
_brightness_target = [None]
_brightness_last_at = [0.0]
_brightness_lock = threading.Lock()
_brightness_event = threading.Event()
_brightness_worker = [None]
_brightness_cb = [lambda problem: None]
_warmed = [False]


def warm_up():
    """Pre-warms PowerShell and loads CIM/WMI brightness modules so even the first tap is instant."""
    if os.name != "nt" or _warmed[0]:
        return
    _warmed[0] = True

    def run():
        try:
            out = _ps_eval(
                "$global:_bm = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods -ErrorAction Stop | Select-Object -First 1; "
                "$b = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness -ErrorAction Stop | Select-Object -First 1; "
                "if($b){ Write-Output $b.CurrentBrightness }"
            )
            for token in out.splitlines():
                token = token.strip()
                if token.isdigit():
                    val = max(0, min(100, int(token)))
                    with _brightness_lock:
                        _brightness_cache[0] = val
                        if _brightness_target[0] is None:
                            _brightness_target[0] = val
        except Exception:
            pass

    threading.Thread(target=run, daemon=True).start()


_SUB_VIDEO = uuid.UUID("7516b95f-f776-4464-8c53-06167f40cc99").bytes_le
_VIDEO_BRIGHTNESS = uuid.UUID("aded5e82-b909-4619-9949-f5d71dac0bcb").bytes_le


def _power_plan_brightness(values):
    """Writes the brightness into the active power plan and applies it, without PowerShell."""
    powrprof, kernel32 = ctypes.windll.powrprof, ctypes.windll.kernel32
    powrprof.PowerGetActiveScheme.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_void_p)]
    powrprof.PowerSetActiveScheme.argtypes = [ctypes.c_void_p, ctypes.c_void_p]
    kernel32.LocalFree.argtypes = [ctypes.c_void_p]
    power = (ctypes.c_byte * 12)()  # SYSTEM_POWER_STATUS; the first byte is 0 on battery
    kernel32.GetSystemPowerStatus(power)
    write = powrprof.PowerWriteDCValueIndex if power[0] == 0 else powrprof.PowerWriteACValueIndex
    write.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p, ctypes.c_uint32]
    scheme = ctypes.c_void_p()
    if powrprof.PowerGetActiveScheme(None, ctypes.byref(scheme)) != 0:
        raise OSError("no power plan")
    try:
        for index, value in enumerate(values):
            if index:
                time.sleep(0.06)
            if (write(None, scheme, _SUB_VIDEO, _VIDEO_BRIGHTNESS, value) != 0
                    or powrprof.PowerSetActiveScheme(None, scheme) != 0):
                raise OSError("power plan refused")
    finally:
        kernel32.LocalFree(scheme)


def _create_flyout(kind):
    """Asks the Windows shell to build its flyout window, which does not exist until first used."""
    ole32 = ctypes.windll.ole32
    ole32.CoInitializeEx(None, 0)
    out = ctypes.POINTER(ctypes.c_void_p)
    shell, services, flyout = ctypes.c_void_p(), ctypes.c_void_p(), ctypes.c_void_p()
    unknown = _guid("{00000000-0000-0000-C000-000000000046}")
    if ole32.CoCreateInstance(ctypes.byref(_guid("{C2F03A33-21F5-47FA-B4BB-156362A2F239}")), None, 4,
                              ctypes.byref(unknown), ctypes.byref(shell)) < 0:
        raise OSError("no shell")
    try:
        _call(shell, 0, (ctypes.c_void_p, out),  # QueryInterface for IServiceProvider
              ctypes.byref(_guid("{6D5140C1-7436-11CE-8034-00AA006009FA}")), ctypes.byref(services))
        try:
            presenter = _guid("{41F9D2FB-7834-4AB6-8B1B-73E74064B465}")
            _call(services, 3, (ctypes.c_void_p, ctypes.c_void_p, out),  # QueryService
                  ctypes.byref(presenter), ctypes.byref(presenter), ctypes.byref(flyout))
            try:
                _call(flyout, 3, (ctypes.c_int, ctypes.c_uint32), kind, 0)
            finally:
                _call(flyout, 2, ())
        finally:
            _call(services, 2, ())
    finally:
        _call(shell, 2, ())


def show_native_brightness_flyout():
    """Asks Windows for its own brightness flyout. Returns False when it is certain that none appeared.

    Undocumented: the shell hook message of github.com/qwerty12's BrightnessSetter, with the values reported
    for Windows 11 on newer builds.
    """
    if os.name != "nt":
        return False
    try:
        user32 = ctypes.windll.user32
        user32.FindWindowW.restype = ctypes.c_void_p
        user32.PostMessageW.argtypes = [ctypes.c_void_p, ctypes.c_uint, ctypes.c_size_t, ctypes.c_ssize_t]
        user32.IsWindowVisible.argtypes = [ctypes.c_void_p]
        windows11 = sys.getwindowsversion().build >= 22000
        window = user32.FindWindowW("NativeHWNDHost", "")
        if not window:
            _create_flyout(3 if windows11 else 0)
            window = user32.FindWindowW("NativeHWNDHost", "")
        if not window:
            return False
        user32.PostMessageW(window, user32.RegisterWindowMessageW("SHELLHOOK"), 0x38 if windows11 else 0x37, 0)
        time.sleep(0.1)
        return bool(user32.IsWindowVisible(window))
    except Exception:
        return False


def _apply_brightness_value(new_val, old_val=None):
    """Writes the brightness in two steps: first 1% short of [new_val], coming from [old_val], then exactly it.

    Some laptop drivers accept the first write after a change of direction but leave the screen as it was, so
    that the next press moves two steps at once. The second write is the one that reaches the screen then.
    """
    new_val = max(0, min(100, int(new_val)))
    values = [new_val]
    if old_val is not None and old_val != new_val:
        values.insert(0, new_val - 1 if new_val > old_val else new_val + 1)
    try:  # quick way first; WMI below when it did not take
        _power_plan_brightness(values)
        time.sleep(0.05)
        if _read_brightness_sync() == new_val:
            return new_val
    except Exception:
        pass
    write = ("Invoke-CimMethod -InputObject $global:_bm -MethodName WmiSetBrightness "
             "-Arguments @{{Timeout=[uint32]0;Brightness=[byte]{0}}} -ErrorAction Stop | Out-Null")
    writes = "; Start-Sleep -Milliseconds 60; ".join(write.format(value) for value in values)
    find = ("$global:_bm = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods "
            "-ErrorAction Stop | Select-Object -First 1")
    script = (
        f"$ok=$false; "
        f"try {{ if(-not $global:_bm){{ {find} }}; {writes}; $ok=$true }} "
        f"catch {{ {find}; {writes}; $ok=$true }}; "
        f"if($ok){{ Write-Output {new_val} }}"
    )
    out = _ps_eval(script)
    level = None
    for token in out.splitlines():
        token = token.strip()
        if token.isdigit():
            level = max(0, min(100, int(token)))
    if level is None:
        raise OSError("Brightness unavailable")
    return level


def _read_brightness_sync():
    out = _ps_eval(
        "$b = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness -ErrorAction Stop | Select-Object -First 1; "
        "if($b){ Write-Output $b.CurrentBrightness }"
    )
    for token in out.splitlines():
        token = token.strip()
        if token.isdigit():
            return max(0, min(100, int(token)))
    raise OSError("Brightness unavailable")


def _ensure_brightness_worker():
    if _brightness_worker[0] is not None and _brightness_worker[0].is_alive():
        return

    def worker():
        while True:
            _brightness_event.wait()
            _brightness_event.clear()
            shown = False
            while True:
                with _brightness_lock:
                    target = _brightness_target[0]
                    applied = _brightness_cache[0]
                if target is None or target == applied:
                    if not shown:  # pressed at the end of the range
                        show_native_brightness_flyout()
                    break
                try:
                    level = _apply_brightness_value(target, applied)
                    with _brightness_lock:
                        _brightness_cache[0] = level
                    show_native_brightness_flyout()
                    shown = True
                except Exception:
                    with _brightness_lock:
                        # Reset target to last confirmed level so UI/reality stay in sync
                        _brightness_target[0] = _brightness_cache[0]
                    try:
                        _brightness_cb[0]("Brightness cannot be changed on this screen")
                    except Exception:
                        pass
                    break

    t = threading.Thread(target=worker, daemon=True)
    _brightness_worker[0] = t
    t.start()


def request_brightness(step, report=lambda problem: None):
    """Updates the target; one background worker applies the latest one and shows Windows' flyout."""
    import time
    _brightness_cb[0] = report
    now = time.monotonic()
    with _brightness_lock:
        # Only trust cached target during active tapping; if idle >3s, re-read true screen brightness first
        if _brightness_target[0] is not None and (now - _brightness_last_at[0]) <= 3.0:
            new_val = max(0, min(100, int(_brightness_target[0]) + int(step)))
            _brightness_target[0] = new_val
            _brightness_last_at[0] = now
            _ensure_brightness_worker()
            _brightness_event.set()
            return
    # Cold start or idle >3s: read real current brightness, then apply step and show OSD immediately
    def cold():
        try:
            cur = _read_brightness_sync()
            with _brightness_lock:
                _brightness_cache[0] = cur
                base = _brightness_target[0] if (time.monotonic() - _brightness_last_at[0]) <= 3.0 and _brightness_target[0] is not None else cur
                new_val = max(0, min(100, int(base) + int(step)))
                _brightness_target[0] = new_val
                _brightness_last_at[0] = time.monotonic()
            _ensure_brightness_worker()
            _brightness_event.set()
        except Exception:
            report("Brightness cannot be changed on this screen")

    threading.Thread(target=cold, daemon=True).start()


def _powershell(script):
    done = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", script],
                          stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=30, creationflags=NO_WINDOW)
    if done.returncode != 0:
        raise OSError("PowerShell failed")
    return done.stdout.strip()


def brightness(step):
    with _brightness_lock:
        base = _brightness_target[0] if _brightness_target[0] is not None else _brightness_cache[0]
    if base is None:
        base = _read_brightness_sync()
    new_val = max(0, min(100, int(base) + int(step)))
    with _brightness_lock:
        _brightness_target[0] = new_val
    level = _apply_brightness_value(new_val, base)
    with _brightness_lock:
        _brightness_cache[0] = level


def project():
    subprocess.Popen(["DisplaySwitch.exe"], creationflags=NO_WINDOW)


MYASUS_PACKAGE = "B9ECED6F.ASUSPCAssistant"


def _myasus_output():
    return _ps_eval(
        f"$p=Get-AppxPackage {MYASUS_PACKAGE} | Select-Object -First 1; "
        "if($p){$id=@((Get-AppxPackageManifest $p).Package.Applications.Application.Id)[0]; "
        "Start-Process explorer.exe ('shell:AppsFolder\\' + $p.PackageFamilyName + '!' + $id); "
        "Write-Output 'ok'} else {Write-Output 'none'}")


def myasus():
    if "ok" not in _myasus_output().split():
        raise OSError("MyASUS is not installed")


# One line: the persistent PowerShell reads its commands line by line.
_FOCUS_SEARCH = "; ".join([
    "Add-Type -AssemblyName UIAutomationClient,UIAutomationTypes",
    "if(-not ('CrossWin' -as [type])){Add-Type -TypeDefinition 'using System;using System.Runtime.InteropServices;"
    "public static class CrossWin{[DllImport(\"user32.dll\")]public static extern IntPtr GetForegroundWindow();"
    "[DllImport(\"user32.dll\")]public static extern uint GetWindowThreadProcessId(IntPtr h,out uint p);}'}",
    "$h=[CrossWin]::GetForegroundWindow()",
    "$owner=[uint32]0",
    "[void][CrossWin]::GetWindowThreadProcessId($h,[ref]$owner)",
    "$A=[System.Windows.Automation.AutomationElement]",
    "$T=[System.Windows.Automation.ControlType]",
    "$cond=New-Object System.Windows.Automation.OrCondition("
    "(New-Object System.Windows.Automation.PropertyCondition($A::ControlTypeProperty,$T::Edit)),"
    "(New-Object System.Windows.Automation.PropertyCondition($A::ControlTypeProperty,$T::ComboBox)))",
    # a chat's message box first, then a search box, then a browser's address bar
    "$find={$best=$null;$score=0;try{foreach($e in $A::FromHandle($h).FindAll("
    "[System.Windows.Automation.TreeScope]::Descendants,$cond)){$c=$e.Current;"
    "if($c.IsOffscreen -or -not $c.IsEnabled -or -not $c.IsKeyboardFocusable -or $c.IsPassword){continue};"
    "$n=$c.Name+' '+$c.AutomationId;$s=0;"
    "if($n -match 'address and search|address bar|urlbar'){$s=1}elseif($n -match 'search|find'){$s=2}"
    "elseif($n -match 'message|chat|reply|prompt|ask |compose|type a|write'){$s=3};"
    "if($s -gt $score){$best=$e;$score=$s}}}catch{};@($best,$score)}",
    "$r=& $find",
    # Chromium and Electron apps only build their tree once somebody has asked for it
    "if($r[1] -lt 2){Start-Sleep -Milliseconds 400;$r=& $find}",
    "$done=$false",
    "if($r[0]){try{$r[0].SetFocus();$done=$true}catch{}}",
    "if($done){Write-Output 'focused'}else{Write-Output ('key '+(Get-Process -Id $owner).ProcessName)}"])

BROWSERS = ("chrome", "msedge", "firefox", "brave", "opera", "vivaldi")


def _press(*keys):
    for vk in keys:
        ctypes.windll.user32.keybd_event(vk, 0, 0, 0)
    for vk in reversed(keys):
        ctypes.windll.user32.keybd_event(vk, 0, 2, 0)


def _cursor_to_end():
    """Ctrl+End: a box that already holds text takes the cursor after it, not before it."""
    user32 = ctypes.windll.user32
    user32.keybd_event(0x11, 0, 0, 0)
    user32.keybd_event(0x23, 0, 1, 0)  # End is an extended key
    user32.keybd_event(0x23, 0, 3, 0)
    user32.keybd_event(0x11, 0, 2, 0)


_apps_cache = []  # [{"n": name, "i": app_id}]
_apps_lock = threading.Lock()


def _cache_apps_json(raw_json):
    try:
        import json
        data = json.loads(raw_json)
        if isinstance(data, list):
            with _apps_lock:
                _apps_cache[:] = [item for item in data if isinstance(item, dict) and item.get("i")]
    except Exception:
        pass


def _lookup_cached_app(target):
    wanted = target.lower()
    with _apps_lock:
        apps = [(str(a.get("n", "")).lower(), str(a["i"])) for a in _apps_cache]
    for test in (lambda n, i: i.lower() == wanted or n == wanted,
                 lambda n, i: i.lower().startswith(wanted + "_"),  # a package name
                 lambda n, i: wanted in n):
        for name, app_id in apps:
            if test(name, app_id):
                return app_id
    return None


_LIST_APPS = (
    "$a=@(Get-StartApps | Sort-Object Name | ForEach-Object {@{n=$_.Name;i=$_.AppID}}); "
    "[Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -Compress -InputObject $a)))")


def installed_apps():
    """The apps of the Start menu as JSON [{"n": name, "i": app id}], for the phone's "Custom app" list.
    Read by a PowerShell of its own: it takes seconds, and the shared one must stay free for the keys."""
    if os.name != "nt":
        return "[]"
    try:
        answer = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", _LIST_APPS],
                                capture_output=True, text=True, timeout=60, creationflags=NO_WINDOW).stdout.strip()
        decoded = base64.b64decode(answer).decode("utf-8") or "[]"
    except (ValueError, subprocess.SubprocessError):
        return "[]"
    _cache_apps_json(decoded)
    return decoded


def warm_apps():
    """Reads the app list ahead of the first "Custom app" press, so that one opens at once too."""
    if os.name == "nt":
        threading.Thread(target=installed_apps, daemon=True).start()


def _launch_app_id(app_id):
    """Asks the running shell directly; starting another explorer.exe for this takes a second or more."""
    try:
        # an unused key: Windows lets the program that sent the last input bring its app to the front
        _press(0xE8)
        os.startfile("shell:AppsFolder\\" + app_id)
    except OSError:
        subprocess.Popen(["explorer.exe", "shell:AppsFolder\\" + app_id], creationflags=NO_WINDOW)


# One line, like every script here. $t arrives as base64, so no name can break out of the script.
_OPEN_APP = "; ".join([
    "$app=Get-StartApps | Where-Object {$_.AppID -eq $t -or $_.Name -eq $t} | Select-Object -First 1",
    # a package name such as Microsoft.WindowsCalculator
    "if(-not $app){$p=Get-AppxPackage -Name $t | Select-Object -First 1;"
    "if($p){$id=@((Get-AppxPackageManifest $p).Package.Applications.Application)[0].Id;"
    "$app=@{AppID=($p.PackageFamilyName+'!'+$id)}}}",
    "$done=$false",
    # a program name, a path or a link; then a part of an app's name
    "if(-not $app){try{Start-Process -FilePath $t -ErrorAction Stop;$done=$true}catch{"
    "$app=Get-StartApps | Where-Object {$_.Name.ToLower().Contains($t.ToLower())} | Select-Object -First 1}}",
    "if($app){Start-Process explorer.exe -ArgumentList ('\"shell:AppsFolder\\'+$app.AppID+'\"');$done=$true}",
    "if($done){Write-Output 'ok'}else{Write-Output 'none'}"])


def open_app(target):
    """Opens PC software by app id, name, package name, program name or path. False when there is none."""
    target = target.strip()
    if not target:
        return False
    if os.path.exists(target):
        os.startfile(target)
        return True
    if os.name == "nt":
        # an id with "!" (Store apps) or a known-folder "{GUID}\\…" id needs no looking up at all
        app_id = target if "!" in target or target.startswith("{") else _lookup_cached_app(target)
        if app_id:
            _launch_app_id(app_id)
            return True
    packed = base64.b64encode(target.encode("utf-8")).decode("ascii")
    script = f"$t=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String('{packed}')); " + _OPEN_APP
    return _ps_eval(script).strip().endswith("ok")


def focus_search():
    """Puts the cursor in the chat or search box of the app in front; else presses its search shortcut."""
    answer = _ps_eval(_FOCUS_SEARCH).strip()
    if answer == "focused":
        time.sleep(0.08)  # the focus arrives a moment later
        _cursor_to_end()
    else:
        browser = answer[4:].lower() in BROWSERS
        _press(0x11, ord("L") if browser else ord("F"))
    return answer


class _Asus:
    """The ASUS system control driver (ATKACPI), present on ASUS laptops."""
    DSTS, DEVS = 0x53545344, 0x53564544
    KEYBOARD_LIGHT = 0x00050021

    def __enter__(self):
        self.kernel32 = ctypes.windll.kernel32
        self.kernel32.CreateFileW.restype = ctypes.c_void_p
        self.handle = self.kernel32.CreateFileW("\\\\.\\ATKACPI", 0xC0000000, 3, None, 3, 0x80, None)
        if self.handle in (None, ctypes.c_void_p(-1).value):
            raise OSError("no ASUS driver")
        return self

    def __exit__(self, *_):
        self.kernel32.CloseHandle(ctypes.c_void_p(self.handle))

    def _call(self, method, device, value=0):
        request = struct.pack("<IIII", method, 8, device, value)
        reply, size = ctypes.create_string_buffer(16), ctypes.c_uint32()
        if not self.kernel32.DeviceIoControl(ctypes.c_void_p(self.handle), 0x0022240C, request, len(request),
                                             reply, 16, ctypes.byref(size), None):
            raise OSError("ASUS driver refused")
        return struct.unpack("<I", reply.raw[:4])[0]

    def state(self, device):
        """The value of a switch, or None when this laptop does not have it."""
        value = self._call(self.DSTS, device)
        return value & 0xFFFF if value & 0x10000 else None

    def set(self, device, value):
        self._call(self.DEVS, device, value)


def keyboard_light():
    """One step brighter; after the brightest it goes off."""
    with _Asus() as asus:
        level = asus.state(asus.KEYBOARD_LIGHT)
        if level is None:
            raise OSError("no keyboard light control")
        nxt = ((level & 0x7F) + 1) % 4
        asus.set(asus.KEYBOARD_LIGHT, 0x80 | nxt)
        return ("Keyboard Light", "Off" if nxt == 0 else f"{nxt}/3", int(round(nxt * 100 / 3)))


def camera():
    """Toggles Windows' built-in software-level camera privacy switch (no driver or admin needed)."""
    import winreg
    path = r"SOFTWARE\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\webcam"
    with winreg.CreateKeyEx(winreg.HKEY_CURRENT_USER, path, 0, winreg.KEY_READ | winreg.KEY_WRITE) as key:
        try:
            current, _ = winreg.QueryValueEx(key, "Value")
        except FileNotFoundError:
            current = "Allow"
        enable = str(current).lower() == "deny"
        winreg.SetValueEx(key, "Value", 0, winreg.REG_SZ, "Allow" if enable else "Deny")
    return ("Camera", "On" if enable else "Off", None)


FN_ACTIONS = {"brightness-": (lambda: brightness(-10), "Brightness cannot be changed on this screen"),
              "brightness+": (lambda: brightness(10), "Brightness cannot be changed on this screen"),
              "kblight": (keyboard_light, "Keyboard light control is not available on this PC"),
              "project": (project, "Project menu could not be opened"),
              "camera": (camera, "Camera switch is not available on this PC"),
              "myasus": (myasus, "MyASUS is not installed on this PC"),
              "search": (focus_search, "No search box could be opened")}
