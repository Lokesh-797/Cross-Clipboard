"""Windows things the remote control does that have no key: volume, brightness, ASUS laptop switches, MyASUS."""
import ctypes
import struct
import subprocess

NO_WINDOW = 0x08000000


def _guid(text):
    guid = (ctypes.c_byte * 16)()
    ctypes.windll.ole32.CLSIDFromString(text, ctypes.byref(guid))
    return guid


def _call(obj, index, types, *args):
    """Calls method number [index] of a COM object."""
    table = ctypes.cast(obj, ctypes.POINTER(ctypes.POINTER(ctypes.c_void_p))).contents
    result = ctypes.WINFUNCTYPE(ctypes.c_long, ctypes.c_void_p, *types)(table[index])(obj, *args)
    if result < 0:
        raise OSError(f"COM error {result & 0xFFFFFFFF:08X}")


def _endpoint():
    """IAudioEndpointVolume of the default speakers; the caller releases it."""
    ole32 = ctypes.windll.ole32
    ole32.CoInitialize(None)
    out = ctypes.POINTER(ctypes.c_void_p)
    enumerator, device, volume = ctypes.c_void_p(), ctypes.c_void_p(), ctypes.c_void_p()
    result = ole32.CoCreateInstance(
        ctypes.byref(_guid("{BCDE0395-E52F-467C-8E3D-C4579291692E}")), None, 23,
        ctypes.byref(_guid("{A95664D2-9614-4F35-A746-DE8DB63617E6}")), ctypes.byref(enumerator))
    if result < 0:
        raise OSError("no audio service")
    try:
        _call(enumerator, 4, (ctypes.c_int, ctypes.c_int, out), 0, 1, ctypes.byref(device))  # speakers
        try:
            _call(device, 3, (ctypes.c_void_p, ctypes.c_uint32, ctypes.c_void_p, out),
                  ctypes.byref(_guid("{5CDF2C82-841E-4546-9722-0CF74078229A}")), 23, None, ctypes.byref(volume))
        finally:
            _call(device, 2, ())
    finally:
        _call(enumerator, 2, ())
    return volume


def set_volume(percent):
    endpoint = _endpoint()
    try:
        _call(endpoint, 7, (ctypes.c_float, ctypes.c_void_p), percent / 100, None)
        if percent > 0:  # moving the slider unmutes, like the Windows slider
            _call(endpoint, 14, (ctypes.c_int, ctypes.c_void_p), 0, None)
    finally:
        _call(endpoint, 2, ())


def get_volume():
    endpoint = _endpoint()
    try:
        level = ctypes.c_float()
        _call(endpoint, 9, (ctypes.POINTER(ctypes.c_float),), ctypes.byref(level))
        return int(round(level.value * 100))
    finally:
        _call(endpoint, 2, ())


def _powershell(script):
    done = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", script],
                          stdin=subprocess.DEVNULL, capture_output=True, timeout=30, creationflags=NO_WINDOW)
    if done.returncode != 0:
        raise OSError("PowerShell failed")


def brightness(step):
    _powershell(
        "$ErrorActionPreference='Stop';"
        "$now=(Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness | Select-Object -First 1)"
        ".CurrentBrightness;"
        f"$new=[Math]::Max(0,[Math]::Min(100,[int]$now+({int(step)})));"
        "Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods | "
        "Invoke-CimMethod -MethodName WmiSetBrightness -Arguments @{Timeout=[uint32]1;Brightness=[byte]$new}")


def myasus():
    _powershell("$app=Get-StartApps | Where-Object Name -like '*MyASUS*' | Select-Object -First 1;"
                "if(-not $app){exit 1};Start-Process ('shell:AppsFolder\\' + $app.AppID)")


class _Asus:
    """The ASUS system control driver (ATKACPI), present on ASUS laptops."""
    DSTS, DEVS = 0x53545344, 0x53564544
    KEYBOARD_LIGHT = 0x00050021
    CAMERA = (0x00060078, 0x00060013)  # shutter, or the webcam switch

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
        asus.set(asus.KEYBOARD_LIGHT, 0x80 | ((level & 0x7F) + 1) % 4)


def camera():
    with _Asus() as asus:
        for device in asus.CAMERA:
            value = asus.state(device)
            if value is not None:
                asus.set(device, 0 if value & 1 else 1)
                return
    raise OSError("no camera switch")


FN_ACTIONS = {"brightness-": (lambda: brightness(-10), "Brightness cannot be changed on this screen"),
              "brightness+": (lambda: brightness(10), "Brightness cannot be changed on this screen"),
              "kblight": (keyboard_light, "Keyboard light control is not available on this PC"),
              "camera": (camera, "Camera switch is not available on this PC"),
              "myasus": (myasus, "MyASUS is not installed on this PC")}
