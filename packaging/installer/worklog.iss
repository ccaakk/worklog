; Worklog (记工) Inno Setup script. Build via scripts/build-installer.mjs.
; This file must stay UTF-8 with BOM.

#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif
#ifndef StageDir
  #define StageDir "..\..\release\app"
#endif
#ifndef OutputDir
  #define OutputDir "..\..\release"
#endif

#define AppName "记工"
#define AppPublisher "Worklog"
#define AppIdValue "{{5C1E7B2A-9D34-4F6E-A8B1-2E3F4A5B6C7D}"

[Setup]
AppId={#AppIdValue}
AppName={#AppName}
AppVersion={#AppVersion}
AppVerName={#AppName} {#AppVersion}
AppPublisher={#AppPublisher}
DefaultDirName={localappdata}\Programs\worklog
DefaultGroupName={#AppName}
DisableProgramGroupPage=yes
DisableDirPage=no
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
OutputDir={#OutputDir}
OutputBaseFilename=Worklog-Setup-{#AppVersion}
SetupIconFile=worklog.ico
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
WizardSizePercent=110
ShowLanguageDialog=no
UninstallDisplayName={#AppName} {#AppVersion}
UninstallDisplayIcon={app}\worklog.ico
UsePreviousAppDir=yes
CloseApplications=no
RestartApplications=no
SetupLogging=yes

[Languages]
Name: "chinesesimplified"; MessagesFile: "ChineseSimplified.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#StageDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "worklog.ico"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\记工"; Filename: "{app}\启动记工.cmd"; WorkingDir: "{app}"; IconFilename: "{app}\worklog.ico"; IconIndex: 0; Comment: "启动记工服务并打开网页"
Name: "{group}\配置记工端口"; Filename: "{app}\配置记工端口.cmd"; WorkingDir: "{app}"; IconFilename: "{app}\worklog.ico"; IconIndex: 0; Comment: "修改记工网页端口"
Name: "{group}\停止记工"; Filename: "{app}\停止记工.cmd"; WorkingDir: "{app}"; IconFilename: "{app}\worklog.ico"; IconIndex: 0; Comment: "停止后台记工服务"
Name: "{group}\修复 Claude Code 集成"; Filename: "{app}\修复ClaudeCode集成.cmd"; WorkingDir: "{app}"; IconFilename: "{app}\worklog.ico"; IconIndex: 0; Comment: "重新注册 Claude Code skill 与配置指针"
Name: "{group}\使用说明"; Filename: "{app}\README.md"; Comment: "打开使用说明"
Name: "{autodesktop}\记工"; Filename: "{app}\启动记工.cmd"; WorkingDir: "{app}"; IconFilename: "{app}\worklog.ico"; IconIndex: 0; Tasks: desktopicon

[Run]
Filename: "{app}\启动记工.cmd"; WorkingDir: "{app}"; Description: "立即启动记工"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{app}\runtime\node\node.exe"; Parameters: """{app}\tools\launcher.mjs"" uninstall"; WorkingDir: "{app}"; Flags: runhidden waituntilterminated; RunOnceId: "WorklogUninstallCleanup"

[Code]
function RunNodeHidden(const Parameters: String; var ResultCode: Integer): Boolean;
var
  NodeExe: String;
begin
  NodeExe := ExpandConstant('{app}\runtime\node\node.exe');
  Result := FileExists(NodeExe) and Exec(NodeExe, Parameters, ExpandConstant('{app}'), SW_HIDE, ewWaitUntilTerminated, ResultCode);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
  Launcher: String;
begin
  Result := '';
  Launcher := ExpandConstant('{app}\tools\launcher.mjs');
  if FileExists(ExpandConstant('{app}\runtime\node\node.exe')) and FileExists(Launcher) then
  begin
    ResultCode := -1;
    RunNodeHidden('"' + Launcher + '" stop --no-pause', ResultCode);
    Sleep(300);
  end;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  ResultCode: Integer;
  Launcher: String;
  Args: String;
begin
  if CurStep = ssPostInstall then
  begin
    Launcher := ExpandConstant('{app}\tools\launcher.mjs');
    Args := '"' + Launcher + '" install --install-dir "' + ExpandConstant('{app}') + '"';
    ResultCode := -1;
    if not (RunNodeHidden(Args, ResultCode) and (ResultCode = 0)) then
    begin
      if not WizardSilent then
        MsgBox('Claude Code 集成注册失败（退出码 ' + IntToStr(ResultCode) + '）。' + #13#10 +
               '网页和“记工”快捷方式仍可使用；请稍后从开始菜单运行“修复 Claude Code 集成”。',
               mbError, MB_OK);
    end;
  end;
end;

procedure CurPageChanged(CurPageID: Integer);
begin
  if CurPageID = wpFinished then
  begin
    WizardForm.FinishedLabel.Caption :=
      '记工已安装完成。' + #13#10#13#10 +
      '下一步：' + #13#10 +
      '1. 打开开始菜单“记工”，启动服务并打开网页（也可以勾选下方的“立即启动记工”）。' + #13#10 +
      '2. 重新打开 Claude Code 会话，在任意目录输入 /worklog；服务未运行时会自动启动。' + #13#10 +
      '3. 数据保存在本机数据文件里，无需安装任何数据库。如需修改网页端口，可运行开始菜单“配置记工端口”。' + #13#10#13#10 +
      '用户数据保存在 %USERPROFILE%\.worklog，升级或卸载程序不会删除。' + #13#10 +
      '已有 Claude Code 会话需要重新打开后才能识别 skill。';
  end;
end;
