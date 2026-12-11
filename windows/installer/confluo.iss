; Confluo Windows Installer (Inno Setup 6)
; Per-user install in %LocalAppData%\Programs\Confluo (no admin elevation required).

#ifndef AppVersion
  #define AppVersion "0.1.0"
#endif

#ifndef PublishDir
  #define PublishDir "..\publish\win-x64"
#endif

#ifndef OutputDir
  #define OutputDir "..\publish\installer"
#endif

[Setup]
AppId={{8C9E5B74-4F3B-4B9E-8C82-2F1E6A51C9D0}
AppName=Confluo
AppVersion={#AppVersion}
AppPublisher=Confluo
AppPublisherURL=https://getconfluo.it
AppSupportURL=https://getconfluo.it
DefaultDirName={localappdata}\Programs\Confluo
DefaultGroupName=Confluo
DisableProgramGroupPage=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=commandline
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
Compression=lzma2/ultra64
SolidCompression=yes
WizardStyle=modern
SetupIconFile=..\src\Confluo.Windows\Assets\confluo.ico
UninstallDisplayIcon={app}\Confluo.Windows.exe
OutputDir={#OutputDir}
OutputBaseFilename=Confluo-{#AppVersion}-Setup-x64
CloseApplications=yes
RestartApplications=no

[Languages]
Name: "italian"; MessagesFile: "compiler:Languages\Italian.isl"
Name: "english"; MessagesFile: "compiler:Default.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "{#PublishDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\Confluo"; Filename: "{app}\Confluo.Windows.exe"
Name: "{autodesktop}\Confluo"; Filename: "{app}\Confluo.Windows.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\Confluo.Windows.exe"; Description: "{cm:LaunchProgram,Confluo}"; Flags: nowait postinstall skipifsilent
