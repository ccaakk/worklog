@echo off
setlocal
cd /d "%~dp0"

if defined WORKLOG_JAVA_HOME set "JAVA_HOME=%WORKLOG_JAVA_HOME%"
if exist "%USERPROFILE%\.jdks\ms-21.0.12.1\bin\java.exe" set "JAVA_HOME=%USERPROFILE%\.jdks\ms-21.0.12.1"
if "%JAVA_HOME%"=="" (
  echo Need Java 21: set JAVA_HOME to a JDK 21 directory, for example %%USERPROFILE%%\.jdks\ms-21.0.12.1
  exit /b 1
)
echo Using JAVA_HOME=%JAVA_HOME%
call "%~dp0mvnw.cmd" -q spring-boot:run
