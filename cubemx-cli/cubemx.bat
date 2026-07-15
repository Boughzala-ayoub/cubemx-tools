@echo off
rem Launcher for the cubemx CLI. Put this on your PATH.
rem Optionally set CUBEMX_HOME to your STM32CubeMX install dir.
setlocal
set "JAR=%~dp0target\cubemx.jar"
if not exist "%JAR%" set "JAR=%~dp0cubemx.jar"
java -jar "%JAR%" %*
