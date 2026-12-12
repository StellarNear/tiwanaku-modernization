@echo off
rem Builds dist\Tiwanaku.exe: one portable file embedding the game and its own Java runtime.
rem Usage: build-exe.cmd [--skip-build]   (--skip-build reuses server\target\tiwanaku.jar)
setlocal
cd /d "%~dp0"

set "JPACKAGE=jpackage"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\jpackage.exe" set "JPACKAGE=%JAVA_HOME%\bin\jpackage.exe"
"%JPACKAGE%" --version >nul 2>&1
if errorlevel 1 (
  echo jpackage not found. Install a JDK 25 and set JAVA_HOME.
  exit /b 1
)
set "CSC=%WINDIR%\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if not exist "%CSC%" set "CSC=%WINDIR%\Microsoft.NET\Framework\v4.0.30319\csc.exe"
if not exist "%CSC%" (
  echo csc.exe from the .NET Framework 4 was not found.
  exit /b 1
)

set "ICON=%~dp0ico\ico.ico"
set "JPACKAGE_ICON="
set "WIN32_ICON="
if exist "%ICON%" set "JPACKAGE_ICON=--icon "%ICON%""
if exist "%ICON%" set "WIN32_ICON=/win32icon:"%ICON%""

if /i not "%~1"=="--skip-build" (
  call "%~dp0build-fast.cmd" || exit /b 1
)
if not exist "server\target\tiwanaku.jar" (
  echo Game JAR not found. Run build-fast.cmd first.
  exit /b 1
)

set "WORK=%~dp0server\target\windows-exe"
if exist "%WORK%" rmdir /s /q "%WORK%"
mkdir "%WORK%\input" || exit /b 1
copy /y "server\target\tiwanaku.jar" "%WORK%\input\" >nul || exit /b 1

echo Building the Java app-image...
"%JPACKAGE%" --type app-image --name Tiwanaku --dest "%WORK%\image" --input "%WORK%\input" --main-jar tiwanaku.jar --win-console %JPACKAGE_ICON% || exit /b 1

echo Compressing...
tar -a -c -f "%WORK%\app.zip" -C "%WORK%\image" Tiwanaku || exit /b 1

echo Building dist\Tiwanaku.exe...
if not exist dist mkdir dist
"%CSC%" /nologo /codepage:65001 /optimize+ /target:exe /platform:x64 /out:dist\Tiwanaku.exe ^
  /resource:"%WORK%\app.zip",app.zip ^
  /reference:System.IO.Compression.dll /reference:System.IO.Compression.FileSystem.dll ^
  %WIN32_ICON% packaging\windows\TiwanakuLauncher.cs || exit /b 1

echo Done: %~dp0dist\Tiwanaku.exe
exit /b 0
