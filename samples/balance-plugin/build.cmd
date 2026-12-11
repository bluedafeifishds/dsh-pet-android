@echo off
rem Build the sample plugin into a .dshplugin.zip (Windows, no extra tools beyond JDK + Android build-tools).
rem ASCII-only on purpose: Chinese rem lines break cmd.exe parsing.
rem
rem Usage:  build.cmd
rem Output: out\com.example.balance.zip
rem
rem Prerequisite: the host app has been built once, so the plugin API classes exist at
rem   android\app\build\tmp\kotlin-classes\debug
rem That directory is used as javac -cp / d8 --classpath, so the plugin links against the
rem EXACT same interface classes the host loads at runtime.
setlocal
set HERE=%~dp0
set REPO=%HERE%..\..
set JAVA_HOME=D:\DSH-Test\toolchain\jdk17
set D8=D:\DSH-Test\android-sdk\build-tools\36.0.0\d8.bat
set API=%REPO%\android\app\build\tmp\kotlin-classes\debug

if not exist "%API%\com\bigfish\dshpet\plugin\api\BalanceProvider.class" (
  echo [FAIL] plugin API classes not found. Build the host app first: tmp\build.cmd
  exit /b 1
)

rmdir /s /q "%HERE%out" 2>nul
mkdir "%HERE%out\classes" 2>nul
mkdir "%HERE%out\dex" 2>nul

echo [1/4] javac
"%JAVA_HOME%\bin\javac.exe" -encoding UTF-8 --release 11 -cp "%API%" -d "%HERE%out\classes" "%HERE%src\com\example\balance\BalancePlugin.java" > "%HERE%out\javac.log" 2>&1
if errorlevel 1 (
  echo [FAIL] javac failed, see out\javac.log
  exit /b 1
)

echo [2/4] jar
"%JAVA_HOME%\bin\jar.exe" cf "%HERE%out\plugin.jar" -C "%HERE%out\classes" . > "%HERE%out\jar.log" 2>&1
if errorlevel 1 (
  echo [FAIL] jar failed, see out\jar.log
  exit /b 1
)

echo [3/4] d8 --min-api 30
call "%D8%" --min-api 30 --lib "%API%" --classpath "%API%" --output "%HERE%out\dex" "%HERE%out\plugin.jar" > "%HERE%out\d8.log" 2>&1
if not exist "%HERE%out\dex\classes.dex" (
  echo [FAIL] d8 did not produce classes.dex, see out\d8.log
  exit /b 1
)

echo [4/4] zip
copy /y "%HERE%manifest.json" "%HERE%out\dex\manifest.json" >nul
"%JAVA_HOME%\bin\jar.exe" cfM "%HERE%out\com.example.balance.zip" -C "%HERE%out\dex" . > "%HERE%out\zip.log" 2>&1
if errorlevel 1 (
  echo [FAIL] zip failed, see out\zip.log
  exit /b 1
)

echo OK: %HERE%out\com.example.balance.zip
endlocal
