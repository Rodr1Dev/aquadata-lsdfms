# Evidencias reproducibles y verificación

**Fecha de los artefactos:** 2026-12-16
**Entorno de ejecución:** Windows 11, AMD Ryzen 7 7435HS (8 núcleos físicos, 16 lógicos), 11.7 GB RAM, SSD, OpenJDK 17.0.16, Chrome headless, Node v24.15.0.

Todos los artefactos se regeneran con comandos documentados; los hashes SHA-256 corresponden a la versión entregada en el repositorio.

## 1. Comandos de reproducción

```bat
cd proyecto-simulador
compilar.bat

rem 1) E2E del motor (5 x 16 MB, 8 hilos)
java -cp out lsdfms.Main e2e --dir datos_e2e --salida resultados\e2e_aquadata.txt --archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos 8

rem 2) E2E de la interfaz web real con Chrome headless
node herramientas\e2e_web.mjs

rem 3) Repositorio principal de demostracion (5 x 64 MB) y benchmark real
java -cp out lsdfms.Main generar   --dir datos --archivos 5 --mb 64 --hilos 8
java -cp out lsdfms.Main index     --dir datos --hilos 8
java -cp out lsdfms.Main purgar    --dir datos --parametro 7 --hilos 8
java -cp out lsdfms.Main pack      --dir datos --hilos 8
java -cp out lsdfms.Main benchmark --dir datos --hilos 1,2,4,8 --repeticiones 3
java -cp out lsdfms.Main verificar --dir datos --hilos 8
```

## 2. Artefactos principales y checksums

| Artefacto | Bytes | SHA-256 | Resultado / contenido |
|---|---|---|---|
| `resultados/e2e_aquadata.txt` | 5 898 | `59acc1c7651701840084868160f2e8af66de04ed9e9ab8d83c0400700b0ad09c` | **PASS** — E2E motor 5×16 MB, 683 845 registros; INDEX serial 980 ms vs paralelo 675 ms (1.45×), huella idéntica de los 5 índices; purga 65 584 registros de plomo; PACK pre-commit y mid-commit con roll-forward; 618 261 activos preservados (suma/xor de ids idénticos); servidor 960/960 respuestas, 0 errores; catálogo corrompido reconstruido; verificación final 0 errores. |
| `resultados/e2e_web.txt` | 6 039 | `03a4632180e529b2e339436663f514a4dcfefe00d64225f1acc477b187b20b82` | **PASS** — 30+ comprobaciones de interfaz real contra backend (generar, INDEX, consultas, estaciones, archivos, purgar, PACK, verificar, índices, monitoreo, benchmark, reportes, configuración); 0 errores de consola, 0 excepciones JS, 0 peticiones externas. |
| `resultados/benchmark.csv` | 289 | `0c6de897bf46179ac19a7af3bdf5aa7956b9a02d2481115f506fd695ad925ea6` | Tiempos reales 5×64 MB (289 MB, 2 457 788 registros tras PACK), mejor de 3: INDEX 1.57× con 4 hilos; PACK 1.23× con 8 hilos. |
| `resultados/historial.jsonl` | 10 139 | `a17e334400280056f1594e472340f9d088ad9939567da4e15fdfa952b971288f` | 25 operaciones reales registradas (CLI y UI) con fecha, duración, parámetros, estado, resumen y métricas. |
| `resultados/legacy_v1/baseline_e2e_inicial.txt` | 3 027 | `801028b8111f3b421cddb6201b432989e70952a0c7da316a5bb4bd1e3c00b28c` | Línea base v1 (time-sharing) **PASS** previa a la adaptación; conservada como evidencia histórica. |

## 3. Capturas de la interfaz (repositorio final 5×64 MB)

Generadas con Chrome headless a 1440×1000 sobre `datos` (5 archivos, 2 457 788 registros activos, 289 MB, 5/5 índices actualizados):

| Captura | Bytes | SHA-256 |
|---|---|---|
| `resultados/capturas/inicio.png` | 444 790 | `0dc8e57f95743f8365cc29fbcae664fb6841872441ccac607d1414257cb88fad` |
| `resultados/capturas/mediciones.png` | 176 082 | `bf5fd9a5daf8f55b86ddd398942106a41dfbfb2c824c4b88d91e8af0113a40ba` |
| `resultados/capturas/puntos.png` | 218 278 | `a264f891d66861ca9dcc9a75f862ff84d274b6a1a66125be550fd523a66f4188` |
| `resultados/capturas/archivos.png` | 220 300 | `0a2db70e14af292d44cfc7060dbbe4a9e3658fbbc8b214e0b9626a3ec315d3b7` |
| `resultados/capturas/indices.png` | 204 626 | `ed5f11d86ebf68c40e074666d350272057c8d54f33a1f45dc7cb20f435bb9792` |
| `resultados/capturas/procesamiento.png` | 211 435 | `4eecf86b94fbdc3f84e2b315cd220a87d9541754d390ed22bc500f7632fe1ec9` |
| `resultados/capturas/monitoreo.png` | 235 748 | `d4386ef7652788e8da235e80d2affe024d4d71cdf2c8f05a879aeecec54c3eb6` |
| `resultados/capturas/reportes.png` | 251 782 | `ade424b1b7ff39672f361a7dbdf42c089cb30adbbc2b03606462026ba12511e6` |
| `resultados/capturas/configuracion.png` | 220 624 | `b169dd13417857da74a316807d141271f2173db6f546f5f3c7ef68c330a30068` |

Capturas adicionales del recorrido E2E web (generadas automáticamente por `herramientas/e2e_web.mjs` sobre un repositorio nuevo de 3×4 MB): `resultados/ui_e2e_*.png` (inicio, mediciones con resultados, puntos, archivos con inspección, índices, procesamiento en generar/index/purgar/pack/verificar, monitoreo, reportes, configuración).

## 4. Verificaciones manuales adicionales ejecutadas

- **Compilación limpia** con `javac -encoding UTF-8 -d out src\lsdfms\*.java`: exit 0.
- **API HTTP** (servidor local puerto 8099, repositorio temporal): `/health` 200; `/` y `/css/estilos.css` 200; `POST /api/operaciones` generar → 202 y estado `COMPLETADO` con 4 logs reales y 2/2 tareas; INDEX → 5 índices `completos=true`; `/api/consultas?campo=parametro&clave=2&limite=2` → total 3 005, mostrados 2, 18 lecturas de índice; `/api/estaciones` → 12 estaciones; `/api/config`, `/api/monitoreo`, `/api/historial` con datos reales.
- **Recuperación manual por CLI** (repositorio de prueba 2×2 MB): `pack --fallo mid` dejó `pack.journal`; `recuperar` completó F001/F002 por roll-forward, reconstruyó los 5 índices y terminó con `journalRecuperado=true`; `verificar` posterior `CORRECTO`.
- **Docker/cloud:** el daemon de Docker no estaba en ejecución en el entorno y no hay credenciales de nube ni topología confirmada; no se ejecutó despliegue remoto. Ver `docs/DESPLIEGUE.md` y la fase 8 del roadmap.

## 5. Limitaciones conocidas

- El benchmark mide un solo equipo con un solo disco SSD; los tiempos absolutos y speedups son sensibles a la carga del sistema operativo, caché y antivirus. Los resultados de `benchmark.csv` son el mejor de 3 corridas consecutivas.
- La prueba E2E web requiere Node 22+ y Chrome/Edge (herramienta de verificación, no dependencia de la aplicación).
- El despliegue cloud multi-nodo (Opción B) no está implementado; la Opción A (un servidor virtual) está preparada con Dockerfile/systemd pero no desplegada en un proveedor.
- El volumen de 20 GB no fue probado en este equipo (espacio/tiempo); la arquitectura usa E/S por bloques y ordenamiento externo acotado, y el disco de prueba fue 320 MB → 289 MB. Ver informe final.
