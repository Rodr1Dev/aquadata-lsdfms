@echo off
rem Prueba E2E de la interfaz web contra backend real (requiere Node 18+ y Chrome/Edge).
rem Genera resultados\e2e_web.txt y capturas resultados\ui_*.png.
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin
node herramientas\e2e_web.mjs %*
if errorlevel 1 echo PRUEBA E2E WEB FALLIDA

:fin
echo.
pause
