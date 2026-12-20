# Changelog

## 2026-12-20

### Fixed (Security, reliability & pairing lifecycle audit — Android & Windows)
- **Pairing lifecycle & last-connected priority**: Pairing mode now runs **only** while the `Clipboard sync` screen is open and visible (stops immediately on close/hide/tab switch, guarded by `pairLock`/`pairingGen` on Android and `stop_pairing()`/`start_minimized` on Windows). Already-paired devices continue auto-connecting in the background with `last_ip` / `PREF_LAST_IP` prioritized first (and preferred as the default target on Android File transfer).
- **Pairing DoS hardening (6-digit PIN kept)**: Ignored stray `<= 28`-byte UDP noise, added a 350 ms per-IP failure cooldown, and switched to a 12-failure/60s sliding-window lock (API 21 compatible loop in [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) and [windows/crossclip.py](windows/crossclip.py)).
- **Key storage at rest**: Wrapped the group key with Android Keystore AES-256-GCM on API 23+ ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt)) and Windows DPAPI ([windows/crossclip.py](windows/crossclip.py)) with transparent migration from legacy plaintext hex.
- **SyncCore & protocol accuracy**: Passed exact sender `fromId`/`fromIp` through `SyncCore.Listener` `default` overloads (preserving compatibility), picked the most recently seen peer in `peerIpByName()` / `peer_ip_by_name()`, matched queued files by `(name, size)` first, raised `seen` replay-cache cap `500` → `5000` (locked in Python), fixed `broadcastTargets()` per-host error isolation, and added `QUEUE`/`CANCEL` checks to [InteropTest.java](tests/InteropTest.java) & [interop_test.py](tests/interop_test.py).
- **Races, crashes & resource safety**:
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Added `syncGen` guard across `restart()`/`attach()`/`stop()`, `savedLock` + tab/newline sanitization, capped clipboard image reads to 12 MB, atomic `.part` temp writes with collision-safe rename on API < 29, `markLastIp()` on successful outgoing sends, and byte-level `formatSize()`.
  - [CrossScreenshots.kt](app/src/main/java/helium314/keyboard/cross/CrossScreenshots.kt): Guarded `RELATIVE_PATH` (`API 29+`) and `QUERY_ARG_LIMIT` Bundle queries (`API 30+`).
  - [CrossEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossEditorActivity.kt): Bounds-checked symbol lookup when resetting cells.
  - [windows/crossclip.py](windows/crossclip.py): Fixed `hosts()` substring bug with `set(manual)`, fixed `OneDrive` empty-env crash & premature `shots["mark"]` update, fixed `GlobalFree`/null-pointer leaks in `WindowsClipboard`, capped clipboard/screenshot images to 12 MB, isolated `Troubleshoot` IP dialog edits via `draft_hosts` until Save, prevented completed retries from being labeled `(cancelled)`, added atomic `.part` temp writes via `FileSink.commit()`, guarded `PairHost.stop()` socket access, silenced off-screen lock toast, sanitized saved device fields, and added byte-level `format_size()`.

### Improved (Android & Windows layout consistency & Clipboard menu polish)
- [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Kept fixed `"Save location"` text inside the compact top-right header pill button.
- [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt): Moved `Troubleshoot / Connect via IP` from the bottom card into the top-right 3-dot menu (opens an IP dialog), fixed clipped `"New code"` text in `Your Pairing Code` (`singleLine`, compact padding, `1.35:1` weights), and prevented `"Online"` pill wrapping in `Saved Devices`.
- [windows/crossclip.py](windows/crossclip.py): Moved `Troubleshoot / Connect via IP` into a new top-right 3-dot menu on `Clipboard sync` (dark modal dialog), shrunk the `Ring` and `%` text, moved `Choose Files` / `Send` / `Cancel all` beneath the progress ring/wave, placed a compact fixed `"Save location"` pill button in the upper-right corner of File transfer, and reduced bottom `NavBar` height (`78` → `54`).

### Improved (Android live append queue & compact File transfer UI)
- [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Added `appendFiles()` and a synchronized `sendQueue` loop in `sendFiles()` so newly picked/shared files during an active send appear live in `Transferring`, are announced to the receiver immediately, and send automatically without waiting or pressing `Send` again (auto-starting a new run if the previous one just finished).
- [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Wired `handleChosenUris()` to append live while sending and skip duplicate queued/active files; moved `Choose Files`, `Send`, and `Cancel all` directly above the `Transferring` card; shrunk `Save location` into a compact top-right header pill button (tap to change, long-press to reset to default); shrunk `RingView` (`220dp` → `156dp`) and wave/icon sizes for a tighter layout.
- [CrossWidgets.kt](app/src/main/java/helium314/keyboard/cross/CrossWidgets.kt): Reduced `RingView` stroke (`14dp` → `11dp`) and percentage text size (`54dp` → `36dp`) to match the smaller ring cleanly.

### Improved (Windows queue append, Retry button, and compact popup menu)
- [windows/crossclip.py](windows/crossclip.py): Shrunk the row popup menu (`96×26`) and anchored it to the left of the 3-dot button, vertically centered on its own row so it no longer overlaps adjacent files.
- [windows/crossclip.py](windows/crossclip.py): Updated `Choose Files` to append new files instead of overwriting existing ones (skipping duplicate queued/active paths), and allowed adding new files while a send transfer is already in progress via a thread-safe live `send_queue` (notifying the receiver immediately with `send_queue()`).
- [windows/crossclip.py](windows/crossclip.py): Added an inline `Retry` pill button (and popup `Retry` action) on failed outgoing files to resend them directly without re-selecting.

### Fixed (Windows button line, Cancel popup UI, and smooth Wave animation)
- [windows/crossclip.py](windows/crossclip.py): Removed the half-height Pillow `outline=(255, 255, 255, 45)` highlight in `_pill_photo()` that replaced pixel alpha and drew a dark horizontal line across `Join Device`, `Choose Files`, and `Send`.
- [windows/crossclip.py](windows/crossclip.py): Replaced the legacy native `tk.Menu` on queue rows with a custom dark-glass rounded floating popup menu (high-contrast crimson hover, no white Windows border), and disabled/muted already-cancelled files (`Cancelled`) as well as finished/failed ones. Also boosted `Cancel all` danger button hover contrast.
- [windows/crossclip.py](windows/crossclip.py): Cached `Wave` device badges and added a dedicated ~30 FPS (`33 ms`) `anim_tick()` loop updating only the wave ribbon image in-place so the transfer wave is smooth, fast, and flicker-free.

### Improved (Windows HD UI redesign)
- [windows/crossclip.py](windows/crossclip.py): Enabled Windows HiDPI awareness (`SetProcessDpiAwareness`) with DPI-scaled layout metrics so fonts, borders, and icons render sharp instead of blurry bitmap scaling; replaced the default Tk feather window icon with a supersampled gradient clipboard icon.
- [windows/crossclip.py](windows/crossclip.py): Upgraded `Card`, `Chip`, `Btn`, `Toggle`, `Bar`, `Ring` (with rounded arc caps and outer halo), `Wave` (dual glowing ribbons and vector device badges), `NavBar` (floating pill dock with vector icons), `DigitBoxes`, and `Page` gradient background to anti-aliased Pillow supersampled graphics matching the Android UI.
- [windows/crossclip.py](windows/crossclip.py): Added a crisp vector icon set replacing missing-glyph `□` boxes and monochrome emojis, styled a slim dark scrollbar that auto-hides when not needed, and tightened colors/contrast to match the phone app.

### Fixed (Overall progress & clipboard status separation)
- [windows/crossclip.py](windows/crossclip.py): Excluded cancelled files from `render_transfer()` total/progress calculation so PC percentage and remaining size match Android (`48%` / `4.7 GB` instead of counting cancelled files as `24%` / `9.4 GB`), showed `All files cancelled` when none remain, and updated the stale `"ready, press Send"` hint when sending starts.
- [windows/crossclip.py](windows/crossclip.py): Added `file_toast()` for file transfer messages and routed `File ` / `Could not save ` statuses to `hint` instead of `status`, so the Clipboard sync dashboard chip only displays clipboard/connection details.
- [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Stopped writing file transfer/cancel messages (`finishIncoming`, remote cancel, `File ...` statuses) to `CrossSync.status` so Android's Clipboard sync chip also stays clipboard-only.

### Fixed (File transfer cancel sync — Android & Windows)
- [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): Added protocol message `CANCEL = 8` (`ALL` or `FILE\t<name>`) so cancelling one file or all files on either device immediately cancels it on the other device and closes the active socket. Replaced the single shared cancel flag with per-transfer cancellation tracking and flushed output before sending transfer ACK.
- [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Fixed the shared `receiving` field race (where a newly opened file overwrote the previous file's reference, leaving the completed file stuck at `Receiving 100%` and falsely marking the cancelled file `Completed 100%`). Each incoming stream now owns its own `QueueItem`, progress updates target the exact stream, queue state is synchronized, failed file creation clears `busy`, and remote cancels immediately stop the transfer when no active/queued files remain.
- [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Never show `100%` or green checkmark on cancelled rows, tint cancelled/failed progress bars red, and show `Transfer cancelled` when any file was cancelled after the transfer ends.
- [windows/crossclip.py](windows/crossclip.py): Wired `on_cancel` / `send_cancel`, tracked `peer_ip`, guarded `open_incoming` against `FileSink` errors and `refuse_until`, prevented late progress/done events from overwriting cancelled files, and stopped the transfer immediately when no active/queued files remain.

### Fixed (Windows startup)
- [windows/crossclip.py](windows/crossclip.py): Fixed startup crash (`_tkinter.TclError: wrong # args: should be ".!frame.!page2 raise tagOrId ?aboveThis?"`) in `go()`. Because `Page` subclasses `tk.Canvas`, `.tkraise()` resolves to `Canvas.tag_raise()` instead of raising the widget; switched to `tk.Misc.tkraise(pages[page_name])`.

### Recent Windows UI Changes (already on `oneui-keyboard`)
- [windows/crossclip.py](windows/crossclip.py) (`0c474bb`): Navy gradient fit-to-window layout with rounded pill navigation bar, two-column File transfer view on wide windows, queue rows with per-file menu/cancel, and disabled button styling.
