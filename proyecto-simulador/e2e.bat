@echo off
rem Prueba E2E del LSDFMS: generar -> INDEX -> purgar -> PACK -> servidor de consultas -> verificar
rem Artefacto repetible: resultados\servidor_e2e.txt
rem Uso:  e2e.bat [--archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos N]
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin

java -cp out lsdfms.Main e2e --dir datos_e2e %*
if errorlevel 1 echo PRUEBA E2E FALLIDA

:fin
echo.
pause
