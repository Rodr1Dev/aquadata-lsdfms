@echo off
rem Inicia la interfaz web + API HTTP de AquaData LSDFMS en http://127.0.0.1:8080
rem Uso: web.bat [puerto] [carpeta_datos]
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin

set PUERTO=%~1
if "%PUERTO%"=="" set PUERTO=8080
set DIR=%~2
if "%DIR%"=="" set DIR=datos

echo Abra http://127.0.0.1:%PUERTO% en el navegador. Ctrl+C para detener.
java -cp out lsdfms.Main servidor-web --dir "%DIR%" --resultados resultados --web web --puerto %PUERTO% --host 127.0.0.1

:fin
echo.
pause
