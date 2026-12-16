# AquaData LSDFMS — Proyecto final

Repositorio del proyecto **AquaData LSDFMS** para el curso de Programación Concurrente y Paralela: gestión de archivos de datos a gran escala con **INDEX()** y **PACK()** paralelos, aplicada al monitoreo de la **calidad del agua del río Rímac**.

| Ruta | Contenido |
|---|---|
| `proyecto-simulador/` | Aplicación Java 17 (motor LSDFMS, CLI, API HTTP, interfaz web, pruebas E2E y artefactos). Empezar por `proyecto-simulador/README.md`. |
| `proyecto-simulador/docs/` | Auditoría inicial, modelo de datos v2, contrato de API, guía de despliegue, evidencias e informe final. |
| `proyecto-simulador/resultados/` | Evidencia repetible: E2E del motor (`e2e_aquadata.txt`), E2E web (`e2e_web.txt`), `benchmark.csv`, `historial.jsonl` y capturas. |
| `aquadata_adaptation_docs/` | Especificación de adaptación (`SPECS.md`), README objetivo, reglas de estilo (`CODESTYLE.md`) y roadmap actualizado (`ROADMAP.md`). |

## Inicio rápido

```bat
cd proyecto-simulador
compilar.bat
web.bat
```

Abrir `http://127.0.0.1:8080` y usar **Procesamiento** para generar datos, ejecutar INDEX, consultar en **Mediciones**, purgar, compactar con PACK y verificar. La línea de comandos y las pruebas E2E están en `proyecto-simulador/README.md`.

## Evidencia principal

- `proyecto-simulador/resultados/e2e_aquadata.txt`: **PASS** — 5×16 MB, 683 845 registros, INDEX serial vs paralelo con huella idéntica, 5 índices, purga lógica, PACK con fallos simulados pre/mid-commit y recuperación, servidor concurrente 960/960 respuestas sin errores, catálogo reconstruido y verificación final.
- `proyecto-simulador/resultados/e2e_web.txt`: **PASS** — recorrido completo de la interfaz real con Chrome headless (generar, INDEX, consultas, archivos, purgar, PACK, verificar, monitoreo, benchmark, reportes, configuración), sin errores de consola ni peticiones externas.
- `proyecto-simulador/resultados/benchmark.csv`: speedup real sobre 5×64 MB (2,7 M registros): INDEX 1.57× con 4 hilos, PACK 1.23× con 8 hilos.
- `proyecto-simulador/docs/INFORME_FINAL.md`: informe académico completo.
