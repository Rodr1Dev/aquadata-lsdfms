@echo off
rem Prueba E2E de AquaData LSDFMS: generar -> acceso directo -> INDEX serial/paralelo -> catalogo ->
rem purga -> PACK interrumpido + recuperacion -> reindexacion -> verificacion -> servidor de consultas
rem Artefacto repetible: resultados\e2e_aquadata.txt
rem Uso:  e2e.bat [--archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos N]
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin

java -cp out lsdfms.Main e2e --dir datos_e2e %*
if errorlevel 1 echo PRUEBA E2E FALLIDA

:fin
echo.
pause
