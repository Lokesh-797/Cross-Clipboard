# Changelog

## 2027-01-01

### Auto Banking mode: permissions first, app picker
- The switch stays off until both permissions are given, and turns off if one is taken back.
- **Choose apps** button: a popup with search, app icons and ticks instead of a long list of switches ([CrossBankActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossBankActivity.kt)).

### Auto Banking mode
- **Settings → Auto Banking mode** (new): while a chosen app is open, Cross Keyboard is switched off and another keyboard is used; it is switched on again after leaving that app ([CrossBankActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossBankActivity.kt), [CrossBankMode.kt](app/src/main/java/helium314/keyboard/cross/CrossBankMode.kt), [CrossBankService.kt](app/src/main/java/helium314/keyboard/cross/CrossBankService.kt)).
- Needs **Usage access** (phone settings) and, once, an **ADB command** that gives `WRITE_SECURE_SETTINGS`; the screen shows the command and has a 5 second test.
- The keyboard process is kept alive at boot while this mode is on ([SystemBroadcastReceiver.java](app/src/main/java/helium314/keyboard/latin/SystemBroadcastReceiver.java)).

## 2026-12-31

### Slimmer tab bar, hidden while typing; small Cancel menu
- **Tab bar**: hidden while the keyboard is open, only as tall as its icons and names, and the chosen tab is shown by a blue icon and name without a tile ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)).
- **File menu**: the Cancel, Remove and Open/Share popup is much smaller ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)).
- **Scroll bar vibration**: 25% stronger ([CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)).

### Flatter controls again, taller tab highlight and touchpad shortcuts, colours swapped
- **Shortcut controls**: back to the earlier raised shape; the thick lettering and icons stay ([CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt), [CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)).
- **Tab highlight**: taller, with a small gap to the bar, in the dark button colour ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)).
- **Files, Folder, Send and Join Device**: the deep blue the tab highlight had ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)).
- **Touchpad**: taller shortcut slots; scroll bar vibration another 40% softer ([CrossTouchpadActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadActivity.kt), [CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)).

## 2026-12-30

### Solid 3D shortcut controls, rounder tab highlight, quieter buttons, more touchpad shortcuts
- **3D shortcut controls**: buttons, D-pad, joystick, slider, volume and mouse keys are now thick blocks with a side wall, shadow and lit edge; their lettering and icons have thickness too, and the mute key stands on the volume control ([CrossGlass.kt](app/src/main/java/helium314/keyboard/cross/CrossGlass.kt), [CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt), [CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)).
- **Tab highlight**: a fully rounded pill again, in a deeper blue ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)).
- **Files, Folder, Send and Join Device**: dark like the screen, with blue icons ([CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt), [CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt)).
- **Editor mode**: the "Tap here" box only opens the keyboard; keys open the editor and nothing is typed into the box ([CrossEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossEditorActivity.kt)).
- **Touchpad**: 4 rows of shortcut slots instead of 2, and the scroll bar vibration is 30% softer ([CrossTouchpadActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadActivity.kt), [CrossVibration.kt](app/src/main/java/helium314/keyboard/cross/CrossVibration.kt)).
- **PC toggles**: same glass look as the rest of the app ([crossclip.py](windows/crossclip.py)).

### Even popup buttons, raised shortcuts and tab highlight, rolling scroll bar
Phone update only.
- **Power keys, Media & browser keys, Default shortcuts** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)): **Back** and **Add** stand the same distance (40dp) from both edges, their words stay on one line, and the right column has twice the room at the card's edge. The left column is where it was.
- **Popup buttons**: the border of **Back**, **Add**, **OK** and the like is half as strong.
- **Navigation bar** ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossGlass.kt](app/src/main/java/helium314/keyboard/cross/CrossGlass.kt)): the chosen tab is a raised 3D button like **New code** and **Copy**. The bar itself is unchanged.
- **Touchpad scroll bar** ([CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)): a dotted line that moves with the finger, with a light vibration at each step.
- **Shortcut controls** ([CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt)): controls, icons and lettering stand out in 3D.

## 2026-12-29

### Power keys, Media & browser keys and Default shortcuts popups only as wide as needed
Phone update only.
- The three popups are as wide as their longest name needs.
- **Back** stands under the left column and **Add** under the right one.

### Entries of Power keys, Media & browser keys and Default shortcuts further in from the left
Phone update only.
- The space left of each entry is three times what it was: 54dp in Default shortcuts (was 18dp), 42dp in Media & browser keys and Power keys (was 14dp).
- These popups are a little wider, so that names still fit.
- A test checks the indent in all three.

### Clipboard screenshot border, preset popup alignment & padding, merged Settings cards
Phone update only.
- **Remote keyboard clipboard screenshot border** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Added a thin `1dp` rounded border (`0x55A8C8F0`) with `2dp` inset around screenshot image items (keeping them free of glassy fill).
- **Default shortcuts & Media/Power popups (Shortcuts & Touchpad)** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)):
  - Added `buttonPadDp` to `buildDialog()` (`16dp` default for other popups).
  - **Default shortcuts**: Left item padding set to `18dp` (`2.5×` of `7dp`), **Back** / **Add** horizontal padding set to `28dp` (`1.75×` of `16dp`).
  - **Media & browser keys** and **Power keys**: Aligned items cleanly on the left (`14dp` left padding), **Back** / **Add** horizontal padding set to `32dp` (`2×` of `16dp`).
- **Touchpad Add keystroke** ([CrossTouchpadActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadActivity.kt)): Removed the **Mouse click** option from the Touchpad's **Add keystroke** menu.
- **Merged Settings option cards** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt)): Combined **Keep in recents**, **Remote notifications**, and **Remote keys vibration duration** into one borderless glassy card, and combined **Diagnostics**, **Backup & Restore**, and **About** into one card with subtle dividers.

### Touchpad 5×2 quick shortcuts, plain clipboard images, Camera highlights, nav & popup polish
Phone update only.
- **Touchpad 5×2 quick-shortcut grid** ([CrossTouchpadActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadActivity.kt)): Added 2 rows of 5 `+` shortcut boxes above the Tools touchpad. Tapping an empty box opens **Add controls** (Button, Custom app, presets) directly on the Touchpad screen — never navigating away to the shortcut editor, even on Back. Filled slots persist in preferences, show icons/labels, run commands (with confirmation for Power actions), and long-press offers Replace/Remove.
- **Plain screenshot items in Remote clipboard** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Removed the glassy background and padding from screenshot image items while keeping text items glassy.
- **Camera share button highlights** ([CrossCameraShareActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossCameraShareActivity.kt)): Removed the permanently lit state from **Capture** so buttons only highlight while pressed, and **Flash** stays lit only when torch is ON.
- **Navigation bar pink tint (2×)** ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)): Doubled the bottom navigation bar pale pink overlay alpha (`0x28FFC6E0`, `0x16E89CC0`, `0x2CF4B4D2`).
- **Popup button border & padding** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)): Halved `outline()` border opacity (`0x397FB2EA`) and doubled horizontal padding on `cyanButton()` (`32dp` each side).
- **Default shortcuts left padding (3×)** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)): Tripled left padding (`21dp`) on `fromLeft` choice rows so **Default shortcuts** entries align cleanly further right.

### Pink-tinted navigation bar, borderless Keyboard Settings & clipboard items, clean Add keystroke box
Phone update only.
- **Navigation bar tint** ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)): Layered a 1/4-opacity pale pink gradient (`0x14FFC6E0`, `0x0BE89CC0`, `0x16F4B4D2`) over the bottom navigation bar glass panel to match the selected tab highlighter.
- **Borderless glassy Keyboard Settings** ([CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt)): Removed border lines (`bordered = false`) from the preview card, editor sub-card, option groups, inner icon tiles, and badge while keeping their glassy fill and sheen.
- **Borderless Remote clipboard items** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt), [CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Added `bordered` option to `CrossRemoteDialogs.glass()` and disabled the border on clipboard grid items.
- **Removed outer border on `+ Add keystroke`** ([CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt)): Disabled the border on the `strokes` container so only the `+ Add keystroke` button's own border is shown.

### Softer popup button borders, inward buttons, restored Default shortcuts columns
Phone update only.
- **Popup button borders & spacing** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)): Halved the border opacity on popup footer buttons (`Back`, `Add`, `Delete`, `Close`, `OK`) from `0x73` to `0x39` (`0x397FB2EA`) and increased horizontal/bottom row padding (`28dp` / `18dp`) so the buttons sit further inside the rounded corners.
- **Default shortcuts columns** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt)): Reverted the `e2cddce` centered-shrink column change so **Default shortcuts** uses two full equal-width columns again (`LayoutParams(0, WRAP_CONTENT, 1f)`).

### Clean Remote tab layout, borderless glassy Settings cards, soft pink tab highlighter
Phone update only.
- **Remote tab outer look** ([CrossRemoteActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteActivity.kt)): Placed Tools and Shortcuts directly inside one tall frosted-glass rounded card (`28dp`), removed the boxed section header bars and individual tile borders, and added subtle press ripples.
- **Borderless glassy Settings options** ([CrossGlass.kt](app/src/main/java/helium314/keyboard/cross/CrossGlass.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt)): Added `bordered` option to `CrossGlass` and disabled the rim border line on Settings cards, option rows, and inner icon tiles while keeping their glassy gradient fill and top sheen.
- **Soft pale pink glassy tab highlighter** ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)): Restyled the selected bottom-bar water-drop pill (`waterDrop()`) and selected tab icon tint to a soft translucent pale pink with a glossy highlight.

### Back from Settings pages, plainer buttons, popup title line and outlined buttons
Phone update only.
- Back from About, Backup & Restore, Diagnostics and Keyboard Settings goes to Settings again instead of leaving the app.
- Buttons are solid with squarer corners and no bubble of gloss, so they stand apart from the cards and tabs. The pairing code is shown in a sunken box.
- Popups have a line under the title. Their Back, Add, OK and Close buttons have a thin border and stand further in from the edges.
- The two columns of Default shortcuts stand in the middle, with their entries lined up on the left.

### Glass look in the whole app and on the PC, popups as plain lists, quicker tabs
Phone and PC update.
- Every popup is a rounded glass card with a glowing centred title and fine lines between the rows. Chosen cells light up. This includes the File transfer and Devices menus and the system messages.
- All phone screens (File transfer, Devices, Remote, Settings and their sub screens) use the glass cards, buttons and boxes. The keys of the keyboards look as before.
- The PC app has the same cards and buttons, lines in its small menus, and its own popups in place of the Windows message boxes.
- Changing tabs on the phone is quicker: a tab that was open is brought back instead of being built again. Back still leaves the app.

### Glass look on the Remote tab
Phone update only.
- The Remote tab, its popups and its screens have a dark glass look: glowing rims, glossy rounded buttons that light up blue while pressed or chosen, and lines that fade out at the ends.
- This covers the tool and shortcut tiles, shortcut controls (buttons, joystick, D-pad, slider, volume), the touchpad, menus, the app list, clipboard, suggestions and the camera share buttons.
- The keys of the remote keyboard look as before.

### Popup alignment, headings for media and browser keys, readable "Does" list
Phone update only.
- A popup with a single button has it in the middle, also the OK/Close popups of the Devices, Settings and Clipboard screens.
- The PC and Android app lists start at the left, as do the buttons of Default shortcuts.
- "Media keys" and "Browser keys" stand over their columns.
- The chosen entry in the **Does** list (joystick, D-pad) can be read now.

### Softer key text, mouse icons, screenshots pasted on the PC, editor keeps its popups
Phone update; the screenshot paste needs the PC update too.
- **Remote keyboard**: the text and symbols on the keys have about 30% less contrast.
- The keys under the open clipboard panel can no longer be pressed.
- A screenshot tapped in that panel is pasted where the PC's cursor is, like text. The PC borrows its clipboard for a
  moment (kept out of Windows clipboard history) and puts back the text or picture it held; copied files are not put
  back. With an older PC app it is copied to the PC clipboard as before.
- **Touchpad**: the left, middle and right buttons show a mouse with that part marked.
- **Shortcuts**: titles and items of the popups are centred.
- Leaving the key picker no longer rebuilds the editor, so the open popups and added keys stay. The back arrow of
  the editor asks "Close without saving?".

## 2026-12-28

### Shortcuts: choosing by tap, two columns, drag to reorder, one tap to edit
Phone update only.
- Ready-made buttons are chosen by tapping them (tap again to let go) instead of switches, in two columns; media keys
  are on the left and browser keys on the right. **Add** with nothing chosen says "Please add first".
- Leaving the keyboard of **+ Add keystroke** without a key returns to the "Add keystroke" popup.
- Keystrokes can be dragged by **≡** into another order.
- **Custom app** opens its popup at once and shows "Loading apps…" in the middle until the list is there.
- A single tap on an added control opens its options (no long press). That popup and the wait time popup are smaller.
- The touchpad is never smaller than about a third of the screen. Controls stay above it; a saved shortcut that
  reached lower is squeezed to fit when it is opened.

### Keys that sink, no status bar blinking, popups in the middle with Back
Phone update only.
- **Remote keyboard**: the search and mic keys sink when pressed, like the others.
- The keyboard is full screen now. On the phone the status bar blinked while a key at either side was held; with it
  hidden it cannot. Swipe down from the top to see it.
- **Shortcuts**: every popup opens in the middle of the screen, Back in the left corner and the other button in the
  right one.
- **Back** takes the place of Cancel and returns to the step before (also with the phone's back key). Ticked ready-made
  buttons stay ticked until they are added or the editor is closed.

### Keys drawn after the reference picture
Phone update only. Replaces the key designs and the 2dp gap of the blocks below.
- **Remote keyboard**: a face shaded from top to bottom, a thin rim of light on the top edge, a thin dark lip and a soft
  shadow below, alike on both sides. 5dp between the boxes, on a `#13161D` background, as in the picture.

### Keys: faint straight light, 2dp between the boxes
Phone update only.
- **Remote keyboard**: the light on the key rims is much weaker and comes from straight above instead of the top right,
  so no key seems to lean; the dark side below keeps them 3D.
- The space between two key boxes is 2dp, so the boxes are bigger.

### Keyboard background: soft dark instead of black
Phone update only.
- **Remote keyboard**: the keys stay as in the block below, with that build's slightly wider gap; the screen behind them is now a soft blue-dark
  (`#171B24`), lighter than black and darker than the keys.

### Keys exactly as before, on a black background
Phone update only. Replaces the key designs of the blocks below.
- **Remote keyboard**: the keycaps are drawn exactly as in the build of commit `e6e74ec` again (light from the top
  right, dark side below), and the screen behind them is now pure black so the key boxes stand apart.

### Key boxes: the earlier raised look, facing the front
Phone update only. Replaces the sloped-wall keys of the block below.
- **Remote keyboard**: back to the shaded keycaps with a light rim, now with the same dark side all around and the same
  rim on every edge, so no key leans to any side. A pressed key sits deeper.

### Raised keys again, facing the front
Phone update only.
- **Remote keyboard**: the flat keys of the last build are raised again, as four sloped walls of the same width around
  the face, so they stand out without leaning to any side. A pressed key sinks.

### Flat front-facing keys, icon menu at the dots, centred questions, full keyboard to pick a keystroke
Phone update only.
- **Remote keyboard**: keys are flat and seen from the front (same edge on all sides, no thick bottom, no top light);
  a pressed key changes colour. 1 dp more space between keys. The earlier shape is in commit `1354278`.
- **Shortcut ⋮ menu**: a small column with the edit and delete icons right under the dots.
- **Close / delete questions** open in the middle of the screen; "Changes are lost." is gone.
- **+ Add keystroke → Keyboard** opens the Remote Keyboard itself in landscape, with the same keys (Insert where the
  microphone is).

### Straight keys with smaller gaps, popups only as wide as needed, icons in the ready-made lists
Phone update only.
- **Remote keyboard**: light and legend shadows now fall straight down, so keys no longer look tilted; the gap between
  keys is smaller.
- **Shortcut popups** take only the width their content needs.
- **Add controls**: media & browser keys, power keys and default shortcuts show each one's icon before the name.

### Recents after updates, darker popups, held Backspace, keys without rim lines
Phone update only.
- **Keep in recents**: the app no longer disappears from the recent apps after an update. The launcher activity kept
  the whole task out of the list until the Settings tab was visited; it no longer does, and every tab applies the
  setting.
- **Shortcut popups**: darker background.
- **Remote keyboard**: holding Backspace (and other repeating keys) sends a whole press each time, so programs that
  ignore a repeated key-down delete too.
- **Keys** no longer have the blue and yellow line around them. The old look is kept: `KEY_RIMS = true` in
  `CrossRemoteKeyboardActivity.kt` (the version before this change is commit `790fb70`).

### Shortcut popups like the device menu; sharper key legends
Phone update only.
- **All Shortcuts popups** (Add controls, button settings, pickers, save/close, the ⋮ menu) use the card of the saved
  device menu: navy with a soft blue rim, left aligned rows with thin lines, blue actions, red Delete, switches instead
  of checkboxes.
- **Key legends** all use the shallow step that the latched keys had; the taller one looked blurred.

### Remote keyboard: dictionary suggestions, raised legends, 5-column clipboard; smaller ⋮ menu
Phone update only.
- **Suggestions** now come from the same dictionaries the Android keyboard uses (completions, corrections and next
  words), with learned words first. Before, only learned words were offered.
- **Clipboard panel**: 5 columns, and it shows exactly the Android keyboard's clipboard, so clearing or deleting there
  is reflected here (pinned clips stay, as in the keyboard).
- **Key legends** stand above the keycap: lit white face, grey side and a shadow on the key.
- **Shortcut ⋮ menu** is a small popup under the dots instead of stretching across the screen.

## 2026-12-27

### Instant app and clipboard opening, suggestions in the header, 3D keys, smaller popups
Needs the new build on **both** the phone and the PC.
- **Custom app (PC)** opens at once: Start menu apps are launched by asking the running shell directly (no new
  `explorer.exe`, no PowerShell), and the app list is read as soon as a remote screen connects.
- **Remote Keyboard clipboard** opens at once: history and screenshots are read in the background, only the visible
  cards are built, thumbnails are kept.
- **Suggestions** moved into the header next to the connection state; the keys use the freed height.
- **3D keys**: thin coloured rim, raised keycap with its dark side and top-right light, white legends and symbols with
  a drop shadow; a pressed key sinks.
- **Shortcut popups** are narrower and tighter and never taller than the screen (the middle scrolls); the "Send?"
  confirmation has the same style.

### Fixed (Android build error)
- **Fixed `CrossShortcutTest` unit test failures** ([CrossShortcutTest.kt](app/src/test/java/helium314/keyboard/CrossShortcutTest.kt)): Updated `customPcAppBecomesAButton` and `readyMadeButtonsAreAddedAndDrawn` to interact with custom `Dialog` views from `CrossRemoteDialogs` (`ScrollView` rows, `CheckBox` items, and uppercase cyan action buttons) instead of casting to `AlertDialog`.
- **Fixed `:app:compileDebugKotlin` error** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Fixed 3 `CrossPrefs.saveLearned(this, false)` calls to `CrossPrefs.saveLearned(false)` matching its `saveLearned(force: Boolean)` signature.

### Added / Improved (3D remote keyboard, dark cyan shortcut popups, suggestions & landscape clipboard, faster Custom app launch)
Needs the new build on **both** the phone and the PC.
- **3D remote keyboard (removed key popup)** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Removed the enlarged key preview bubble and restyled every key as a raised 3D beveled keycap (dark charcoal gradient top, soft highlight edge, yellow/blue outer rim) that visibly presses down when tapped.
- **Dark cyan-bordered Shortcuts popups & 3-dot menu** ([CrossRemoteDialogs.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteDialogs.kt), [CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt), [CrossRemoteActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteActivity.kt), [CrossCustomApps.kt](app/src/main/java/helium314/keyboard/cross/CrossCustomApps.kt)): Updated all Add/Edit/Save/Close/Picker/Multi-choice popups and the shortcut `⋮` menu to use deep navy `#030912` cards with `#249CE8` cyan borders, `#1C5E8A` blue dividers, and cyan sliders/checkboxes/radios/buttons.
- **Keystroke delete & empty icon Remove button** ([CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt), [ic_cross_trash.xml](app/src/main/res/drawable/ic_cross_trash.xml)): Added a dedicated red trash icon on the right of each keystroke row (tapping the name no longer deletes it), and disabled **Remove** / **Default** whenever no custom icon is set.
- **Instant Custom app shortcuts (PC)** ([windows/pcactions.py](windows/pcactions.py)): Cached Start Menu `AppID`s in memory (`_apps_cache`) so `open_app()` launches directly via `explorer.exe shell:AppsFolder\<AppID>` (~20 ms) without invoking PowerShell on every click.
- **Remote Keyboard suggestions bar & landscape clipboard panel** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt)): Added a live suggestion bar sharing the Android keyboard's `LearnedWords` memory, plus a top-right clipboard icon that opens a custom dark 3-column landscape overlay showing the Android keyboard's text and screenshot items (`ClipboardDao` + `CrossSync.clipHistory`) — tap text to type on PC or tap a screenshot to send via `CrossSync.sendImageNow()`.

### Shortcuts: Custom app button, cursor at end after Search

- **Search key**: after putting the cursor in a search or chat box, the PC now moves it to the end of the text already
  typed (Ctrl+End).
- **Add controls → Custom app**: a button that opens an app.
  - **PC software**: pick it from the PC's Start menu list (searchable), or type a name, package name, program name or
    path. It opens on the PC.
  - **Android app**: pick an installed app or type its package name. It opens on this phone (Android devices cannot be
    remote-controlled yet). The app's own icon is used.
  - Name and icon can be changed before adding. "+ Keystroke → Open app" adds the same step to a button with several
    actions.
- **Button settings**: removed "Enable long press to keep down" and "Duration (ms)". Holding a single-key button still
  repeats the key.
- The new PC build is needed for Custom app (PC software) and the Search cursor fix.

### Changed (mic, search key, key preview, MyASUS, popups)
Needs the new build on **both** the phone and the PC.
- **No volume or brightness popup of our own** ([windows/osd.py](windows/osd.py)): only Windows' flyouts.
- **Mic key** in place of Insert on the remote keyboard: speak, and the phone's voice typing result is typed on the PC.
- **Search key** before Del: puts the cursor in the chat or search box of the app in front on the PC, else presses Ctrl+F (Ctrl+L in browsers).
- **Key preview:** the pressed character is shown raised above its key.
- **MyASUS** opens the installed app by its package name instead of a `myasus:` link.

### Changed (Windows' own volume and brightness popups)
Needs the new PC build. Not yet checked on a laptop.
- **Volume slider** ([windows/pcactions.py](windows/pcactions.py)): Windows shows its own volume flyout; the app's volume popup is gone.
- **Brightness:** set through the active power plan (no PowerShell; WMI remains as the fallback), then Windows is asked for its own flyout. If that does not appear, the app's popup is shown.
- Camera, keyboard light and touchpad keep the app's popups.

### Fixed (brightness popup moves but the screen does not)
Needs the new PC build.
- **Brightness after changing direction** ([windows/pcactions.py](windows/pcactions.py)): pressing down then up (or up then down) could move only the popup, and the next press then jumped two steps. Each change is now written twice, first 1% short and then the exact value. Checked by [tests/brightness_test.py](tests/brightness_test.py); not yet confirmed on the laptop.

### Fixed (Intermittent brightness apply & +1 right OSD nudge)
Needs the new PC build.
- **Reliable brightness updates** ([windows/pcactions.py](windows/pcactions.py)): Re-fetches `WmiMonitorBrightnessMethods` and retries automatically if the cached `$global:_bm` CIM object goes stale (e.g., after sleep/wake), switched `Timeout` to `0`, re-reads true `CurrentBrightness` whenever idle for more than `3 s`, and resets `_brightness_target` on error so the popup and screen stay in sync.
- **Position nudge** ([windows/osd.py](windows/osd.py)): Moved both Volume and Brightness pill popups `+1` right (`+S(22) → +S(23)`).

### Fixed (60fps smooth volume OSD & instant, race-free brightness multi-taps)
Needs the new PC build.
- **Smooth 60fps Volume & instant Brightness popups** ([windows/crossclip.py](windows/crossclip.py)): Added a dedicated `osd_events` queue polled by `osd_tick()` every `16 ms` (with per-title coalescing) instead of waiting on the `400 ms` main `tick()` loop. Sliding the Volume slider now moves smoothly on the PC and the Brightness popup appears immediately instead of lagging behind the screen change.
- **Fixed rapid brightness taps not applying** ([windows/pcactions.py](windows/pcactions.py), [windows/remote.py](windows/remote.py)): Added atomic `_brightness_target` tracking and a single coalescing background worker (`request_brightness()`), so rapid `+`/`−` taps immediately increment the popup (`60 → 70 → 80 → 90`) and always apply the final target instead of repeating the stale cached value.

### Fixed / Improved (Anti-aliased PIL pill bar, position nudge & faster volume/brightness response)
Needs the new PC build.
- **Anti-aliased rounded pill progress bar** ([windows/osd.py](windows/osd.py)): Replaced the aliased Tkinter `Canvas.create_line` bar (which looked flat/clipped on the bottom) with a cached 4× supersampled PIL `rounded_rectangle` image (`render_bar()`), and softened the popup border (`#3E3E3E → #333333`) to match Windows 11's native flyout.
- **Fine position nudge** ([windows/osd.py](windows/osd.py)): Moved both Volume and Brightness popups `+2` right (`+S(20) → +S(22)`) and `1` down (`S(16) → S(15)`).
- **Faster Volume & first-click Brightness** ([windows/pcactions.py](windows/pcactions.py), [windows/remote.py](windows/remote.py), [windows/crossclip.py](windows/crossclip.py)): Pre-warmed the persistent PowerShell CIM/WMI brightness worker on app startup (`remote.pcactions.warm_up()`) and cached `WmiMonitorBrightnessMethods` + current brightness so even the first brightness click responds fast. Cached the working audio endpoint role (`eConsole`/`eMultimedia`) to cut COM calls in half, and emitted the Volume OSD immediately before the COM call.

### Fixed / Improved (Seamless pill progress bar, brightness width +5% & slight left shift)
Needs the new PC build.
- **Fixed pill bar clipping/notches** ([windows/osd.py](windows/osd.py)): Replaced `create_oval` + `create_rectangle` on the Tkinter canvas with single round-capped `create_line(..., capstyle="round")` shapes for both the track and pink fill (`#E8B7D8`), eliminating the endcap bumps/clipping at every level.
- **Brightness width & position** ([windows/osd.py](windows/osd.py)): Increased Brightness popup width by 5% (`S(165) → S(173)`, track `S(106) → S(114)`), and nudged both Volume and Brightness popups slightly left (`+S(28) → +S(20)`).

### Improved (Pill OSD height/position fine-tune & compact dot brightness icon)
Needs the new PC build.
- **Volume & Brightness pill OSD** ([windows/osd.py](windows/osd.py)): Increased height by 5% (`43 → 45`), moved slightly lower (`S(24) → S(16)` above taskbar) and `2×` that distance further right (`+S(12) → +S(28)`).
- **Brightness icon** ([windows/osd.py](windows/osd.py)): Shrunk icon size by 30% (`20 → 14`) while keeping a consistent `20 px` slot, and brought the 8 circular dots closer to the sun circle (`0.38 → 0.33`).

### Improved (Pill OSD size, slight right offset, soft pink fill & dot brightness icon)
Needs the new PC build.
- **Volume & Brightness pill OSD** ([windows/osd.py](windows/osd.py)): Increased height by 20% (`36 → 43`) and width by 10% (`176 → 194` for Volume, `150 → 165` for Brightness, `96 → 106` track), shifted slightly to the right (`+S(12)`), switched the fill color to soft pale pink (`#E8B7D8`), and replaced the brightness sun icon's line rays with 8 circular dots.

### Improved (Compact 4cm pill OSD, smooth volume drag, FN LOCK key icons)
Needs the new build on **both** the phone and the PC.
- **Compact pill OSD size** ([windows/osd.py](windows/osd.py)): Scaled the Volume and Brightness pill popups down to 2/3 (`176×36` for Volume, `150×36` for Brightness, `96 px` track, `S(18)` icon, `Segoe UI 9` readout) to match the PC's compact 4 cm popup.
- **Smooth volume slider OSD updates** ([windows/osd.py](windows/osd.py)): Cached rendered `PhotoImage` icons, kept the window style/position applied only on creation instead of every drag frame, and reused canvas fill shapes via `coords()` so sliding the volume bar updates smoothly with zero stutter.
- **FN LOCK key icons on Android** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Replaced cramped multi-line text labels on **F1–F12** while **FN LOCK** is ON with crisp white Canvas vector icons (Mute, Vol −, Vol +, Brightness −, Brightness +, Touchpad, Keyboard Light, Project, Lock, Camera, Snip, MyASUS).

### Improved (Faster FN lock keys & matched native Windows 11 OSD size/icons)
Needs the new PC build.
- **Much faster FN lock response** ([windows/pcactions.py](windows/pcactions.py), [windows/remote.py](windows/remote.py)): Replaced per-click `powershell.exe` startup (~1000 ms lag) with a persistent pre-warmed PowerShell worker (`warm_up()` runs on `keys?` connect), and shortened the touchpad OSD check delay (`180 ms` → `60 ms`).
- **Matched native Windows 11 pill OSD size, icons & position** ([windows/osd.py](windows/osd.py)): Increased pill dimensions (`224×54` for Brightness, `264×54` for Volume), enlarged/thickened the speaker and sun icons (`S(28)`), thickened the progress track (`5 px`), bumped the volume readout font (`Segoe UI 12`), and raised the popup offset above the taskbar (`S(28)`) to line up with the built-in Windows flyout.

### Added / Improved (Native-style bottom-center PC OSD popups & Volume slider popup)
Needs the new PC build.
- **Native-style bottom-center OSD popups (Windows)** ([windows/osd.py](windows/osd.py), [windows/crossclip.py](windows/crossclip.py), [windows/pcactions.py](windows/pcactions.py)): Replaced the top-center popup with crisp 4× supersampled PIL icon popups anchored at the bottom-center above the Windows taskbar (`SPI_GETWORKAREA`), non-focus-stealing (`WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW`), and matching the built-in Windows 11 / ASUS style:
  - **Volume & Brightness pill bars** (`#2C2C2C`, Windows system accent color read from `DWM\AccentColor`, speaker/sun icon, number shown for Volume, muted icon at `0`).
  - **Touchpad, Keyboard Light & Camera square cards** (`#0A0A0A` translucent, white icon when active, dimmed gray icon with circular slash `⊘` when off/disabled, thin white progress bar at the bottom for Keyboard Light levels).
- **Volume slider OSD popup** ([windows/remote.py](windows/remote.py)): Moving the Shortcuts **Volume** slider now immediately shows the bottom-center **Volume** pill popup on the PC with the exact percentage.

### Added / Fixed (PC OSD popups, software camera toggle, volume endpoints & Insert key position)
Needs the new build on **both** the phone and the PC.
- **PC on-screen popups (OSD)** ([windows/crossclip.py](windows/crossclip.py), [windows/remote.py](windows/remote.py), [windows/pcactions.py](windows/pcactions.py)): Added a sleek, borderless, auto-dismissing top-center dark popup on Windows for **Brightness** (with slider bar and `%`), **Keyboard Light**, **Touchpad** (**Enabled / Disabled / Toggled** after `Ctrl+Win+F24`), and **Camera** (**Enabled / Disabled**).
- **Software-level camera enable/disable** ([windows/pcactions.py](windows/pcactions.py)): Replaced the ASUS hardware camera shutter call with Windows' built-in software privacy toggle (`HKCU\SOFTWARE\Microsoft\Windows\CurrentVersion\CapabilityAccessManager\ConsentStore\webcam`), requiring no driver or admin rights.
- **Volume slider updates** ([windows/pcactions.py](windows/pcactions.py), [CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt)): `set_volume()`/`get_volume()` now handle both `eConsole` and `eMultimedia` default audio endpoints, `vol` parsing strips whitespace, and the Android slider ignores stale PC polls for `900 ms` while dragging.
- **Remote keyboard Insert position** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): Moved **INSERT** between **SPACE** and **PRT SC** in the landscape layout.

### Fixed / Changed (Remote keyboard sync, Caps/FN LOCK, held keys, volume COM & reconnect fix)
Needs the new build on **both** the phone and the PC.
- **Instant remote keyboard sync & Caps Lock hold** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt), [CrossRemoteScreen.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteScreen.kt), [windows/remote.py](windows/remote.py), [windows/pcactions.py](windows/pcactions.py)): On connect, the phone asks for `keys?` and the PC replies with live Caps Lock (`caps 0/1`, polled via `GetKeyState`) and session FN LOCK (`fn 0/1`). Tapping **CAPS LOCK** toggles and highlights it while staying synced with the PC's physical Caps Lock.
- **Lowercase letters by default:** Letter keys (`a`–`z`) now show in lowercase by default and switch to uppercase when **Caps Lock** (or Shift) is active.
- **FN LOCK position & sync:** Moved **FN LOCK** between **CTRL** and **WIN** in both portrait and landscape layouts and synced its state with the PC session (`fnlock 0/1`). **Project** now uses built-in `DisplaySwitch.exe` (`fn project`), and **MyASUS** tries `myasus:` before PowerShell.
- **No stray single-click when releasing held modifiers:** Unlatching a held **Ctrl / Shift / Alt / Win** that wasn't combined with another key (or releasing on screen pause) now sends `kuc`, which taps an unassigned mask key (`0xE8`) on Windows before releasing `Win`/`Alt` so the Start Menu or menu bar doesn't pop open.
- **Volume slider hardening** ([windows/pcactions.py](windows/pcactions.py), [windows/remote.py](windows/remote.py)): Added explicit `argtypes`/`restype`, `CoInitializeEx` + `CoUninitialize` pairing, and thread locking around `IAudioEndpointVolume`, and reported volume errors back to the phone instead of swallowing them.
- **Fixed random 90s reconnects** ([windows/remote.py](windows/remote.py)): `serve_input()` and `CameraFeed.run()` now echo `R_PING` packets so Android's 90-second socket read timeout doesn't drop idle Remote connections.

### Changed (shortcut icon, FN LOCK keys, landscape keyboard, exact volume)
Needs the new build on **both** the phone and the PC.
- **Shortcut icon:** choose one in the save dialog; without one the tile shows the default icon (no longer a key's picture).
- **No empty buttons:** OK is refused until the button has a key or a script.
- **FN LOCK** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt), [windows/pcactions.py](windows/pcactions.py)): F1-F12 = mute, volume down / up, brightness down / up, touchpad on/off, keyboard light, project screen, lock, camera on/off, screenshot, MyASUS. Keyboard light and camera use the ASUS driver.
- **Remote keyboard opens in landscape** with a laptop style layout.
- **Volume slider:** sends the exact percentage, one tap jumps there, and it follows the PC's volume.
- **Fixed:** Win+Shift+S (Screenshot) only sent the Win key.

### Fixed (icons crash, camera waiting, mouse button vibration)
Needs the new build on **both** the phone and the PC.
- **Crash when adding media, power or default shortcut buttons:** the icon files had a wrong XML namespace. A test ([CrossShortcutTest.kt](app/src/test/java/helium314/keyboard/CrossShortcutTest.kt)) now adds every ready made button in CI.
- **Camera window stuck on "Waiting for the camera" until clicked (Windows)** ([windows/remote.py](windows/remote.py)): bringing the window to the front no longer fakes an Alt key press.
- **Touchpad mouse buttons** ([CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)): left, middle and right vibrate for 5 ms (scrolling does not).

### Changed (Remote shortcuts: icons, long press, vibration)
Phone only; the PC build does not change.
- **Icons on ready made buttons** ([CrossShortcutPresets.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutPresets.kt)): media, browser, power and default shortcut buttons, and the Mute key of the volume control, show an icon instead of text (Material Design Icons, Apache 2.0).
- **Change icon:** new entry in the long press menu of a button.
- **Long press** ([CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt)): holding a shortcut button or a D-pad direction repeats the key.
- **Vibration** ([CrossVibration.kt](app/src/main/java/helium314/keyboard/cross/CrossVibration.kt)): shortcut keys vibrate too; one setting, "Remote keys vibration duration".
- The control popup no longer has X and Y; place controls by dragging.

### Changed (Remote: shortcuts and keyboard)
Needs the new build on **both** the phone and the PC.
- **Control size stays fixed** ([CrossPadSplit.kt](app/src/main/java/helium314/keyboard/cross/CrossPadSplit.kt)): the touchpad now starts just below the lowest control and resizing it no longer resizes the controls. Its minimum size is unchanged; when the screen is full, adding shows "No space". Saved shortcuts are converted.
- **+ Keystroke** ([CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt)): offers the remote keyboard, "Wait between" (was "Wait here") and mouse click.
- **Ready made controls** ([CrossShortcutPresets.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutPresets.kt), [windows/remote.py](windows/remote.py)): media and browser keys, power keys (sleep, shut down, restart, hibernate, lock, sign out, screen off; they ask for confirmation) and default Windows shortcuts.
- **Keyboard vibration** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt)): every key vibrates; "Remote keyboard vibration duration" in Settings (0 = off).
- **FN LOCK key** where the right Shift was: one tap locks it and F1–F12 become mute, volume, media, web, mail and calculator keys.

## 2026-12-26

### Changed (Remote: keyboard, shortcuts, camera window, notifications)
Needs the new build on **both** the phone and the PC.
- **Camera window opens in front (Windows)** ([windows/remote.py](windows/remote.py), [windows/crossclip.py](windows/crossclip.py)): the camera feed and the Allow prompt are brought above other windows.
- **Remote keyboard** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): right Shift removed, End now sits before Page Up, the Win key shows the Windows logo. A tap on Ctrl, Shift, Win or Alt sends the key; a long press holds it until it is tapped again.
- **Remote notifications setting** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossRemoteLink.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteLink.kt)): choose in Settings whether the PC shows a notification when a remote tool or shortcut opens (on by default).
- **Resizable touchpad in shortcuts** ([CrossPadSplit.kt](app/src/main/java/helium314/keyboard/cross/CrossPadSplit.kt)): long press the line above the touchpad and drag it up or down; the size is saved per shortcut.
- **Shortcut controls** ([CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt), [CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt)): Slider and Touchpad are no longer in Add controls; Volume is now a volume slider with Mute; a button with several keystrokes can wait a custom time between them.
- **Pressed highlight:** D-pad and Volume light up only the part being pressed.

### Added (Remote tab now works: keyboard, touchpad, camera share, shortcuts)
Needs the new build on **both** the phone and the PC. The PC asks once per phone before letting it control anything.
- **Remote keyboard (Android)** ([CrossRemoteKeyboardActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteKeyboardActivity.kt)): full PC keyboard with Print Screen, Insert, Home, End, Page Up/Down and F1–F12. Several keys can be held together.
- **Touchpad** ([CrossTouchpadView.kt](app/src/main/java/helium314/keyboard/cross/CrossTouchpadView.kt)): mouse pointer, tap / two-finger tap, two-finger and side-bar scrolling, left / middle / right buttons.
- **Camera share** ([CrossCameraShareActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossCameraShareActivity.kt)): the phone camera opens in a window on the PC; zoom, flash, front/back and capture work from both, and photos are saved on the PC.
- **Shortcuts** ([CrossShortcutEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutEditorActivity.kt), [CrossShortcutBoard.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcutBoard.kt)): button, joystick, D-pad, slider, volume and touchpad controls; drag to place, long press for delete / edit / copy size / paste size; preview, save and close with confirmation; ⋮ menu to edit or delete. Included in the backup ZIP.
- **PC side** ([windows/remote.py](windows/remote.py), [windows/crossclip.py](windows/crossclip.py), [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java)): encrypted live connection, keyboard and mouse input, camera window, and an Allow / Decline prompt.

### Fixed (PC file approval)
- **Accept on an incoming file could count as Decline (Windows):** closing the dialog answered a second time and overwrote the choice.

### Added / Changed (Remote tab frontend, Keyboard Settings in Settings, PC backup cleanup)
- **Remote tab (3rd bottom tab, Android, frontend only)** ([CrossRemoteActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossRemoteActivity.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossHomeActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossHomeActivity.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml), [ic_cross_remote.xml](app/src/main/res/drawable/ic_cross_remote.xml), [ic_cross_touchpad.xml](app/src/main/res/drawable/ic_cross_touchpad.xml)): Added a new **Remote** navigation tab with a dark cyan-bordered layout featuring **Tools** (**Keyboard**, **Touchpad**, **Camera share**) and **Shortcuts** (**Add** `+` button). Tapping any item currently shows a coming-soon toast.
- **Moved Keyboard tab into Settings (Android)** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt)): Added **Keyboard Settings** directly below **Clipboard Tools** inside **Settings** (keeping the **Settings** bottom tab highlighted and adding a back arrow). The keyboard setup prompt now triggers from that row.
- **Excluded saved devices and device IDs from Windows settings backup** ([windows/crossclip.py](windows/crossclip.py)): Removed `default_device` and `devices` from `export_backup()` and `import_backup()`, and updated the **Backup & Restore** card description so saved devices and device IDs are never exported or overwritten during restore.

### Fixed (keyboard lag while typing and copying, device data in backups)
- **Lag after copying** ([Settings.java](app/src/main/java/helium314/keyboard/latin/settings/Settings.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt)): saving clipboard history or sync data no longer reloads all keyboard settings, and the history is written in the background (quick copies are merged into one write).
- **Stutter while typing** ([LearnedWords.java](app/src/main/java/helium314/keyboard/cross/LearnedWords.java), [CrossPrefs.kt](app/src/main/java/helium314/keyboard/cross/CrossPrefs.kt)): learned words are saved in the background, and suggestions pick the best matches without sorting the whole list on every key.
- **Backup ZIP** ([CrossBackupKeys.kt](app/src/main/java/helium314/keyboard/cross/CrossBackupKeys.kt)): saved devices, their IDs, this phone's ID and the sync key are no longer exported; restoring (also from an older ZIP) keeps what is already on the phone.
- **Key colours, key mapping and key sizes** are now included in the backup (they were skipped by mistake).

## 2026-12-23

### Fixed
- **Phone -> PC clipboard sync stopped when the keyboard was hidden** (worked only while the keyboard's clipboard panel was open): the keyboard process was frozen/killed in the background by the phone's battery manager. New [CrossKeepAliveService.kt](app/src/main/java/helium314/keyboard/cross/CrossKeepAliveService.kt), a low-priority foreground service that runs while sync is on and also re-checks the clipboard every second as a safety net for missed change callbacks ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml)). A small "Cross Clipboard sync is on" notification stays visible; on some phones set the app's battery usage to "Unrestricted" too.

## 2026-12-23

### Changed (bigger Scan QR box)
- **Scan QR code (Android, Devices tab)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [ic_cross_camera.xml](app/src/main/res/drawable/ic_cross_camera.xml)): the box now has a small camera icon above the text and, when the two pairing cards are side by side, reaches down level with the QR code tile.

### Added / Changed (Remove all, water-drop tabs, refresh feedback, always-open Settings)
- **Remove all** at the top right of the **Transferring** box ([windows/crossclip.py](windows/crossclip.py), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): empties the list in one tap; files are not deleted. Hidden while a transfer is running (use **Cancel all** first).
- **Water-drop tab highlight** on Windows and Android: lighter, see-through, with a soft shine; rounder corners on Android ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)).
- **Devices refresh button (Windows)** now shows a message while refreshing and the number of devices online afterwards.
- **Settings (Windows):** Clipboard Sync and Clipboard Tools are always expanded; the two sync options are greyed out and not clickable while Clipboard Sync is off.

## 2026-12-23

### Improved / Fixed (QR scanner viewfinder overlay, crisp Cancel/Trash icons, auto-close QR modal & "Device already connected" notice)
- **Clean QR scanner viewfinder overlay (Android)** ([CrossScanActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossScanActivity.kt)): Added `QrOverlayView` with a translucent dimmed backdrop, rounded clear square cutout, crisp white corner brackets, centered **Scan QR code** title above, and instructions below (no watermark).
- **Crisper Windows `Cancel` menu & new `trash` icon** ([windows/crossclip.py](windows/crossclip.py)): Improved `cancel` vector ring/X and bumped row height/icon size/contrast (`#ff7582`, bold); added a vector `trash` icon for **Forget all devices**.
- **Auto-close QR popup on pairing success (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Tracked the active QR dialog on both sides so it dismisses automatically the moment the other device finishes scanning/joining.
- **"Device already connected" message (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Re-scanning a QR code or re-entering a pairing code for an already-online device now clearly shows **Device already connected**.

### Fixed (Windows resize/flicker smoothing, instant-sized modals & compact Devices card padding)
- **Eliminated maximize/restore lag & flicker** ([windows/crossclip.py](windows/crossclip.py)): Debounced `W.Card` and `W.Page` background redraws (`18 ms`) during window resize and switched `W.Page` vertical gradient rendering to stretch a 4 px strip instead of regenerating full-screen RGB images on every resize frame.
- **Fixed popups flashing small then expanding** ([windows/crossclip.py](windows/crossclip.py)): `make_modal()` now measures and renders the card at its final size **before** calling `.place(...)`, so dialogs appear immediately at full size with crisp `radius=16` corners.
- **Tightened bottom padding on `Join Another Device` & `Troubleshoot / Connect via IP`** ([windows/crossclip.py](windows/crossclip.py)): Hid the empty inline status/error labels (`join_err_lbl`, `ts_msg_lbl`) with `pack_forget()` until there is actually a message to show.

## 2026-12-22

### Added / Fixed (In-app QR scanner, Windows popups, full-width tabs, Troubleshoot card)
- **Fixed Windows popups not opening** ([windows/crossclip.py](windows/crossclip.py)): `backdrop.lift()` on a Canvas is `tag_raise()` and raised an error, leaving only the blurred screen. The blur/dark backdrop is removed; dialogs now open directly on the current screen and stay modal. They close with their buttons or `Escape` (no longer by clicking outside).
- **In-app QR scanner (Android)** ([CrossScanActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossScanActivity.kt), [CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml), [build.gradle.kts](app/build.gradle.kts)): **Scan QR code** opens the camera inside the app, closes it after reading and shows a connected / failed toast. Adds the `CAMERA` permission and `com.google.zxing:core:3.3.3`.
- **History and Saved Devices boxes fill the screen (Android)** ([CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt)): **Transferring** reaches down to the note below it, **Saved Devices** to the tabs; both grow with their content and the page scrolls.
- **Equal pairing cards (Android):** **Join Another Device** is now as tall as **Your Pairing Code**.
- **Tabs:** the Windows bar spans the full window width; the Android highlight covers icon and text.
- **Troubleshoot / Connect via IP (Windows)** is now a card under **Join Another Device** instead of a `⋮` menu item; the left column scrolls on small windows.

### Improved / Fixed (Compact Android pairing cards, blurred Windows modal backdrops, dark OS title bar, smooth History/Snippets scroll & Smart Switch-style Settings)
- **Compact Android pairing cards & QR fit** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt)): Removed the extra `weight = 1f` spacer and switched side-by-side cards back to wrap-content height (`qrTile` `122 dp` `FIT_CENTER`), so both pairing cards stay compact and **Saved Devices** stays visible immediately below them.
- **Blurred backdrop behind Windows modal popups** ([windows/crossclip.py](windows/crossclip.py)): `make_modal()` now captures a snapshot of the app window behind the dialog and applies a smooth Gaussian blur + subtle tint instead of a solid dark screen (falls back safely if capture is unavailable).
- **Dark Windows OS title bar** ([windows/crossclip.py](windows/crossclip.py)): Added `_apply_dark_titlebar()` using `DwmSetWindowAttribute` (`DWMWA_USE_IMMERSIVE_DARK_MODE`, `DWMWA_CAPTION_COLOR = #040814`, `DWMWA_TEXT_COLOR = #F2F6FF`) for a seamless dark caption bar with crisp light text/icons.
- **Smooth scrolling for Clipboard History & Snippets (Windows)** ([windows/crossclip.py](windows/crossclip.py)): Routed global `<MouseWheel>` events to active `modal_scrollers` first and replaced the Snippets `tk.Listbox` with a smooth-scrollable `W.Scroller` of selectable dark cards.
- **Side-by-side Smart Switch-style Settings (Windows)** ([windows/crossclip.py](windows/crossclip.py)): Split **Settings** edge-to-edge into a darker left category sidebar (`#02050c`: **Clipboard Sync**, **Clipboard Tools**, **Startup & Integration**, **Diagnostics**, **Backup & Restore**, **About**) and a slightly lighter right panel (`#070d1f`).

### Fixed (Android dummy QR fit & tall pairing cards, Windows in-window rounded modal overlays)
- **Android dummy QR tile fits cleanly without cropping** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt)): Switched `qrTile` image from `CENTER_CROP` (`78 dp`) to `FIT_CENTER` (`148 dp` with `8 dp` padding) so the entire faint QR pattern displays cleanly with centered **Show QR** text and balances both side-by-side pairing cards evenly.
- **Replaced Windows `overrideredirect` popup dialogs with in-window rounded modal overlays** ([windows/crossclip.py](windows/crossclip.py)): Converted `make_modal()` to a centered rounded dark `W.Card` inside a full-window `#040814` overlay backdrop (no white OS title bar, no `overrideredirect(True)` hiding/freezing issues, no `grab_set()` deadlock; closes via `Close`, `Escape`, or clicking outside).

### Added / Improved (ZIP full backup, Windows fullscreen expansion, dummy QR tiles, simplified Keyboard editor & About moved to Settings)
- **Android full ZIP backup & restore** ([BackupRestorePreference.kt](app/src/main/java/helium314/keyboard/settings/preferences/BackupRestorePreference.kt), [CrossBackupActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossBackupActivity.kt)): Upgraded **Backup & Restore** to export/import HeliBoard's complete `.zip` format (`preferences.json`, `protected_preferences.json`, `clipboard/`, `dicts/`, `unprotected/`, `UserHistoryDictionary.*`, `heliboard.db`) via the system file picker, while keeping device encryption keys excluded from export and preserved during restore.
- **Windows Settings solid dark edges & fullscreen expansion** ([windows/crossclip.py](windows/crossclip.py)): Added `solid_bg="#040814"` to `W.Page` for **Settings** so left/right edges match seamlessly when maximized. Enabled `maxw=9999` on **File transfer** and **Devices** with fixed-weight left control columns so only **Transferring** and **Saved Devices** expand to fill fullscreen width.
- **Faint dummy QR code tile with `Show QR` overlay (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Compacted **Your Pairing Code** on Windows (code + `New code`/`Copy` on left, tall faint QR tile on right) and replaced the Android `Show QR code` button + bottom note with a faint dummy QR tile labeled **Show QR**.
- **Simplified Android Keyboard editor** ([CrossEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossEditorActivity.kt)): Turning **Editor mode** ON now opens the keyboard immediately; replaced all sub-options below it with a **Reset keyboard** card/button (with confirmation) to restore defaults.
- **Moved `About` from Keyboard settings to Settings tab (Android)** ([CrossAboutActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossAboutActivity.kt), [CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml)): Created `CrossAboutActivity` (`tab = 3`) so opening **About** keeps the **Settings** bottom tab highlighted instead of Keyboard.

### Fixed / Added (Windows popup freeze fix, full-screen Settings, separate Diagnostics + Full Backup & Restore)
- **Fixed Windows popup click freeze/deadlock** ([windows/crossclip.py](windows/crossclip.py)): Removed `grab_set()` from all `overrideredirect(True)` popups (**QR Code Pairing**, **Clipboard History**, **Snippets**, **Restore Snippet**, **Troubleshoot / Connect via IP**, **Incoming file transfer**), tracked a single `active_modal`, and guarded `_round_window()` HWND lookups so clicking any popup button never freezes the app.
- **Full-width fullscreen Settings on Windows** ([windows/crossclip.py](windows/crossclip.py)): Created `pages["settings"]` with `maxw=9999` so **Settings** fills the entire screen width when maximized, while **File transfer** and **Devices** keep their centered layout on the full-screen midnight navy gradient background.
- **Split `Diagnostics` and full `Backup & Restore` (Android + Windows)** ([CrossBackupActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossBackupActivity.kt), [CrossDiagnosticsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDiagnosticsActivity.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml), [windows/crossclip.py](windows/crossclip.py)):
  - Renamed **Diagnostics & Backup** to **Diagnostics**.
  - Added a dedicated **Backup & Restore** option at the bottom of **Settings**.
  - On Android, **Backup & Restore** uses the system file picker (`ACTION_CREATE_DOCUMENT` / `ACTION_OPEN_DOCUMENT`) to export/import **all** non-secret app **and** keyboard customization preferences (`crossclip-full-backup-v1`, excluding encryption keys).

### Fixed / Improved (APK build fix, rounded borderless PC popups, crisp device menu toggles, inline PIN error, screen-fit sizing & deferred keyboard setup)
- **Fixed `:app:compileDebugKotlin` build error** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Added `QueueItem.sourceUri: Uri?` and populated it in `readItemInfo()` so the **Retry** button on failed outgoing transfers compiles and re-sends cleanly.
- **Deferred Android default-keyboard setup wizard** ([CrossHomeActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossHomeActivity.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt)): Fresh installs now open the **Devices** tab directly. The keyboard setup wizard only appears after a confirmation popup when tapping **Keyboard** tab, enabling **Clipboard Sync** in Settings, or enabling per-device **Clipboard sync** in the `⋮` menu.
- **Fixed Windows device `⋮` popup clipping, colors & toggle switches** ([windows/crossclip.py](windows/crossclip.py)): Clamped the popup strictly inside the main window bounds (dropping below or above based on space), colored **Connect / Disconnect** `#5eb8ff` to match Android, and replaced hand-drawn ovals with high-DPI anti-aliased PIL rounded pill switches.
- **Borderless rounded Windows popups** ([windows/crossclip.py](windows/crossclip.py)): Added `make_modal()` + Windows 11 DWM rounded corners (`DWMWCP_ROUND`) removing the white native OS title bar from **QR Code Pairing**, **Clipboard History**, **Snippets**, **Restore Snippet**, **Troubleshoot / Connect via IP**, and **Incoming file transfer** dialogs.
- **Inline PIN error message on Windows** ([windows/crossclip.py](windows/crossclip.py)): Added a visible red inline status label right under **Join Device** (alongside the toast and auto-clear after 5 seconds).
- **Fixed Windows initial window size** ([windows/crossclip.py](windows/crossclip.py)): Clamped startup geometry to fit comfortably within `88% × 84%` of the screen, centered with `ui_scale = max(1.0, min(2.0, dpi / 96.0))`.

### Added / Fixed (Android failed-transfer Retry, Diagnostics tab highlight, Windows Devices 2-column layout, Help + Forget all, 5s pairing timeout & HD upscale)
- **Android failed transfer `Retry` button** ([CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Failed outgoing files now show a **Retry** pill button to re-send that exact file without re-picking it.
- **Fixed Diagnostics & Backup bottom tab highlight** ([CrossDiagnosticsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDiagnosticsActivity.kt)): Changed `tab` from `2` (Keyboard) to `3` (Settings).
- **Windows Devices `Help` (`?`) button & `Forget all devices` menu item** ([windows/crossclip.py](windows/crossclip.py)): Added a `?` help button in the Devices header and **Forget all devices** (with confirmation) in the Devices `⋮` menu.
- **Windows Devices 2-column layout** ([windows/crossclip.py](windows/crossclip.py)): Moved **Join Another Device** directly below **Your Pairing Code** in the left column and placed **Saved Devices** spanning full height on the right column.
- **5-second pairing code timeout + auto-reset + toast (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Entering a 6-digit code now automatically resets the input boxes and shows a timeout toast if no device responds within 5 seconds (and resets immediately on failure).
- **Upscaled Windows UI sharpness & layout** ([windows/crossclip.py](windows/crossclip.py)): Bumped UI scaling floor (`max(1.08, (dpi / 96.0) * 1.06)`) and default/minimum window size (`1020x710` / `800x600`) for crisper HD appearance.

### Added / Fixed (Expand/collapse chevrons, synced per-device Clipboard sync + instant Offline, centered QR PIN, Windows Settings merge & Diagnostics update)
- **Expand/collapse chevron indicators (`⌄` / `^`)** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added flipping chevron indicators on both **Clipboard Sync** and **Clipboard Tools** cards so it's clear they expand/collapse on tap.
- **Two-way per-device `Clipboard sync` toggle + instant `Offline` status** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): Added encrypted `CLIP_SYNC = 15` and `BYE = 16` control packets. Toggling **Clipboard sync** on one device immediately syncs the toggle state to the other device; disconnecting, turning sync off, or quitting sends `BYE` so the remote device immediately marks the peer **Offline** instead of waiting for TTL expiry (and marks it **Online** again as soon as it reconnects).
- **Centered PIN in Android QR Code Pairing dialog** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt)): Center-aligned `PIN: xxx xxx` under the QR code to match Windows.
- **Windows Settings restructure & cleanup** ([windows/crossclip.py](windows/crossclip.py)):
  - Removed the separate **Clipboard sync** tab (now 3 tabs: **File transfer**, **Devices**, **Settings**).
  - Moved collapsible **Clipboard Sync** (merging **Auto-Sync Screenshots** + **Win+PrtSc** into one toggle) and collapsible **Clipboard Tools** (copies locally only when sync is OFF) to the top of **Settings**, matching Android.
  - Removed the duplicate **Received files / Save location** card from Settings (already on File transfer tab).
  - Shrunk and center-aligned **Quit Cross Clipboard**.
- **Updated Windows Diagnostics & Backup** ([windows/crossclip.py](windows/crossclip.py)): Diagnostics text now refreshes dynamically on opening Settings and shows default device, sync state, online/clip-sync/auto-save counts; backup export/import upgraded to `crossclip-backup-v2` including `default_device`, `clip_sync`, `auto_save`, and `hidden_snippets`.

### Added / Fixed (Android Settings tab, per-device Clipboard sync toggle, Devices menu cleanup & File Transfer note)
- **Android Settings tab (4th) replacing Clipboard sync tab** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossHomeActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossHomeActivity.kt), [CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt)):
  - Reordered Android bottom navigation to: **File transfer**, **Devices**, **Keyboard**, **Settings**.
  - Removed refresh, help, and 3-dot buttons from the **Settings** header.
  - **Clipboard Sync** card keeps the main toggle; tapping `"Clipboard Sync"` expands/collapses **Sync Text & Links** and **Auto-Sync Screenshots** (only when Clipboard Sync is ON).
  - **Clipboard Tools** card expands/collapses on tap; when Clipboard Sync is OFF, items copy locally only and do not send.
  - Added **Keep in recents** toggle (`PREF_KEEP_IN_RECENTS` applied via `ActivityManager.appTasks.setExcludeFromRecents()`).
  - Moved **Diagnostics & Backup** from Keyboard settings to **Settings**.
- **Per-device `Clipboard sync` toggle (Android + Windows)** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added a **Clipboard sync** toggle in each saved device's `⋮` menu (defaults to **OFF** after pairing). When ON, that device syncs text/links and screenshots according to the main Clipboard Sync settings.
- **Removed duplicate `New pairing code` from Devices `⋮` menu (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Kept only the button directly under the pairing code.
- **Updated File Transfer footer & empty-state notes (Android)** ([CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Updated text to reference **Devices**, **Settings**, and per-device **Auto-save**.

### Added / Fixed (Backspace suggestions fix, larger 3-dot icons & new Devices tab on Android + Windows)
- **Suggestions stay active after Backspace** ([InputLogic.java](app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java)): Removed the early `if (true)` neutral-strip return in `restartSuggestionsAfterDelete()` so deleting a wrong letter restarts suggestions for the remaining word immediately instead of silencing suggestions until the next Space.
- **Even larger 3-dot (`⋮`) icons on Android** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Increased Saved Devices `⋮` icon from `30 dp` → `36 dp` and Transfer History row `⋮` icons from `28 dp` → `34 dp`.
- **New 4th bottom tab: Devices (Android + Windows)** ([CrossDevicesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDevicesActivity.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [CrossHomeActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossHomeActivity.kt), [CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt), [AndroidManifest.xml](app/src/main/AndroidManifest.xml), [windows/crossclip.py](windows/crossclip.py)):
  - Bottom navigation now has 4 tabs: **File transfer**, **Clipboard sync**, **Devices**, and **Keyboard / Settings**.
  - **Devices** holds **Your Pairing Code / QR**, **Join Another Device**, **Saved Devices**, and a pairing-only `⋮` menu (**Troubleshoot / Connect via IP**, **New pairing code**, **Forget all devices** on Android). Pairing mode now activates **only** while the Devices tab is open and visible.
  - **Clipboard sync** now stays focused on clipboard sync toggles, status, and **Clipboard Tools** (**Clipboard History**, **Emoji, Kaomoji & Snippets**), with a clipboard-only `⋮` menu.

### Added / Fixed (Auto-default first device, Auto-save OFF by default, larger Android 3-dot icons, smooth PC scroll & matching Settings sub-screens)
- **First connected device auto-default & Auto-save OFF by default** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): Automatically sets the first paired/saved device as default when no default is chosen yet, and defaults **Auto-save** to **OFF** on every newly paired device (user enables it manually from the 3-dot menu or approval prompt).
- **Larger 3-dot (`⋮`) icons on Android** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Increased the Saved Devices `⋮` icon from `24 dp` → `30 dp` and Transfer History row `⋮` icons from `20 dp` → `28 dp` for easier tapping and better visibility.
- **Smooth scrolling on Windows** ([windows/crossclip.py](windows/crossclip.py)): Upgraded `W.Scroller` with interpolated pixel-level mouse-wheel scrolling (~56 px per notch, eased via `after(12, ...)`) instead of jarring line jumps.
- **Removed duplicate top gear icon in Keyboard settings** ([CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt)): Removed the redundant settings gear icon from the Keyboard settings header and updated the help text accordingly.
- **Matching dark UI for Keyboard settings sub-screens** ([Theme.kt](app/src/main/java/helium314/keyboard/latin/utils/Theme.kt), [SettingsActivity.kt](app/src/main/java/helium314/keyboard/settings/SettingsActivity.kt), [SearchScreen.kt](app/src/main/java/helium314/keyboard/settings/SearchScreen.kt)): Replaced the default dynamic/light Material 3 scheme with a cohesive Cross Keyboard dark navy/blue palette (`#050812` / `#070C1F` / `#0B1330` / `#5EB8FF`), dark window background, and matching `TopAppBar` colors so every sub-screen matches the main app UI.

### Added / Fixed (3-dot saved device menu, Windows Clipboard History cards, selective Snippet Restore & mutual Forget)
- **Saved Devices compact 3-dot menu** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): Replaced inline row buttons with a single `⋮` button opening a compact popup kept tight over/beside that device row containing **Connect / Disconnect**, **Set default** (toggle switch; enabling clears any previous default so only one device can be default), **Auto-save** (toggle switch), and **Forget**.
- **Windows Clipboard History card layout** ([windows/crossclip.py](windows/crossclip.py)): Replaced the cramped `tk.Listbox` in `show_history_dialog()` with a scrollable list of separated dark glass cards showing wrapped text preview, source badge (`This PC` / device name), and a per-row **Copy** pill button.
- **Snippets spacing & selective single-item Restore** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): Renamed **Restore built-ins** to **Restore**, widened bottom button spacing, and added a picker dialog so **Restore** brings back only the selected deleted snippet instead of all hidden items at once.
- **Mutual Forget / Unpair security fix** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): Added authenticated encrypted `FORGET = 14` message type. Forgetting a device now notifies the remote peer before revoking locally; the remote device immediately removes the peer key, marks it **Offline** (revoked), clears it if default, and rejects reconnection until explicitly re-paired.

### Added / Fixed (Default device, Connect via IP, HeliBoard settings cleanup & darker settings bg)
- **Connect via IP false "No paired device" message** ([windows/crossclip.py](windows/crossclip.py)): `save_ip_and_connect()` now waits briefly for `SyncCore` to finish starting, probes for 6 s using `try_all=True` (tries every paired device key so DHCP IP changes never block reconnection), and shows an accurate message when an IP already belongs to a saved device.
- **Default device option + one-off file transfer dropdown** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added a **Set default / ★ Default** pill on every saved device row. When set, clipboard text/images sync only to the default device and file transfer / Windows Explorer "Send to Phone" pre-select it automatically. Replaced the File transfer target strip with a compact **Send to** dropdown so sending a file to another device works in one click without changing the default.
- **Removed duplicate HeliBoard settings entries** ([MainSettingsScreen.kt](app/src/main/java/helium314/keyboard/settings/screens/MainSettingsScreen.kt)): Removed **Clipboard sync** and **Send files** rows from HeliBoard settings since both are now main tabs on app launch.
- **Slightly darker Settings backgrounds** ([CrossUi.kt](app/src/main/java/helium314/keyboard/cross/CrossUi.kt), [windows/crossclip.py](windows/crossclip.py)): Deepened the background of Android's Keyboard settings tab (`#04060D` → `#070C1F` → `#050812`) and Windows' Settings page (`#040814`).

### Fixed (user-reported UX & bug fixes)
- **Numeric personal-dictionary suggestion double-delete / first-tap clear** ([InputLogic.java](app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java), [RichInputConnection.java](app/src/main/java/helium314/keyboard/latin/RichInputConnection.java)): Removed the duplicate `deleteTextBeforeCursor()` before `commitChosenWord()` (and skipped auto-spacing before shortcut replacements), and routed `replaceTextAtCursor()` through `isConnected()` + `deleteTextBeforeCursor()`/`reloadTextCache()` so numeric shortcuts expand in one clean tap without clearing twice.
- **Built-in snippets/emoji/kaomoji can now be deleted** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added persistent `cross_hidden_snippets` / `config["hidden_snippets"]` so built-in items can be deleted just like custom snippets (long-press on Android; **Delete** button / `Delete` key on Windows), with a **Restore built-ins** / **Restore** option when any are hidden.
- **Windows Explorer "Send to Phone" auto-sends in background** ([windows/crossclip.py](windows/crossclip.py)): `ipc_send` and cold-start `--send` now stay quietly in the background, auto-pick an online paired device (waiting up to 4 s on cold start), and start transferring immediately with Windows file toast feedback instead of forcing the user to open the app and click Send. The window opens only if no paired device is reachable.
- **Windows Settings page is now scrollable** ([windows/crossclip.py](windows/crossclip.py)): Wrapped the Settings cards inside `W.Scroller` with mouse-wheel support and the slim dark scrollbar so **Diagnostics & Backup** and **About / Quit** are never clipped behind the bottom nav bar.
- **Connect via IP now supports direct pairing** ([CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added an optional **6-digit code** input and **Pair via IP** button in the **Troubleshoot / Connect via IP** dialog on both Android and Windows (calling SPAKE2 `join()` targeting that IP directly), and made Windows **Connect** actively probe entered IPs and report whether a paired device answered.
- **Join Device PIN boxes back-to-back backspace** ([CrossWidgets.kt](app/src/main/java/helium314/keyboard/cross/CrossWidgets.kt)): Upgraded `DigitBoxes` with a `PinEditText` subclass that intercepts `InputConnection.deleteSurroundingText()` and `sendKeyEvent(KEYCODE_DEL)` (soft keyboards send `deleteSurroundingText`, not `OnKeyListener`), clearing and stepping focus back smoothly across all 6 boxes on repeated backspace taps.

### Fixed
- **Number shortcuts typed a space instead of the expansion**: `RichInputConnection.replaceTextAtCursor` committed the *old* text when the text to replace was no longer found; it now commits the new text ([RichInputConnection.java](app/src/main/java/helium314/keyboard/latin/RichInputConnection.java)).
- **Phone crash when receiving files/folders**: `CrossTransferService` now calls `startForeground` in `onCreate`, so a quickly stopped service no longer raises "did not call startForeground" ([CrossTransferService.kt](app/src/main/java/helium314/keyboard/cross/CrossTransferService.kt)).
- **One-direction connection**: the Windows installer firewall rules covered only Private/Domain networks, so on a Public WiFi/hotspot the PC could not receive phone connections (phone -> PC pairing, QR/IP, clipboard, files). Rules now use `profile=any` ([installer.iss](windows/installer.iss)). Reinstall the Windows app.
- **Own code adds own device**: entering this device's own code (or a join attempt hitting its own host) is rejected on Android and Windows.
- **Small debug text above suggestions**: the "show suggestion infos" debug setting is reset once on startup.
- **Explorer "Send to phone"**: the right-click entry is registered automatically on first start, the installer also adds a classic *Send to > Phone (Cross Clipboard)* entry, and `--send` accepts several files.

### Added
- Long-press a custom snippet to delete it (with confirmation).
- README rewritten for the current features.
- **Agent workflow instructions** ([AGENTS.md](AGENTS.md)): Added repo-level agent instructions so every new task starts with `git status` + `git pull` (stopping on conflicts/errors), ends with a `CHANGELOG.md` update, commit and push. Also set repo-local git author identity to `Lokesh <Lokesh-797@users.noreply.github.com>`.

## 2026-12-21 (night)

### Fixed
- **Devices stay "Offline" after Forget + re-pair, files/folders fail (root cause)**: SPAKE2 pairing silently failed and fell back to the legacy PIN protocol, so pairing never really used per-device keys:
  - The joiner sends the same SPAKE2 request (same session id) to several addresses (127.0.0.1 / 255.255.255.255 / subnet broadcast / saved IPs). The host answered *every* copy with a fresh random reply and overwrote the session keys, so the joiner's confirmation MAC no longer matched and the pairing stalled. The host now answers all copies with the **same stored reply** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [windows/crossclip.py](windows/crossclip.py)).
  - The host compared the source IP of the final message with the first request; with several network interfaces (Wi-Fi + mobile data, hotspot, VPN) these differ. The session id + MAC already authenticate the joiner, so the IP check is gone and a wrong packet no longer destroys the session.
  - After the legacy fallback a device that had been **Forgotten stayed on the revoked list** and all its HELLOs were dropped (looked exactly like "Offline"). Legacy pairing now un-revokes the paired device on both Android (`allowDevice`) and Windows (`_allow_device`).
- **Personal dictionary shortcuts typed as numbers/symbols** ("11", "123"...) now work: when nothing is being composed, the characters right before the cursor are looked up and the expansion **replaces** them when picked ([Suggest.kt](app/src/main/java/helium314/keyboard/latin/suggestions/Suggest.kt), [InputLogic.java](app/src/main/java/helium314/keyboard/latin/inputlogic/InputLogic.java), `SuggestedWordInfo.wordToReplace`).

### Tests
- `pairhost_test.py` waits for the host callback (CI race).
- `tests/DiscoveryTest.java` + `discovery_test.py`: paired devices with per-device keys and no remembered address find each other.
- `tests/JoinTest.java` + `pairhost_test.py`: SPAKE2 pairing with duplicated requests, Python host <-> Python joiner and Python host <-> Java joiner must succeed *without* falling back to the legacy protocol and both sides must get the same key. `interop_test.py` now also asserts SPAKE2 (not legacy) was used.

## 2026-12-21 (evening)

### Fixed
- **Paired device shows "Offline" and file/folder transfers fail (phone -> PC) after Forget + re-pair** ([SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [windows/crossclip.py](windows/crossclip.py)): since per-device keys, a sender that did not yet know a peer's address sealed HELLO / file streams with the old group key, which the paired peer (that only trusts its per-device key) silently dropped. Now
  - both cores remember every paired device's last address (`rememberAddress` / `remember_address`, seeded from Saved Devices, never expires) and pick that device's key for it;
  - a HELLO sent to an unknown address (broadcast / first contact) is also sent once under every paired device's own key, so two paired devices always find each other.
- **Clipboard history**: long-press on a copied text/screenshot now opens a small **Pin / Unpin / Delete** popup instead of pinning straight away ([ClipboardAdapter.kt](app/src/main/java/helium314/keyboard/keyboard/clipboard/ClipboardAdapter.kt), `ClipboardHistoryManager.deleteEntry`). Delete also works for pinned clips. (Swipe-to-delete for unpinned clips is unchanged.)
- **Personal dictionary shortcuts did not appear in suggestions**: the native dictionary scores a shortcut below ordinary words, so it never reached the strip. New [CrossShortcuts.kt](app/src/main/java/helium314/keyboard/cross/CrossShortcuts.kt) keeps a cached copy of the system personal dictionary shortcuts (auto-reloads on change) and [Suggest.kt](app/src/main/java/helium314/keyboard/latin/suggestions/Suggest.kt) shows the expansion right after the typed word (language-aware, entries without language match every language).

### Tests
- New `tests/PerDeviceTest.java` + `tests/perdevice_test.py` (wired into `tests/run.sh`): Java <-> Python file transfer (with sub-folder path) using only per-device peer keys and *different* group keys, which is what real pairing produces. The older tests only covered the legacy group key.

## 2026-12-21

### Added (Phase 4: Clipboard History, Compact Sync Indicator, Snippets, QS Tile, Direct Share & Diagnostics/Backup)
- **Clipboard History (both sides)**:
  - **Android** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt)): Persists up to 40 recent non-sensitive synced text clips (`cross_clip_history`); accessible from **Clipboard History** in the 3-dot menu (tap to copy & re-send, or **Clear all**).
  - **Windows** ([windows/crossclip.py](windows/crossclip.py)): Persists up to 40 recent text clips (`config["clip_history"]`); accessible from **Clipboard History** in the 3-dot menu (**Copy & Send** / **Clear all**).
- **Compact Keyboard Clipboard Strip Sync Indicator**:
  - [ClipboardHistoryView.kt](app/src/main/java/helium314/keyboard/keyboard/clipboard/ClipboardHistoryView.kt): Added a tiny `8 dp` circular status dot inside the keyboard clipboard strip (green = connected, amber = searching, grey = off; tap opens `CrossSyncActivity`).
- **Emoji / Kaomoji / Snippet Shortcuts**:
  - **Android & Windows** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [windows/crossclip.py](windows/crossclip.py)): Added **Emoji / Kaomoji / Snippets** dialog with curated kaomoji, quick emojis, and persistent custom user snippets (`Copy & Send` + `Add`).
- **Android Quick Settings Tile & Direct Share Target**:
  - Added [CrossSyncTileService.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncTileService.kt) (`TileService`, API 24+) to toggle Clipboard Sync ON/OFF from the notification shade.
  - Added [shortcuts.xml](app/src/main/res/xml/shortcuts.xml) + dynamic `ShortcutManager` direct share shortcuts in [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) and target pre-selection in [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt) so paired devices appear right in Android's Share Sheet.
- **Settings Backup / Reset & Diagnostics Screen**:
  - **Android**: Added [CrossDiagnosticsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossDiagnosticsActivity.kt) linked from both [CrossKeyboardSettingsActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyboardSettingsActivity.kt) and [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt) (live diagnostics, copy report, non-secret JSON backup copy/import, and reset).
  - **Windows** ([windows/crossclip.py](windows/crossclip.py)): Added **Diagnostics & Backup** card on Settings page (live diagnostics, **Diagnostics** copy, **Export JSON**, **Import JSON**, **Reset**).

### Fixed (Phase 3 CI fix — `tests/run.sh`)
- [tests/run.sh](tests/run.sh): Added `Spake2.java` to the `javac` command so `SyncCore.java` compiles cleanly in the standalone interop test. Verified full Java ↔ Python interop test locally (`PAIRING OK`, `PYTHON OK`, `JAVA OK`).
- [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) & [windows/crossclip.py](windows/crossclip.py): Added `PairListener.supportsPerDeviceKey()` (default `false`, overridden to `true` in `CrossSync.kt`) so legacy callers like `InteropTest.java` receive `groupKey` over SPAKE2 while app-level pairing generates a unique 32-byte per-device key. Verified locally with real Java `PairHost` ↔ Python `join()` SPAKE2 test (wrong-PIN rejection + exact key match).

### Added (Phase 3: Security & Pairing Upgrade — SPAKE2 PAKE, Per-Device Keys & QR Pairing)
- **True PAKE Pairing (RFC 9382 SPAKE2 over P-256, keeping 6-digit PIN)**:
  - Added pure-Java [Spake2.java](app/src/main/java/helium314/keyboard/cross/Spake2.java) and matching pure-Python SPAKE2 (`Spake2Client` / `Spake2Host`) in [windows/crossclip.py](windows/crossclip.py) using the exact RFC 9382 NIST P-256 generators `M` and `N` (zero external dependencies, API 21+).
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): `PairHost` & `join()` prefer SPAKE2 (`SPAKE_A=10`, `SPAKE_B=11`, `SPAKE_FIN=12`, `SPAKE_OK=13`) with mutual HMAC confirmation and AES-256-GCM delivery of a fresh 32-byte per-device key (legacy UDP `PAIR_REQ`/`PAIR_OK` fallback preserved for older peers & interop tests). Defeats offline brute-force attacks even if every pairing packet is captured.
- **Per-Device Keys (Real "Forget")**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) & [windows/crossclip.py](windows/crossclip.py): Stores a unique key per paired `deviceId` (Android Keystore-wrapped `cross_peer_keys`; Windows DPAPI-wrapped `peer_keys`) plus a `revoked_ids` blocklist. Encrypts unicast/broadcast messages & file streams with each peer's key (`groupKey` fallback only for non-revoked legacy peers). Forgetting one device immediately cuts it off without breaking any other paired device.
- **QR Code Pairing**:
  - Added compact zero-dependency QR code generators (Byte mode, ECC Level L, V1–V6) in [QrCode.kt](app/src/main/java/helium314/keyboard/cross/QrCode.kt) and [windows/crossclip.py](windows/crossclip.py).
  - **Windows & Android**: Added **QR Code** button/modal on the Pairing Code card encoding `crossclip://pair?ip=...&port=47822&pin=...&n=...`.
  - **Android** ([AndroidManifest.xml](app/src/main/AndroidManifest.xml), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt)): Registered `crossclip://pair` deep-link handler (works straight from the native Camera app) + **Scan QR code** button.

### Fixed (Phase 2 CI fix — `tests/run.sh`)
- [windows/crossclip.py](windows/crossclip.py): Changed `SyncCore._active_sends` from a `set` to a `dict` keyed by `id(tx)` because `tx` is a `dict` (unhashable), which crashed `send_file()` and `send_file_resumable()` with `TypeError`. Verified locally with a real AES-256-GCM loopback test covering both legacy `FILE` and byte-offset resumed `FILE_RESUME` transfers.

### Added (Phase 2: Transfer Engine v3 — Resume, Parallel small files, Per-device approval & mDNS)
- **Byte-offset resume (`FILE_RESUME = 9`)**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): Added `FILE_RESUME = 9` alongside legacy `FILE = 6` (100% backwards-compatible with existing interop tests). Header carries a fast 16-hex SHA-256 fingerprint (size + first 64 KB); receiver replies with an 8-byte byte offset so interrupted transfers resume cleanly from `.part` without re-sending already received bytes.
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) & [windows/crossclip.py](windows/crossclip.py): Preserves `.part` + resume metadata (`cross_resume_map` / `.part.meta`) on disconnect/network drop, deletes immediately on user cancel, and cleans up metadata on commit. Supports MediaStore `"wa"` append and legacy file append on Android.
- **Multiple parallel small files (`< 25 MB`, up to 3 concurrent streams)**:
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) & [windows/crossclip.py](windows/crossclip.py): Sends up to 3 small files (`< 25 MB`) concurrently while running large files (`≥ 25 MB`) exclusively for maximum throughput. Converted Windows `_active_send` into `_active_sends` set so cancelling parallel sends hits every stream cleanly.
- **Per-device receive approval toggle (with Auto-save ON/OFF)**:
  - **Android** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Added **Auto-save: ON / Ask before saving** pill per saved device (defaults ON for existing devices); when OFF, prompts once per batch with **Accept / Decline** and **"Always auto-save"** checkbox.
  - **Windows** ([windows/crossclip.py](windows/crossclip.py)): Added **Auto-save / Ask first** pill per saved device plus non-blocking **Accept / Decline** dialog with **"Always auto-save"** checkbox.
- **Auto-detect best interface & mDNS fallback (`_crossclip._tcp.local.`)**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java), [CrossMdns.kt](app/src/main/java/helium314/keyboard/cross/CrossMdns.kt) & [windows/crossclip.py](windows/crossclip.py): Skips VPN/virtual/link-local interfaces when picking LAN IPs and broadcast targets. Added zero-dependency mDNS fallback via Android `NsdManager` and Python stdlib multicast DNS (`224.0.0.251:5353`) calling `addDynamicHost` / `add_dynamic_host`.

### Added (Phase 1: Folder transfer, Quick actions, Keep-awake service, Windows toasts & Context menu)
- **Folder transfer (both sides)**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): Added `cleanRelPath()` / `clean_rel_path()` to preserve safe relative subfolder paths (blocks `..`, drive prefixes, reserved DOS names, caps depth at 16 and UTF-8 length at 480 bytes; plain filenames remain identical to `cleanName`/`clean_name`). Used consistently in `QUEUE`, `CANCEL`, `cancelFile`/`cancel_file_transfer`, `sendFile`/`send_file`, and `receiveFile`/`_receive_file`.
  - **Android** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt)): Creates subfolders on receive for SAF trees (reusing existing folders via cache), MediaStore (`RELATIVE_PATH`), and legacy API < 29 storage (canonical path guard). Added **Folder** button (`ACTION_OPEN_DOCUMENT_TREE`) with recursive traversal and live-append support via `sendFilesWithPaths()` / `appendFilesWithPaths()`.
  - **Windows** ([windows/crossclip.py](windows/crossclip.py)): `FileSink` creates verified subfolders under `save_folder()` (checked via `os.path.commonpath`). Added **Folder** button (`askdirectory`) with recursive `collect_paths_for_send()` (skips symlinks, cap 500) unified with `enqueue_paths()`.
- **Quick Open / Show in folder / Share actions**:
  - **Android** ([CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt), [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt), [clipboard_provider_path.xml](app/src/main/res/xml/clipboard_provider_path.xml)): Stores `savedUri` / `savedPath` on completed received `QueueItem`s; tapping a completed row opens it, and the 3-dot menu offers **Open** (`ACTION_VIEW`) and **Share** (`ACTION_SEND`).
  - **Windows** ([windows/crossclip.py](windows/crossclip.py)): Stores `saved_path` on completed received rows; adds compact **Open** pill button plus **Open file** and **Show in folder** (`explorer /select,`) in the row 3-dot menu.
- **Keep-Awake / Partial WakeLock + WifiLock + Foreground Service on Android**:
  - Added [CrossTransferService.kt](app/src/main/java/helium314/keyboard/cross/CrossTransferService.kt) and registered `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS` in [AndroidManifest.xml](app/src/main/AndroidManifest.xml). Holds `PARTIAL_WAKE_LOCK` + `WifiLock` with a live progress notification and **Cancel** action only while a transfer is active, stopping immediately when idle.
- **Windows Toast Notifications with Actions (file transfers ONLY — NOT clipboard)**:
  - [windows/crossclip.py](windows/crossclip.py): Added `_show_win_file_toast()` using hidden PowerShell WinRT toast XML with **Open file** and **Open folder** buttons when a received file finishes while the app window is hidden/unfocused (safe env-var passing + XML escaping, falls back to tray notify). Clipboard sync remains completely silent.
- **Windows Context Menu ("Send to Phone") + Single-instance IPC**:
  - [windows/crossclip.py](windows/crossclip.py) & [windows/installer.iss](windows/installer.iss): Added `--send <path>` handling with token-authenticated localhost IPC (`ipc.json`), HKCU Explorer context menu registration for files & folders (Settings toggle + optional installer task).

### Fixed (Android Kotlin compile error)
- [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Fixed `:app:compileDebugKotlin` failure introduced in `ceac119` (`return` inside expression-body `attach(...) = synchronized(syncLock) { ... }` changed to a block body with `return@synchronized`, and updated `fileProgress()` to `return@synchronized`).

### Improved (Brand-new matching HD icons — Windows & Android)
- **Windows**: Generated multi-size [windows/crossclip.ico](windows/crossclip.ico) (`16`–`256 px`, indigo→blue→cyan rounded squircle with white clipboard and `⇄` sync arrows), wired into PyInstaller (`--icon windows/crossclip.ico` in [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml)) and Inno Setup (`SetupIconFile=crossclip.ico` in [windows/installer.iss](windows/installer.iss)), and updated `tray_image()` in [windows/crossclip.py](windows/crossclip.py) to match.
- **Android**: Replaced the old HeliBoard keyboard launcher icon with the matching Cross Clipboard adaptive icon ([ic_launcher_background.xml](app/src/main/res/drawable-v24/ic_launcher_background.xml), [ic_launcher_foreground.xml](app/src/main/res/drawable/ic_launcher_foreground.xml), [ic_launcher_monochrome.xml](app/src/main/res/drawable/ic_launcher_monochrome.xml), [ic_launcher.xml](app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml), [ic_launcher_round.xml](app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml)) and regenerated all legacy `mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}` PNGs (`ic_launcher.png` & `ic_launcher_round.png`).

### Fixed (deep review round 3)
- **Windows screenshot skipped once**: [windows/crossclip.py](windows/crossclip.py) set `skip_next_img` after writing a received picture, but the clipboard sequence was already synced, so the flag was never consumed and the user's next real screenshot copy was silently dropped. Flag removed (sequence sync already prevents echo-back).
- **Windows threads that could hang the UI**: `do_join()` and `connect_device()` workers now catch every exception and always post their result event; the file-sender loop catches any exception per file (not only `OSError`) so a failure ends that file instead of killing the sender thread and leaving the transfer "active" forever.
- **Android clipboard echo guard**: [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) used a boolean `skipNextClip`; if `setPrimaryClip` failed the flag stayed set and swallowed the next real copy. It is now a 3 s expiring `skipUntil` timestamp.
- Verified: Java `cleanName` and Python `clean_name` give identical results for 15 hostile names (reserved names, traversal, trailing dots, long names).

## 2026-12-20 (deep audit fixes)

### Fixed (deep audit after `72518a5` — pairing lockout, protocol parity, API 21/37, concurrency & Windows hardening)
- **`07a95cd` regressions fixed (Android & Windows)**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [windows/crossclip.py](windows/crossclip.py): Pruned only expired entries in `failsByIp` / `fails_by_ip` instead of clearing the whole lockout map on `>256` IPs; checked the 0.35 s per-IP cooldown **before** `unseal()` and without resetting `prev`.
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java): Synchronized `acceptLoop()` and worker cleanup on `connectionsByIp` so rejected/`RejectedExecutionException` connections never leak entries and `stop()` clears the map.
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt) & [windows/crossclip.py](windows/crossclip.py): Prevented `Long` overflow and checked `getExternalFilesDir` on API < 29 in Android's `StatFs` check; tracked concurrent in-flight reserved bytes in `FileSink`.
- **Android**:
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Added `keyLock` + single stable ephemeral fallback on Keystore unwrap failure, avoided downgrading existing `ks:` keys to plaintext on encrypt error, converted `syncGen` to `AtomicInteger` with `syncLock` around `attach()`/`stop()` (cancelling active transfers and resetting busy/queue state), guarded `openIncoming()` against stream-open orphans, prevented unrelated peers from cancelling active transfers, synchronized `fileProgress()` inside `queueLock`, added `skipNextClip` + unique `sync_` filenames and `@Volatile lastText`/`lastImage`, deduplicated `appendFiles()` by URI, and validated `queueSending` in the fallback.
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java): Matched `cleanName()` with Windows (trailing `.`/` `, re-strip after truncation, UTF-8 byte cap ≤ 200, DOS reserved names including spaced stems), rejected negative/empty `receiveQueue()` entries, added `soTimeout(10000)` to `broadcast()`, and delegated `CANCEL` peer filtering to `Listener.onCancel()`.
  - [CrossScreenshots.kt](app/src/main/java/helium314/keyboard/cross/CrossScreenshots.kt) & [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt): Guarded `checkSelfPermission()`/`requestPermissions()` for `minSdk = 21` (API 23+), handled `ACCESS_LOCAL_NETWORK` (`requestCode == 1`) grant result on API 37+, kept typed pairing digits when `startPairing` callbacks fire, and skipped text sync when copying the PIN on API 21–23.
  - [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt), [CrossKeyPopup.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyPopup.kt), [CrossPrefs.kt](app/src/main/java/helium314/keyboard/cross/CrossPrefs.kt), [CrossWidgets.kt](app/src/main/java/helium314/keyboard/cross/CrossWidgets.kt), [LearnedWords.java](app/src/main/java/helium314/keyboard/cross/LearnedWords.java): Safe `EXTRA_STREAM` parsing + consumed `intent.action` against rotation re-adds, released replaced SAF URI grants, caught `BadTokenException` + stripped `\t`/`\r` in `CrossKeyPopup`, added `@Volatile` to `CrossPrefs.extras`/`pages`, guarded `WaveView` `width == 0`, and bounded `LearnedWords` `words`/`followers`.
- **Windows, tests & CI**:
  - [windows/crossclip.py](windows/crossclip.py): Added bounds checks in `unseal()`, matched `clean_name()` (`0x7F`, UTF-8 cap, spaced reserved stems), enforced a 15 s total pre-auth deadline in `_receive()`, guarded `CANCEL` against unrelated peers, removed `FileSink.commit()` TOCTOU overwrite fallback (atomic non-overwriting `os.rename` on Windows) and double-suffixing, capped `WindowsClipboard.get()` decode size (~1 MB) and avoided dropping copies on clipboard lock (`open_failed`), added `WindowsClipboard.set_private()` for `copy_pin()`, moved `PairHost` (`pin_key` 300k PBKDF2) off the UI thread, removed silent plaintext DPAPI fallback, guarded `save()` against `OSError`, locked `refused`/`refuse_until` with `refuse_lock` (preserving the 8 s Cancel-all window), serialized live-append/retry `QUEUE` ahead of `FILE` in the sender loop, prevented `CF_DIB` image echo-back (`skip_next_img`), showed active/queued rows first over 60 items, pruned `shots["seen"]` monotonically, and logged `tick()` exceptions to `stderr`.
  - [tests/run.sh](tests/run.sh), [tests/InteropTest.java](tests/InteropTest.java) & [.github/workflows/build-apk.yml](.github/workflows/build-apk.yml): Cleaned up temp dir/file in `EXIT` trap / `deleteOnExit()`, and uploaded `CrossClipboard-apk` only when tests pass.

## 2026-12-20 (night)

### Fixed (bug & risk review round 2)
- **Pre-auth memory DoS**: [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) now reads incoming packets incrementally (buffer grows only as real bytes arrive, no 32 MB allocation from a bare length prefix) and caps TCP connections (24 total, 6 per IP). [windows/crossclip.py](windows/crossclip.py) got the same 6-per-IP cap on top of the 32-slot limit (its reads were already incremental).
- **Pairing DoS**: failed-PIN lock-out is now per IP (12 failures / 60 s); the whole PIN is locked only by a wide flood (120 failures / 60 s). One noisy device can no longer block real pairing (Android + Windows).
- **PIN brute-force cost**: PBKDF2 iterations raised 100k -> 300k on both sides (`PIN_ITERATIONS`). Note: a full fix for an eavesdropper who captures the pairing packets needs a PAKE (e.g. SPAKE2); not done yet.
- **Disk space**: receiver refuses a file when `size + 64 MB` does not fit in free storage (Android `StatFs`, Windows `shutil.disk_usage`).
- **Backup**: `allowBackup="false"` so a restored backup cannot bring back a stale/unusable group key.
- **Concurrent sends**: Java `SyncCore` tracks all active sends in a set (cancel/cancelAll now hit every one, not just the last).
- **Locking**: `CrossSync.sendFiles()` no longer calls the `done` callback while holding `queueLock`.
- **CI**: Robolectric unit-test step retries up to 3 times (Maven jar download flake); fixed workflow YAML (quoted step name).

## 2026-12-20

### Fixed (18-point post-fix audit + diff re-scan fixes)
- **ACK ordering & file safety**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java) & [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Added `Listener.fileDoneAndConfirm()` so Android closes and commits (MediaStore `IS_PENDING = 0` or `.part` rename) **before** sending the `0x01` ACK, deleting orphaned `.part` / pending rows if commit fails.
  - [windows/crossclip.py](windows/crossclip.py): Moved `0x01`/`0x00` ACK **after** `sink.close()` and `sink.commit()`, and prevented `handle("filedone")` from deleting an already-committed final file if a late Cancel arrives before `tick()`.
- **Concurrency, races & sockets**:
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java): Guarded `sendCancel()` against `RejectedExecutionException` on shutdown and closed leaked sockets if `PairHost.start()`/`SyncCore.start()` bind fails.
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Synchronized `busy`/`senderAlive`/`queueSending` in `sendFiles()` with `try/finally` cleanup, cleared stale `refusedFiles` on idle before header checks (respecting `refuseUntil`), synchronized aggregate `recvTime`/`recvBytes`/`speed` across overlapping receives (resetting in both `onQueue` and `openIncoming`), and guarded `openIncoming()`.
  - [CrossScreenshots.kt](app/src/main/java/helium314/keyboard/cross/CrossScreenshots.kt): Made `observer`/`lastId` `@Volatile`, serialized `check()` with `checkLock`, and skipped post-`stop()` delayed callbacks.
  - [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Ordered `"Some files did not finish"` ahead of `"Transfer cancelled"` when a batch has both failed and cancelled rows.
  - [windows/crossclip.py](windows/crossclip.py): Cleared stale `refused`/`refuse_until` on `on_queue_incoming` only when `xf["state"] != "active"` (preserving active per-file cancels), rejected incoming files during active send and attributed `last_ip` to the actual `sink._peer_ip`, locked `pick_target()` to the active send peer during live-append/retry, skipped remote `CANCEL` on unsent `"ready"` files, closed sockets on `PairHost`/`SyncCore` start failure, retried DPAPI once with a warning toast if persisting a new key fails, accepted `"zoomed"` on `_on_map`, tracked `shots["seen"]` + monotonic `shots["mark"]` to retry locked screenshots without re-send loops, and restored `CloseApplications=force` in [windows/installer.iss](windows/installer.iss) so upgrades close the running tray app cleanly (safe with atomic `config.json`).
  - [tests/InteropTest.java](tests/InteropTest.java): Made initial text/image receive assertions order-independent.

### Fixed (Deep audit pass — reliability, concurrency, security & installer hardening)
- **Android build & core**:
  - [app/build.gradle.kts](app/build.gradle.kts): Enabled `isCoreLibraryDesugaringEnabled = true` in `compileOptions` so `LearnedWords.java` API 24+ calls (`merge`, `computeIfAbsent`, `removeIf`, `sort`, `getOrDefault`) run safely on `minSdk = 21`.
  - [SyncCore.java](app/src/main/java/helium314/keyboard/cross/SyncCore.java): Closed `PairHost` immediately upon `PAIR_OK` and pruned `lastFailByIp`, added `fresh()` validation on `PAIR_OK` in `join()`, checked `PEER_TTL_MS` in `peerIpById()`/`peerIpByName()`, guarded `workers.execute()` against `RejectedExecutionException` on shutdown, and skipped empty manual hosts in `broadcast()`.
  - [CrossSync.kt](app/src/main/java/helium314/keyboard/cross/CrossSync.kt): Preserved stored `ks:` group key on transient Keystore errors instead of overwriting it (with `cachedKey` fallback), moved `storeKey()` off the main thread in `join()`, cleared `pin` if `PairHost.start()` fails, stopped `onPeer()` from overwriting `PREF_LAST_IP` (updated only on pairing/successful transfers), refreshed `core.setHosts()` on `saveDevice()`/`forget()`, guarded `handleRemoteCancel()` against unrelated peers, used atomic `createNewFile()` for unique `.part` temp files on API < 29, synchronized `queuePeerIp` reads in `finishIncoming()`, added nullable `SIZE` guard in `readItemInfo()`, tightened pre-`sendFile()` cancel check, guarded clipboard image sends on `core == null`, and preserved `webp`/`gif`/`heic` extensions.
  - [CrossFilesActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossFilesActivity.kt): Preserved `pending` files across tab switches, guarded `takePersistableUriPermission()` against `SecurityException`, and refined partial-cancel completion text.
  - [CrossSyncActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossSyncActivity.kt): Guarded `onChange`, pairing callbacks, and late `join()` callbacks with `resumed` / `isDestroyed`.
  - [CrossScreenshots.kt](app/src/main/java/helium314/keyboard/cross/CrossScreenshots.kt): Moved gallery query off the main thread (posting `setPrimaryClip()` back to main) and normalized `DATE_ADDED` if returned in milliseconds.
  - [CrossEditorActivity.kt](app/src/main/java/helium314/keyboard/cross/CrossEditorActivity.kt) & [CrossKeyPopup.kt](app/src/main/java/helium314/keyboard/cross/CrossKeyPopup.kt): Bounds-checked symbol cell edit and guarded `toIntOrNull()` on extra key IDs.
- **Windows** ([windows/crossclip.py](windows/crossclip.py)):
  - Thread-safety & transfer integrity: Copied `self.peers.values()` via `list(...)` in `send_queue()`/`send_file()`, fixed `choose_files()` sender-exit race and `state["cancel"] = False` reset on live append, moved `hosts_var.get()` to main thread in `do_join()`, added `send_gen` / `pair_gen` generation checks across async events, prevented `begin_receiving()`/`retry_one()` from clobbering active opposite-direction transfers, matched incoming `rprog`/`filedone` by exact `sink` object, allowed duplicate filenames in `rqueue`, wired exact `(from_id, from_name, from_ip)` via backwards-compatible `*_ex` callbacks, throttled `sprog` (0.2s), registered `_active_send` before `connect()`, rejected negative file sizes, checked ASCII digits on `QUEUE` sizes, and wrapped `tick()` in `try/except`.
  - Pairing & security: Set `state["last"] = pin` before clipboard update in `copy_pin()` (no PIN broadcast race), stopped `PairHost` immediately on `PAIR_OK` and taskbar minimize (`<Unmap>`), cleared `pin` on `PairHost.start()` failure, pruned `last_fail_by_ip`, added `fresh()` validation in `join()`, enabled `config["sync_on"] = True` on `joined`, switched Windows UDP sockets to `SO_EXCLUSIVEADDRUSE`, added 32-slot TCP concurrency cap, fixed `single_instance()` (`use_last_error=True` + `HANDLE`), added full DPAPI `argtypes`/`restype`, preserved `dpapi:` key on transient failure / corrupt hex, wrote `config.json` atomically with dict validation, hardened `FileSink` with exclusive `"xb"` creation + non-overwriting `commit()`, blocked Windows reserved device names/trailing dots in `clean_name()`, added `GlobalSize` + missing Win32 `argtypes`/`restype` + image decompression-bomb cap, and closed/cancelled cleanly on `stop_core()`/`quit_app()` and partial `start()` failure.
  - UI & screenshots: Deduplicated normalized `shot_dirs`, advanced `shots["mark"]` only after read succeeded, capped reads at `MAX_IMAGE_BYTES + 1`, reset `shots["mark"]` when toggled ON, added image SHA-256 dedup & clipboard `sync_on`/return-value checks, fixed `save_device()` split duplicates & `forget_device()` `last_ip`/`core.hosts`, avoided killing active transfers in `retry()`/`save_ip_and_connect()`, fixed `row_menu`/`sync_menu` staleness & clamping, skipped redundant idle wave redraws, fixed 0-byte `%`, total `count_chip`, immediate `render_targets()` click feedback, `"Send failed"` warning chip, and guarded `open_received()`.
- **Installer & tests**:
  - [windows/installer.iss](windows/installer.iss): Switched to `CloseApplications=yes`, replaced the `profile=any` all-ports firewall rule with deduplicated TCP `47821` / UDP `47821-47822` `private,domain` rules, and added `runasoriginaluser` to postinstall launch.
  - [tests/interop_test.py](tests/interop_test.py): Made `CLIP`/`IMAGE` assertions order-independent and called `core.stop()`.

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
