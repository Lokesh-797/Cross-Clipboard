# Changelog

## 2026-12-20

### Fixed (File transfer cancel sync — Android & Windows)
- [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): Added protocol message `CANCEL = 8` (`ALL` or `FILE\t<name>`) so cancelling one file or all files on either device immediately cancels it on the other device and closes the active socket. Replaced the single shared cancel flag with per-transfer cancellation tracking and flushed output before sending transfer ACK.
- [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Fixed the shared `receiving` field race (where a newly opened file overwrote the previous file's reference, leaving the completed file stuck at `Receiving 100%` and falsely marking the cancelled file `Completed 100%`). Each incoming stream now owns its own `QueueItem`, progress updates target the exact stream, queue state is synchronized, failed file creation clears `busy`, and remote cancels immediately stop the transfer when no active/queued files remain.
- [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Never show `100%` or green checkmark on cancelled rows, tint cancelled/failed progress bars red, and show `Transfer cancelled` when any file was cancelled after the transfer ends.
- [windows/crossclip.py](windows/crossclip.py): Wired `on_cancel` / `send_cancel`, tracked `peer_ip`, guarded `open_incoming` against `FileSink` errors and `refuse_until`, prevented late progress/done events from overwriting cancelled files, and stopped the transfer immediately when no active/queued files remain.

### Fixed (Windows startup)
- [windows/crossclip.py](windows/crossclip.py): Fixed startup crash (`_tkinter.TclError: wrong # args: should be ".!frame.!page2 raise tagOrId ?aboveThis?"`) in `go()`. Because `Page` subclasses `tk.Canvas`, `.tkraise()` resolves to `Canvas.tag_raise()` instead of raising the widget; switched to `tk.Misc.tkraise(pages[page_name])`.

### Recent Windows UI Changes (already on `oneui-keyboard`)
- [windows/crossclip.py](windows/crossclip.py) (`0c474bb`): Navy gradient fit-to-window layout with rounded pill navigation bar, two-column File transfer view on wide windows, queue rows with per-file menu/cancel, and disabled button styling.
