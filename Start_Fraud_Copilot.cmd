@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1

if not exist "mvnw.cmd" goto missing_project
if not exist "pom.xml" goto missing_project

if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\javac.exe" set "JAVA_HOME="
if not defined JAVA_HOME (
    where.exe javac.exe >nul 2>nul
    if errorlevel 1 if exist "%ProgramFiles%\Android\Android Studio\jbr\bin\javac.exe" (
        set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"
    )
)

if defined JAVA_HOME (
    "%JAVA_HOME%\bin\java.exe" -version
) else (
    where.exe javac.exe >nul 2>nul
    if errorlevel 1 goto missing_jdk
    java.exe -version
)
if errorlevel 1 goto missing_jdk
if /I "%~1"=="--check" (
    popd
    exit /b 0
)

echo.
echo Fraud Copilot URL: http://127.0.0.1:8080/
echo Maven may download dependencies on the first launch.
echo Keep this window open to keep the server running.
echo.

set "MAVEN_OPTS=--enable-native-access=ALL-UNNAMED"
start "" /b "%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -WindowStyle Hidden -Command "$until = (Get-Date).AddMinutes(5); while ((Get-Date) -lt $until) { try { $case = Invoke-RestMethod -Uri 'http://127.0.0.1:8080/api/cases/CASE-TX-105' -TimeoutSec 2 -ErrorAction Stop; if ($case.investigation.id -eq 'CASE-TX-105') { Start-Process 'http://127.0.0.1:8080/'; break } } catch { }; Start-Sleep -Seconds 2 }" >nul 2>nul
call ".\mvnw.cmd" spring-boot:run
set "launcherExit=%errorlevel%"
if not "%launcherExit%"=="0" (
    echo.
    echo Fraud Copilot could not start. Review the Maven or server error above.
    pause
)
popd
exit /b %launcherExit%

:missing_project
echo Keep this file inside the fraud-copilot folder, next to pom.xml and mvnw.cmd.
goto failed

:missing_jdk
echo Install JDK 17 or point JAVA_HOME to a supported JDK, then try again.

:failed
pause
popd
exit /b 1
