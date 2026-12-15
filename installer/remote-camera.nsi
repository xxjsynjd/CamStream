; CamStream 远端摄像头 —— OBS 插件 Windows 安装向导
; 编译：makensis -DVER=1.6.39 -DDLL=../dist/remote-camera-windows-x64.dll remote-camera.nsi
; 需要 NSIS 3.x（MUI2 + 简体中文语言包）

Unicode true
SetCompressor /SOLID lzma
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "FileFunc.nsh"

!ifndef VER
  !define VER "1.6.42"
!endif
!ifndef DLL
  !define DLL "..\dist\remote-camera-windows-x64.dll"
!endif
!ifndef HTMLPAGE
  !define HTMLPAGE "..\dist\camstream-browser.html"
!endif
!ifndef MANIFEST
  !define MANIFEST "..\dist\CamManifest.xml"
!endif
!ifndef LICENSEFILE
  !define LICENSEFILE "..\LICENSE"
!endif
!ifndef OUTFILE
  !define OUTFILE "CamStream-OBS-plugin-${VER}-win64-setup.exe"
!endif

!define APPNAME "CamStream 远端摄像头"
!define SHORTNAME "CamStream"
!define PUBLISHER "xxjsynjd"
!define REGUNINST "Software\Microsoft\Windows\CurrentVersion\Uninstall\CamStream-OBS-plugin"

Name "${APPNAME}"
BrandingText "${APPNAME} v${VER}"
OutFile "${OUTFILE}"
RequestExecutionLevel admin
InstallDir "$APPDATA\obs-studio\plugins\remote-camera"
InstallDirRegKey HKLM "${REGUNINST}" "InstallLocation"
ShowInstDetails show
ShowUninstDetails show

VIProductVersion "${VER}.0"
VIAddVersionKey "ProductName" "${APPNAME}"
VIAddVersionKey "FileDescription" "OBS Studio 远端摄像头插件安装程序"
VIAddVersionKey "FileVersion" "${VER}"
VIAddVersionKey "ProductVersion" "${VER}"
VIAddVersionKey "LegalCopyright" "GPL-2.0"

!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "安装 ${APPNAME}"
!define MUI_WELCOMEPAGE_TEXT "这个向导会把「远端摄像头（网络取流）」插件装进 OBS Studio。$\r$\n$\r$\n装好后在 OBS 里添加来源，地址填手机端 CamStream 的 $\"http://<手机IP>:12569/video$\" 即可取画面。$\r$\n$\r$\n插件目录：$\r$\n$INSTDIR"
!define MUI_LICENSEPAGE_TEXT_TOP "本插件以 GPL-2.0 发布，继续前请阅读许可协议。"
!define MUI_FINISHPAGE_RUN "$INSTDIR\bin\64bit\obs64-launch-note.txt"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!define MUI_FINISHPAGE_RUN_TEXT "打开安装说明"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_LICENSE "${LICENSEFILE}"
!insertmacro MUI_PAGE_COMPONENTS
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_UNPAGE_FINISH

!insertmacro MUI_LANGUAGE "SimpChinese"

Var OBSDIR

Function .onInit
  SetShellVarContext all          ; $APPDATA 指向 C:\ProgramData
  ; 找已安装的 OBS：64 位键优先，其次 32 位键
  ReadRegStr $0 HKLM "SOFTWARE\OBS Studio" "InstallLocation"
  ${If} $0 == ""
    ReadRegStr $0 HKLM "SOFTWARE\WOW6432Node\OBS Studio" "InstallLocation"
  ${EndIf}
  ${If} $0 != ""
    StrCpy $OBSDIR $0
  ${Else}
    StrCpy $OBSDIR ""
    MessageBox MB_OK|MB_ICONINFORMATION "没能从注册表里找到 OBS Studio。$\r$\n$\r$\n这不影响安装：插件会装进全局插件目录，OBS 启动时会自动扫描。$\r$\n如果你把 OBS 装在便携版目录里，装完后把 remote-camera 文件夹复制到 $\"<便携版目录>\data\obs-plugins$\" 也行。"
  ${EndIf}
  ; 已有安装则预填原目录
  ReadRegStr $1 HKLM "${REGUNINST}" "InstallLocation"
  ${If} $1 != ""
    StrCpy $INSTDIR $1
  ${EndIf}
FunctionEnd

Section "OBS 插件（必需）" SEC_CORE
  SectionIn RO
  SetOutPath "$INSTDIR\bin\64bit"
  Delete "$INSTDIR\bin\64bit\remote-camera.dll"   ; 覆盖旧版
  File "${DLL}"
  SetOutPath "$INSTDIR"
  File "${MANIFEST}"   ; 插件按 %APPDATA%\obs-studio\plugins\remote-camera\CamManifest.xml 读取权限声明
  FileOpen $9 "$INSTDIR\安装说明.txt" w
  FileWriteUTF16LE $9 "CamStream 远端摄像头（OBS 插件）v${VER}$\r$\n$\r$\n1. 手机端装 CamStream APK，打开服务（默认端口 12569）$\r$\n2. OBS 里 来源 -> + -> 远端摄像头（网络取流）$\r$\n3. 服务端地址填 http://<手机IP>:12569/video$\r$\n4. 属性面板里的「服务端」六项下拉可以直接远程改手机的摄像头/分辨率/质量/模式/帧率/方向$\r$\n$\r$\n注意：本插件是交叉编译产物，若 OBS 提示加载失败，请把日志里的符号名反馈到 $\r$\nhttps://github.com/xxjsynjd/CamStream/issues$\r$\n"
  FileWriteUTF16LE $9 "$\r$\nGPL-2.0 许可，源码同上仓库。$\r$\n"
  FileClose $9
  SetOutPath "$INSTDIR\bin\64bit"
  FileOpen $9 "$INSTDIR\bin\64bit\obs64-launch-note.txt" w
  FileWriteUTF16LE $9 "插件已装在：$INSTDIR$\r$\n$\r$\n重启 OBS 后生效。若 OBS 正在运行，请先完全退出再打开。$\r$\n"
  FileClose $9

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  WriteRegStr HKLM "${REGUNINST}" "DisplayName" "${APPNAME}（OBS 插件）"
  WriteRegStr HKLM "${REGUNINST}" "DisplayVersion" "${VER}"
  WriteRegStr HKLM "${REGUNINST}" "Publisher" "${PUBLISHER}"
  WriteRegStr HKLM "${REGUNINST}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKLM "${REGUNINST}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "${REGUNINST}" "QuietUninstallString" '"$INSTDIR\Uninstall.exe" /S'
  WriteRegDWORD HKLM "${REGUNINST}" "NoModify" 1
  WriteRegDWORD HKLM "${REGUNINST}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKLM "${REGUNINST}" "EstimatedSize" "$0"
SectionEnd

Section "浏览器源兜底页（可选）" SEC_HTML
  SetOutPath "$INSTDIR\browser"
  File "${HTMLPAGE}"
  File "${MANIFEST}"
  SetOutPath "$INSTDIR"
SectionEnd

Section "开始菜单快捷方式" SEC_SHORTCUT
  SetShellVarContext all
  CreateDirectory "$SMPROGRAMS\CamStream"
  CreateShortCut "$SMPROGRAMS\CamStream\插件目录.lnk" "$INSTDIR"
  CreateShortCut "$SMPROGRAMS\CamStream\卸载 ${SHORTNAME} 插件.lnk" "$INSTDIR\Uninstall.exe"
  SetShellVarContext current
SectionEnd

Section "Uninstall"
  SetShellVarContext all
  Delete "$INSTDIR\bin\64bit\remote-camera.dll"
  Delete "$INSTDIR\bin\64bit\obs64-launch-note.txt"
  Delete "$INSTDIR\browser\camstream-browser.html"
  Delete "$INSTDIR\安装说明.txt"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR\bin\64bit"
  RMDir "$INSTDIR\bin"
  RMDir "$INSTDIR\browser"
  RMDir "$INSTDIR"
  Delete "$SMPROGRAMS\CamStream\插件目录.lnk"
  Delete "$SMPROGRAMS\CamStream\卸载 ${SHORTNAME} 插件.lnk"
  RMDir "$SMPROGRAMS\CamStream"
  DeleteRegKey HKLM "${REGUNINST}"
  SetShellVarContext current
SectionEnd

!insertmacro MUI_FUNCTION_DESCRIPTION_BEGIN
  !insertmacro MUI_DESCRIPTION_TEXT ${SEC_CORE} "remote-camera.dll，OBS 的「远端摄像头（网络取流）」输入源。"
  !insertmacro MUI_DESCRIPTION_TEXT ${SEC_HTML} "断流时的 HTML 兜底页，可用 OBS 浏览器源直接拉 MJPEG。"
  !insertmacro MUI_DESCRIPTION_TEXT ${SEC_SHORTCUT} "在开始菜单建一个 CamStream 文件夹，方便找目录和卸载。"
!insertmacro MUI_FUNCTION_DESCRIPTION_END

Function un.onInit
  SetShellVarContext all
  MessageBox MB_YESNO|MB_ICONQUESTION "确定卸载 ${APPNAME}（OBS 插件）吗？" IDYES +2
  Abort
FunctionEnd