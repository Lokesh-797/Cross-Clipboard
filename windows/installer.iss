; Builds CrossClipboard-Setup.exe from the PyInstaller folder dist\CrossClipboard
[Setup]
AppId={{8E0C7F54-2B4A-4B8E-9D55-3C1D7A6F1A11}
AppName=Cross Clipboard
AppVersion=2.0
AppPublisher=Cross Clipboard
DefaultDirName={autopf}\Cross Clipboard
DefaultGroupName=Cross Clipboard
OutputDir=..\installer
OutputBaseFilename=CrossClipboard-Setup
Compression=lzma2
SolidCompression=yes
PrivilegesRequired=admin
SetupIconFile=crossclip.ico
UninstallDisplayIcon={app}\CrossClipboard.exe
AppMutex=CrossClipboardSingleInstance
CloseApplications=force
WizardStyle=modern
DisableProgramGroupPage=yes

[Tasks]
Name: "autostart"; Description: "Start with Windows (runs quietly in the tray)"
Name: "desktopicon"; Description: "Create a desktop shortcut"
Name: "contextmenu"; Description: "Add ""Send to Phone"" to Windows right-click menu"

[Files]
Source: "..\dist\CrossClipboard\*"; DestDir: "{app}"; Flags: recursesubdirs ignoreversion

[Icons]
Name: "{group}\Cross Clipboard"; Filename: "{app}\CrossClipboard.exe"
Name: "{autodesktop}\Cross Clipboard"; Filename: "{app}\CrossClipboard.exe"; Tasks: desktopicon
Name: "{userappdata}\Microsoft\Windows\SendTo\Phone (Cross Clipboard)"; Filename: "{app}\CrossClipboard.exe"; Parameters: "--send"; Tasks: contextmenu

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "CrossClipboard"; ValueData: """{app}\CrossClipboard.exe"" --minimized"; Flags: uninsdeletevalue; Tasks: autostart
Root: HKCU; Subkey: "Software\Classes\*\shell\CrossClipboardSend"; ValueType: string; ValueName: ""; ValueData: "Send to Phone (Cross Clipboard)"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\*\shell\CrossClipboardSend"; ValueType: string; ValueName: "Icon"; ValueData: "{app}\CrossClipboard.exe"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\*\shell\CrossClipboardSend\command"; ValueType: string; ValueName: ""; ValueData: """{app}\CrossClipboard.exe"" --send ""%1"""; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\CrossClipboardSend"; ValueType: string; ValueName: ""; ValueData: "Send to Phone (Cross Clipboard)"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\CrossClipboardSend"; ValueType: string; ValueName: "Icon"; ValueData: "{app}\CrossClipboard.exe"; Flags: uninsdeletekey; Tasks: contextmenu
Root: HKCU; Subkey: "Software\Classes\Directory\shell\CrossClipboardSend\command"; ValueType: string; ValueName: ""; ValueData: """{app}\CrossClipboard.exe"" --send ""%1"""; Flags: uninsdeletekey; Tasks: contextmenu

[Run]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Cross Clipboard"""; Flags: runhidden
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""Cross Clipboard"" dir=in action=allow program=""{app}\CrossClipboard.exe"" protocol=TCP localport=47821 profile=any"; Flags: runhidden
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""Cross Clipboard"" dir=in action=allow program=""{app}\CrossClipboard.exe"" protocol=UDP localport=47821-47822 profile=any"; Flags: runhidden
Filename: "{app}\CrossClipboard.exe"; Description: "Start Cross Clipboard"; Flags: nowait postinstall skipifsilent runasoriginaluser

[UninstallRun]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Cross Clipboard"""; Flags: runhidden
