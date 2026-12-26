; Virpn — Windows Setup Installer Script (Inno Setup 6)
; Produces: release\Virpn-Setup-0.4.0.exe
; Features:
;   - Defaults to C:\Program Files\Virpn with interactive "Select Destination Location" page
;   - Installs bundled virpn.ico & creates Desktop shortcut (checked by default) + Start Menu shortcuts
;   - Adds Local-Subnet Wi-Fi Hub firewall rules (Private + Public home Wi-Fi) and removes them on uninstall

#define MyAppName "Virpn"
#define MyAppVersion "0.4.0"
#define MyAppPublisher "Virpn"
#define MyAppExeName "Virpn.exe"

[Setup]
AppId={{8F5A9E2B-7B42-4B7A-9B0C-4E12C8E92D10}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
DefaultDirName={autopf}\{#MyAppName}
DefaultGroupName={#MyAppName}
DisableDirPage=no
AlwaysShowDirOnReadyPage=yes
DisableProgramGroupPage=yes
OutputDir=..\release
OutputBaseFilename=Virpn-Setup-{#MyAppVersion}
SetupIconFile=virpn.ico
UninstallDisplayIcon={app}\virpn.ico
Compression=lzma2/normal
SolidCompression=yes
WizardStyle=modern
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
PrivilegesRequired=admin

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "Create a &Desktop icon for {#MyAppName}"; GroupDescription: "Additional shortcuts:"
Name: "firewall"; Description: "Allow Phone <-> Laptop Wi-Fi Hub on your local Wi-Fi subnet (ports 8787 & 10808)"; GroupDescription: "Network options:"

[Files]
Source: "..\release\Virpn\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "virpn.ico"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\virpn.ico"; Comment: "Virpn — Personal Smart Onion VPN"
Name: "{group}\Uninstall {#MyAppName}"; Filename: "{uninstallexe}"; IconFilename: "{app}\virpn.ico"
Name: "{autodesktop}\{#MyAppName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\virpn.ico"; Comment: "Virpn — Personal Smart Onion VPN"; Tasks: desktopicon

[Run]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Virpn-API-Private"""; Flags: runhidden; Tasks: firewall
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Virpn-WiFi-Gateway-Private"""; Flags: runhidden; Tasks: firewall
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""Virpn-API-LocalLAN"" dir=in action=allow protocol=TCP localport=8787 remoteip=localsubnet profile=any"; Flags: runhidden; Tasks: firewall
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""Virpn-WiFi-Hub-LocalLAN"" dir=in action=allow protocol=TCP localport=10808 remoteip=localsubnet profile=any"; Flags: runhidden; Tasks: firewall
Filename: "{app}\{#MyAppExeName}"; Description: "{cm:LaunchProgram,{#StringChange(MyAppName, '&', '&&')}}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Virpn-API-LocalLAN"""; Flags: runhidden; RunOnceId: "RemoveVirpnApiFw"
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""Virpn-WiFi-Hub-LocalLAN"""; Flags: runhidden; RunOnceId: "RemoveVirpnGwFw"
