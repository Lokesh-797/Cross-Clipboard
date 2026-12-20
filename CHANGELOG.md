# Changelog

## 2026-12-20

### Fixed (Windows)
- [windows/crossclip.py](windows/crossclip.py): Fixed startup crash (`_tkinter.TclError: wrong # args: should be ".!frame.!page2 raise tagOrId ?aboveThis?"`) in `go()`. Because `Page` subclasses `tk.Canvas`, `.tkraise()` resolves to `Canvas.tag_raise()` instead of raising the widget; switched to `tk.Misc.tkraise(pages[page_name])`.

### Recent Windows UI Changes (already on `oneui-keyboard`)
- [windows/crossclip.py](windows/crossclip.py) (`0c474bb`): Navy gradient fit-to-window layout with rounded pill navigation bar, two-column File transfer view on wide windows, queue rows with per-file menu/cancel, and disabled button styling.
