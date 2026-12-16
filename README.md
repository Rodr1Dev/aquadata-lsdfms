# AquaData LSDFMS — Proyecto final

Repositorio del proyecto **AquaData LSDFMS** para el curso de Programación Concurrente y Paralela.

| Ruta | Contenido |
|---|---|
| `proyecto-simulador/` | Aplicación Java (motor LSDFMS, CLI, API HTTP, interfaz web y pruebas E2E). Ver `proyecto-simulador/README.md`. |
| `aquadata_adaptation_docs/` | Especificación de adaptación (`SPECS.md`), README objetivo, reglas de estilo (`CODESTYLE.md`) y roadmap (`ROADMAP.md`). |
| `proyecto-simulador/docs/` | Auditoría inicial, modelo de datos, informe final y guías operativas. |
| `proyecto-simulador/resultados/` | Evidencia repetible: artefactos E2E, benchmark, capturas de la interfaz e historial. |

## Inicio rápido

```bat
cd proyecto-simulador
compilar.bat
java -cp out lsdfms.Main servidor-web --dir datos --puerto 8080
```

Luego abrir `http://127.0.0.1:8080`. En `proyecto-simulador/README.md` están los comandos de línea de comandos, pruebas E2E, recuperación ante fallos y despliegue.
