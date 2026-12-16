# AquaData LSDFMS — Proyecto final

Repositorio del proyecto **AquaData LSDFMS** para el curso de Programación Concurrente y Paralela: indexación (`INDEX`) y compactación (`PACK`) paralelas de un repositorio de archivos de acceso directo, aplicado a la bitácora de monitoreo de calidad del agua del río Rímac.

| Ruta | Contenido |
|---|---|
| `proyecto-simulador/` | Aplicación Java 17 sin librerías externas: motor LSDFMS, CLI, API HTTP, interfaz web, pruebas E2E, Dockerfile y scripts de despliegue. Ver `proyecto-simulador/README.md`. |
| `aquadata_adaptation_docs/` | Especificación de adaptación (`SPECS.md`), README objetivo, reglas de estilo (`CODESTYLE.md`) y roadmap con el estado de cada fase (`ROADMAP.md`). |
| `proyecto-simulador/docs/` | Auditoría inicial, modelo de datos, contrato de la API, informe final y guía de despliegue cloud. |
| `proyecto-simulador/resultados/` | Evidencia repetible: artefactos E2E (local, API web y contenedor), benchmark serial/paralelo, salida de la demo y capturas de la interfaz. |

## Inicio rápido

```bat
cd proyecto-simulador
compilar.bat
java -cp out lsdfms.Main generar --archivos 8 --mb 64
java -cp out lsdfms.Main index
java -cp out lsdfms.Main servidor-web
```

Luego abrir `http://127.0.0.1:8080`. La prueba completa se ejecuta con `java -cp out lsdfms.Main e2e`. El despliegue en un servidor virtual cloud está en `proyecto-simulador/docs/DESPLIEGUE_CLOUD.md`.
