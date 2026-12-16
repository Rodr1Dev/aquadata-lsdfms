@echo off
rem Compila todos los fuentes a la carpeta out\ (requiere JDK 17 o superior en el PATH)
cd /d "%~dp0"
if exist out rmdir /s /q out
mkdir out
javac -encoding UTF-8 -d out src\lsdfms\*.java
if errorlevel 1 (
    echo.
    echo La compilacion fallo. Verifique que el JDK 17+ este instalado: javac -version
    exit /b 1
)
echo Compilado correctamente en out\
