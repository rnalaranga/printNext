#define MyAppName "nexPrint Enterprise Server"
#define MyAppVersion "1.0.0"
#define MyAppPublisher "nexPrint"
#define MyAppURL "http://localhost:8080/admin.html"

[Setup]
AppId={{8E9B7D1A-4C2F-4B6A-9E3A-1A2B3C4D5E6F}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
DefaultDirName={autopf}\nexPrint
DefaultGroupName=nexPrint Enterprise Server
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=dist
OutputBaseFilename=nexPrint-Server-Setup-{#MyAppVersion}
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
DisableProgramGroupPage=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Dirs]
Name: "{commonappdata}\nexPrint"
Name: "{commonappdata}\nexPrint\data"
Name: "{commonappdata}\nexPrint\spool_data"
Name: "{commonappdata}\nexPrint\logs"
Name: "{commonappdata}\nexPrint\data\scans"

[Files]
Source: "staging\rr-secure-print-api.jar"; DestDir: "{app}"; Flags: ignoreversion
Source: "staging\jre\*"; DestDir: "{app}\jre"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "staging\web\*"; DestDir: "{app}\web"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "staging\scripts\*"; DestDir: "{app}\scripts"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "bin\WinSW-x64.exe"; DestDir: "{app}"; DestName: "nexPrintServer.exe"; Flags: ignoreversion
Source: "bin\WinSW-x64.exe"; DestDir: "{app}"; DestName: "nexPrintSpoolMonitor.exe"; Flags: ignoreversion
Source: "nexPrintServer.xml"; DestDir: "{app}"; Flags: ignoreversion
Source: "nexPrintSpoolMonitor.xml"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\nexPrint Admin Console"; Filename: "{#MyAppURL}"
Name: "{autodesktop}\nexPrint Admin Console"; Filename: "{#MyAppURL}"

[Run]
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""nexPrint Web (8080)"" dir=in action=allow protocol=TCP localport=8080"; Flags: runhidden waituntilterminated
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""nexPrint SMTP Scan (25)"" dir=in action=allow protocol=TCP localport=25"; Flags: runhidden waituntilterminated
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""nexPrint Print Port (9100)"" dir=in action=allow protocol=TCP localport=9100"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintServer.exe"; Parameters: "stop"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintServer.exe"; Parameters: "uninstall"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintServer.exe"; Parameters: "install"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintServer.exe"; Parameters: "start"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "stop"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "uninstall"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "install"; Flags: runhidden waituntilterminated
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "start"; Flags: runhidden waituntilterminated
Filename: "{#MyAppURL}"; Description: "Open nexPrint Admin Console in Browser"; Flags: postinstall shellexec skipifsilent nowait

[UninstallRun]
Filename: "{app}\nexPrintServer.exe"; Parameters: "stop"; Flags: runhidden waituntilterminated; RunOnceId: "StopServer"
Filename: "{app}\nexPrintServer.exe"; Parameters: "uninstall"; Flags: runhidden waituntilterminated; RunOnceId: "UninstallServer"
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "stop"; Flags: runhidden waituntilterminated; RunOnceId: "StopSpool"
Filename: "{app}\nexPrintSpoolMonitor.exe"; Parameters: "uninstall"; Flags: runhidden waituntilterminated; RunOnceId: "UninstallSpool"
