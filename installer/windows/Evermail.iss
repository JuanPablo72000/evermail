#define ProjectDir SourcePath + "..\..\"
#define AppIcon ProjectDir + "src\main\resources\com\juanpablo\evermail\images\Icono_Evermail.ico"

[Setup]
AppId={{DADA3206-673E-4F20-9865-1C2D5207997F}
AppName=Evermail
AppVersion={#AppVersion}
AppPublisher=Juan Pablo Rodríguez Hurtado
AppPublisherURL=https://github.com/JuanPablo72000/evermail
DefaultDirName={localappdata}\Programs\Evermail
DefaultGroupName=Evermail
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
UsePreviousAppDir=yes
DisableProgramGroupPage=yes
WizardStyle=modern
SetupIconFile={#AppIcon}
UninstallDisplayIcon={app}\Evermail.exe
UninstallDisplayName=Evermail
AppMutex=Evermail.MailData.1c2d5207
SetupMutex=Evermail.Setup.1c2d5207
CloseApplications=no
OutputBaseFilename=Evermail-{#AppVersion}-windows-x64
Compression=lzma2
SolidCompression=yes

[Languages]
Name: "spanish"; MessagesFile: "compiler:Languages\Spanish.isl"

[InstallDelete]
Type: files; Name: "{app}\app\mods\evermail-1.0.0.jar"
Type: files; Name: "{app}\app\mods\evermail-1.0.1.jar"

[Files]
Source: "{#AppImage}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "{#ProjectDir}LICENSE"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#ProjectDir}.env.example"; DestDir: "{app}"; Flags: ignoreversion

[Tasks]
Name: "desktopicon"; Description: "Crear un acceso directo en el &escritorio"; Flags: unchecked

[Icons]
Name: "{userdesktop}\Evermail"; Filename: "{app}\Evermail.exe"; WorkingDir: "{app}"; Tasks: desktopicon
Name: "{group}\Evermail"; Filename: "{app}\Evermail.exe"; WorkingDir: "{app}"
Name: "{group}\Desinstalar Evermail"; Filename: "{uninstallexe}"

[Run]
Filename: "{app}\Evermail.exe"; WorkingDir: "{app}"; Description: "Abrir Evermail"; Flags: nowait postinstall skipifsilent

[Code]
var
  PurgeLocalData: Boolean;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  AppDir, DataDir: String;
begin
  AppDir := AddBackslash(ExpandConstant('{app}'));
  DataDir := AddBackslash(ExpandConstant('{userappdata}\Evermail'));
  if (CompareText(Copy(AppDir, 1, Length(DataDir)), DataDir) = 0) or
     (CompareText(Copy(DataDir, 1, Length(AppDir)), AppDir) = 0) then
    Result := 'Selecciona una carpeta de instalación separada de los datos de Evermail.'
  else if CheckForMutexes('Evermail.MailData.1c2d5207') then
    Result := 'Cierra Evermail y espera a que termine antes de continuar.';
end;

function InitializeUninstall(): Boolean;
var
  Choice, Index: Integer;
begin
  Result := True;
  if UninstallSilent then
  begin
    for Index := 1 to ParamCount do
      if CompareText(ParamStr(Index), '/PURGELOCALDATA') = 0 then PurgeLocalData := True;
    Exit;
  end;
  { Inno Setup 6.4.3 supplies Cancel. Only label the two command links. }
  Choice := TaskDialogMsgBox('Desinstalar Evermail',
    'Puedes conservar tus datos para otra instalación con este usuario de Windows.',
    mbInformation, MB_YESNOCANCEL, ['Desinstalar solo Evermail y conservar mis datos locales',
     'Desinstalar Evermail y eliminar mis datos locales'#13#10 +
     'Elimina las cuentas locales, las claves, la caché y la configuración. Conserva el correo del proveedor y tus adjuntos en Descargas.'], 0);
  PurgeLocalData := Choice = IDNO;
  Result := (Choice = IDYES) or PurgeLocalData;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  ExitCode: Integer;
begin
  if (CurUninstallStep = usUninstall) and PurgeLocalData then
  begin
    if not Exec(ExpandConstant('{app}\EvermailCleanup.exe'), '--purge-local-data',
        ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, ExitCode) or (ExitCode <> 0) then
      RaiseException('No se pudieron eliminar todos los datos locales. Cierra Evermail y vuelve a intentar la desinstalación.');
  end;
end;
