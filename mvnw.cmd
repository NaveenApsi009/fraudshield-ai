@echo off
setlocal
cd /d "%~dp0"
if defined JAVA_HOME (
    "%JAVA_HOME%\bin\java.exe" ".mvn\wrapper\WrapperBootstrap.java" "%CD%" %*
) else (
    java ".mvn\wrapper\WrapperBootstrap.java" "%CD%" %*
)
exit /b %ERRORLEVEL%
