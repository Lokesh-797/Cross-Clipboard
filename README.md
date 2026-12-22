# Cross-Clipboard

An One UI style Android keyboard (**Cross Keyboard**, a HeliBoard fork) plus a Windows tray app that share your **clipboard, screenshots, files and folders** between Windows and Android and between two Androids, over the same WiFi or hotspot. No cloud, no account.

## Features
### Keyboard
- One UI style dark keyboard, numpad, 2 to 4 symbol screens
- Keyboard editor: key mapping, sizes, key roundness, colours per group or per key, symbol screens
- Typing memory: suggests words you type often, also Hinglish
- Personal dictionary shortcuts show up as suggestions, also shortcuts typed as numbers or symbols
- Clipboard history with Pin / Unpin / Delete (long-press), swipe to delete
- Emoji, Kaomoji and your own snippets (long-press a custom snippet to delete it)

### Sync
- Text, links, clipboard images and screenshots (Win+PrtSc on Windows) are copied to the other device automatically
- Files and folders with a transfer queue, progress, cancel, resume and an "Ask first" option
- Windows: right-click a file or folder, **Send to Phone (Cross Clipboard)** (Windows 11: "Show more options"), or use **Send to > Phone (Cross Clipboard)**
- Three tab UI on Android and Windows: Devices, Transfers, Settings (plus a Diagnostics screen)

### Security
- AES-256-GCM encrypted packets
- Pairing with a 6 digit code (SPAKE2 password-authenticated key exchange); every device pair gets its own key
- Forgetting a device revokes it immediately without re-pairing the others
- Pairing rate limits and connection limits

## Download
**Actions** tab, latest "Build APK" run: `CrossClipboard-apk` and `CrossClipboard-windows` (installer).

## Connect devices
1. Phone: open Cross Keyboard settings, "Clipboard sync", switch sync on; the phone shows a 6 digit code (or QR).
2. Windows: run `CrossClipboard.exe`, enter that code under Connect. The other direction works too: the PC shows its own code and the phone enters it.
3. More devices: repeat with the other device's code. Entering a device's own code is rejected.

Both devices must be on the same WiFi or hotspot. The Windows installer adds firewall rules for all network profiles (Private, Public, Domain) on TCP 47821 and UDP 47821-47822. If a device stays offline, open the Diagnostics screen.

## Tests
`sh tests/run.sh` runs the Java/Python protocol interop tests (encryption, per-device keys, discovery, SPAKE2 pairing, file transfer).

## Credits and license
Based on [HeliBoard](https://github.com/HeliBorg/HeliBoard) (GPL-3.0, see `LICENSE`), modified in 2026.
