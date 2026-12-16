@echo off
rem Abre el menu interactivo del LSDFMS (trabaja sobre la carpeta .\datos)
cd /d "%~dp0"
if not exist out\lsdfms\Main.class call "%~dp0compilar.bat"
if errorlevel 1 goto fin
java -cp out lsdfms.Main

:fin
echo.
pause
