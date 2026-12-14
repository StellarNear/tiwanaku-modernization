@echo off
rem Builds dist\Tiwanaku.apk: the game with its own Android Java runtime, for arm64 tablets (Android 10+).
rem Usage: build-apk.cmd [--skip-build]   (--skip-build reuses server\target\tiwanaku.jar)
rem        build-apk.cmd --protect-key   (sets the password of the signing key, ready to commit)
rem The first run downloads about 250 MB (Android build tools, Termux OpenJDK), cached in
rem %LOCALAPPDATA%\TiwanakuAndroidBuild. The signing key is packaging\android\tiwanaku-release.keystore;
rem its password is asked for at each build, or read from TIWANAKU_KEYSTORE_PASS.
setlocal
cd /d "%~dp0"

set "JAVA=java"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA=%JAVA_HOME%\bin\java.exe"
"%JAVA%" -version >nul 2>&1
if errorlevel 1 (
  echo Java not found. Install a JDK 25 and set JAVA_HOME.
  exit /b 1
)

if /i "%~1"=="--protect-key" (
  "%JAVA%" packaging\android\BuildApk.java --protect-key || exit /b 1
  exit /b 0
)

if /i not "%~1"=="--skip-build" (
  call "%~dp0build-fast.cmd" || exit /b 1
)
if not exist "server\target\tiwanaku.jar" (
  echo Game JAR not found. Run build-fast.cmd first.
  exit /b 1
)

rem Windows-ROOT: trust the same certificates as Windows (needed behind TLS-inspecting proxies).
"%JAVA%" -Djavax.net.ssl.trustStoreType=Windows-ROOT packaging\android\BuildApk.java || exit /b 1
exit /b 0
