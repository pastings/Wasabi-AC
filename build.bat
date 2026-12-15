@echo off
rem Wasabi build script (Windows). Needs a JDK 8 or newer: JAVA_HOME set, or javac/jar on PATH.
rem Usage: build.bat          build build\Wasabi.jar
rem        build.bat test     build, then run the offline tests
rem        build.bat report   build, then retrain every experiment and write report.md (a few minutes)
setlocal enabledelayedexpansion
cd /d "%~dp0"

set "JAVAC=javac"
set "JAR=jar"
set "JAVA=java"
if defined JAVA_HOME (
  set "JAVAC=%JAVA_HOME%\bin\javac"
  set "JAR=%JAVA_HOME%\bin\jar"
  set "JAVA=%JAVA_HOME%\bin\java"
)
rem Without JAVA_HOME, 'javac' may come from Oracle's javapath shim, which has no 'jar': look for a JDK.
if not defined JAVA_HOME (
  where jar >nul 2>nul || for /d %%D in ("%ProgramFiles%\Java\jdk*") do if exist "%%D\bin\jar.exe" set "JAR=%%D\bin\jar.exe"
)

set "API=lib\spigot-api-1.8.8-shaded.jar"
if not exist "%API%" (
  echo [Wasabi] Missing %API%. See README.md, section "Building".
  goto :fail
)

rem --release 8 needs JDK 9+; a JDK 8 compiles Java 8 bytecode by default.
set "RELEASE=--release 8"
"%JAVAC%" -version 2>&1 | findstr /r /c:"javac 1\.8" >nul && set "RELEASE=-source 8 -target 8"

if exist build\classes rmdir /s /q build\classes
mkdir build\classes
if exist build\sources.txt del build\sources.txt
for /r src\main\java %%f in (*.java) do echo "%%f">> build\sources.txt
set "SOURCES=build\sources.txt"
rem javac argument files need forward slashes or escaped backslashes
powershell -NoProfile -Command "(Get-Content build\sources.txt) -replace '\\','/' | Set-Content -Encoding ASCII build\sources.txt"

echo [Wasabi] Compiling...
"%JAVAC%" %RELEASE% -encoding UTF-8 -nowarn -cp "%API%" -d build\classes @build\sources.txt
if errorlevel 1 (
  echo [Wasabi] Compilation failed.
  goto :fail
)
copy /y src\main\resources\plugin.yml build\classes\ >nul
copy /y src\main\resources\config.yml build\classes\ >nul
copy /y src\main\resources\evidence.html build\classes\ >nul

if exist build\Wasabi.jar del build\Wasabi.jar
"%JAR%" cf build\Wasabi.jar -C build\classes .
if errorlevel 1 (
  echo [Wasabi] Packaging failed.
  goto :fail
)
echo [Wasabi] Built build\Wasabi.jar

rem The network collector: pure Java, no Bukkit (it only uses the ML classes)
if exist build\collector-classes rmdir /s /q build\collector-classes
mkdir build\collector-classes
"%JAVAC%" %RELEASE% -encoding UTF-8 -nowarn -cp build\classes -d build\collector-classes src\collector\java\dev\wasabi\collector\Collector.java src\collector\java\dev\wasabi\collector\CollectorTrainer.java
if errorlevel 1 (
  echo [Wasabi] Collector compilation failed.
  goto :fail
)
if exist build\WasabiCollector.jar del build\WasabiCollector.jar
"%JAR%" cfe build\WasabiCollector.jar dev.wasabi.collector.Collector -C build\collector-classes . -C build\classes dev/wasabi/ml -C build\classes dev/wasabi/util/MathUtil.class
if errorlevel 1 (
  echo [Wasabi] Collector packaging failed.
  goto :fail
)
echo [Wasabi] Built build\WasabiCollector.jar

if /i "%1"=="report" (
  "%JAVA%" -cp "build\classes" dev.wasabi.ml.report.TrainingReport .
  if errorlevel 1 goto :fail
)

if /i "%1"=="test" (
  if exist build\test-classes rmdir /s /q build\test-classes
  mkdir build\test-classes
  "%JAVAC%" %RELEASE% -encoding UTF-8 -nowarn -cp "%API%;build\classes;build\collector-classes" -d build\test-classes src\test\java\dev\wasabi\prediction\SimTest.java src\test\java\dev\wasabi\prediction\EngineTest.java src\test\java\dev\wasabi\prediction\CoreTest.java src\test\java\dev\wasabi\prediction\CheatTest.java src\test\java\dev\wasabi\prediction\MLTest.java src\test\java\dev\wasabi\prediction\AimTest.java src\test\java\dev\wasabi\prediction\EvidenceTest.java src\test\java\dev\wasabi\prediction\InsightTest.java src\test\java\dev\wasabi\prediction\NetworkTest.java
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.SimTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.EngineTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.CoreTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.CheatTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.MLTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.AimTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.EvidenceTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\test-classes" dev.wasabi.prediction.InsightTest
  if errorlevel 1 goto :fail
  "%JAVA%" -cp "%API%;build\classes;build\collector-classes;build\test-classes" dev.wasabi.prediction.NetworkTest
  if errorlevel 1 goto :fail
)
endlocal
exit /b 0

rem exit /b inside a parenthesised block loses the exit code when the script is run directly (not via
rem 'call'): every failure jumps here so CI and PowerShell see 1.
:fail
endlocal
exit /b 1
