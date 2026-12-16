@echo off
rem Prueba E2E completa de AquaData LSDFMS:
rem   generar -> INDEX serial vs paralelo -> consultas 5 indices -> purga logica ->
rem   PACK con fallo pre-commit y mid-commit + recuperacion -> servidor concurrente ->
rem   catalogo corrupto + reconstruccion -> verificacion final.
rem Artefacto repetible: resultados\e2e_aquadata.txt
rem Uso:  e2e.bat [--archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos 8]
cd /d "%~dp0"
call "%~dp0compilar.bat"
if errorlevel 1 goto fin

java -cp out lsdfms.Main e2e --dir datos_e2e --salida resultados\e2e_aquadata.txt %*
if errorlevel 1 echo PRUEBA E2E FALLIDA

:fin
echo.
pause
