@echo off
rem Recorrido completo AquaData: generar -> INDEX -> buscar -> purgar -> PACK -> verificar
rem Uso:  demo.bat [carpeta_de_datos] [archivos] [MB_por_archivo]
rem Ej.:  demo.bat                      (5 archivos de 16 MB en .\datos)
rem       demo.bat C:\lsdfms_datos 8 64
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin

set DIR=%~1
if "%DIR%"=="" set DIR=datos
set ARCHIVOS=%~2
if "%ARCHIVOS%"=="" set ARCHIVOS=5
set MB=%~3
if "%MB%"=="" set MB=16

java -cp out lsdfms.Main demo --dir "%DIR%" --archivos %ARCHIVOS% --mb %MB%

:fin
echo.
pause
