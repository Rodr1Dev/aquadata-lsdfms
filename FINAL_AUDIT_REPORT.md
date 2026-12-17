# Informe final de auditoría y remediación — AquaData LSDFMS (versión Rímac)

**Rama:** `rimac-cloud` del fork `Rodr1Dev/aquadata-lsdfms`
**Base auditada:** `a2fea75` (auditoría del 16/12/2026, informe `FINAL_AUDIT_REPORT.md` en `tejedasebastian/aquadata-lsdfms`, commit `456c622`)
**Remediación:** commits `f9c975b` a `HEAD` de esta rama (ver §6)
**Fecha:** 17/12/2026
**Despliegue:** `http://4.155.211.134:8080` (Azure for Students, `aquadata-vm`, `Standard_B4s_v2`, 4 vCPU sobre 2 núcleos físicos)

## 1. Veredicto

**LISTO PARA LA SUSTENTACIÓN. Los defectos técnicos HIGH y MEDIUM están corregidos y verificados con ejecución.** Los cuatro HIGH quedan así: H1, H2 y H4 corregidos con evidencia; H3 no es un defecto de software sino una confirmación pendiente del profesor, y se mantiene aparte (§5). De los MEDIUM, M1 a M10 están corregidos y M11 (documentación y artefactos desactualizados) quedó resuelto al regenerar los artefactos con el código corregido y reescribir las cifras. Algunos LOW quedan abiertos, con su justificación en §4.

| Pregunta | Respuesta |
|---|---|
| ¿El software funciona y es coherente? | Sí. La verificación pasa antes y después de PACK, todas las rutas de consulta dan el mismo resultado, la recuperación repara una purga cortada y rechaza datos corruptos, y el repositorio queda protegido contra dos procesos escritores. |
| ¿Cumple los requisitos escritos del profesor? | Sí (A1–A15 de la auditoría), con las salvedades de interpretación de §5, que no dependen del código. |
| ¿Escala al volumen de referencia? | Se ejecutó el ciclo completo con 20,6 GB (89 215 753 registros): INDEX con fusión por niveles, búsquedas, verificación, purga y PACK, con verificación correcta en cada paso. |
| ¿Qué falta? | Las respuestas del profesor de §5 y los LOW de §4. Nada de eso bloquea la demostración. |

## 2. Método

- Cada hallazgo se corrigió en el código del repositorio y se verificó ejecutando el escenario que lo reproducía, sobre carpetas aisladas (`datos_e2e`, `datos_web`, carpetas temporales). No se usaron los datos de la VM para pruebas destructivas fuera del script de evidencia, que regenera el repositorio de demostración y lo restaura al final.
- Las pruebas nuevas se agregaron a las E2E existentes (`PruebaE2E`, `PruebaWeb`), según la política de pruebas del proyecto (`aquadata_adaptation_docs/CODESTYLE.md` §10): escenarios de dificultad media y alta, artefacto repetible y código de salida distinto de 0 si algo falla.
- Ninguna métrica se estimó. El benchmark local de 1 GB se repitió con el código corregido y el equipo en reposo (Google Drive detenido durante la medición). En el NVMe del sistema no hubo corridas válidas: está al 90 % (89 GB libres de 930) y su escritura cae a 110-200 MB/s a mitad de la corrida; esas corridas se descartaron. La repetición válida está en `resultados/benchmark_disco_secundario.csv`, sobre un segundo disco que sostiene unos 460 MB/s. `benchmark.csv` conserva la medición de `a2fea75` en el NVMe, sobre el mismo dataset (SHA-256 del índice `302fde2e…`).

## 3. Estado de los hallazgos HIGH y MEDIUM

| ID | Hallazgo | Estado | Corrección | Evidencia ejecutada |
|---|---|---|---|---|
| H1 | Tras purgar o eliminar, `verificar` fallaba; CLI `buscar`, `ServidorConsultas` y `/api/estaciones` devolvían o contaban eliminados; `indiceVigente` seguía en `true` | **Corregido** | Contrato único: el índice solo contiene activos. `Eliminador.purgar` y `eliminarPorId` reconstruyen el índice al terminar. `Indice.abrir` rechaza un índice cuyas entradas no coinciden con los activos del catálogo (eliminaciones posteriores al último INDEX), y el estado del servidor se calcula abriendo el índice | `e2e_aquadata.txt` paso 5: estación 103 solo devuelve sus fichas tras la purga; baja por id; conteos de las 5 columnas = recorrido secuencial; **VERIFICAR entre purga y PACK: 0 errores**. `e2e_web.txt` §5: misma comprobación por la API. Verificado también en la interfaz (Procesamiento → Purgar → Verificar: "repositorio consistente"). A 20 GB: verificar correcto con 81 972 628 activos tras la purga |
| H2 | `AQUADATA_BENCH_DIR` borraba todos los archivos regulares de la carpeta configurada | **Corregido** | La copia va a la subcarpeta `copia-benchmark` con un archivo marcador; solo se borran los archivos que crea la copia (y se informan los ajenos); si la subcarpeta existe sin marcador y no está vacía, el benchmark falla; el servidor no arranca si la carpeta coincide con los datos, los resultados o la interfaz, o los contiene, o está dentro de ellos | Prueba manual registrada en esta remediación: benchmark por la API con `ajeno.txt` en la carpeta base → completado y `ajeno.txt` intacto; subcarpeta ajena no vacía → operación FALLIDA con mensaje claro; arranque con la carpeta de datos como `AQUADATA_BENCH_DIR` → rechazado. `e2e_aquadata.txt` paso 9 cubre la validación de rutas. En Azure el benchmark por la API corrió con la nueva copia (`benchmark_cloud.csv`) |
| H3 | Ranuras fijas, índice único y topología de un servidor justificados con notas orales no disponibles | **No es defecto de software: requiere confirmación (§5)** | La documentación ya no las presenta como requisitos confirmados por escrito; el ROADMAP lo indica | — |
| H4 | 20 GB no probado; el merge k-vías abría un descriptor por run (~1 750 a 20 GB) | **Corregido y ejecutado** | `Indexador.reducir`: cada hilo de fase 2 abre como máximo 64 runs y fusiona por niveles, borrando los runs ya fusionados | `e2e_aquadata.txt` paso 3: fusión por niveles forzada con límite 2 → índice idéntico al serial (SHA-256). `escala_20gb.txt`: 20 × 1 GB, 89 215 753 registros, 353 tramos, INDEX 263 s, buscar id 4,6 ms, verificar correcto, purga + reindexación, PACK 1 713 MB recuperados + reindexación, verificar correcto |
| M1 | Benchmark de la nube en tmpfs y en disco con datasets distintos; 5,19× por créditos de disco | **Corregido** | `desplegar.sh evidencia` copia el mismo repositorio (después de PACK) al disco de la VM, con `mktemp` y `trap`; documentación corregida | `benchmark_cloud.csv` y `benchmark_cloud_disco.csv`: mismo SHA-256 de índice `993723…`; en disco 1,0× (limita la escritura sincronizada) sin valores atípicos |
| M2 | Sin bloqueo entre procesos | **Corregido** | `Metadata.bloquear`: `FileLock` sobre `.lsdfms.lock`. El servidor lo mantiene durante toda su vida; los comandos de escritura de la consola lo piden | `e2e_aquadata.txt` paso 9: con el repositorio bloqueado, `index` en otra JVM termina con código 1 y "Otro proceso esta usando el repositorio". Probado también con el servidor web encendido |
| M3 | Purga no atómica; `recuperar` no detectaba el corte y PACK quedaba bloqueado; `recuperar` declaraba coherente un registro corrupto | **Corregido** | Marcas con `fsync` antes de la cabecera; `Recuperador.reconciliar` recuenta las marcas reales, corrige la cabecera y retira el índice desfasado; un registro corrupto hace fallar la recuperación | `e2e_aquadata.txt` paso 5: marca escrita sin cabecera → "cabecera corregida", índice retirado, PACK posterior correcto. Paso 9: registro con longitud imposible → recuperar falla |
| M4 | Con token, la cabecera `Host` no se validaba (DNS rebinding) | **Corregido** | `Host` validado siempre contra loopback más `AQUADATA_HOSTS`; `Origin` debe estar permitido y coincidir con `Host` | `e2e_web.txt` §7 (servidor con token): `Host: atacante.example` → 421. Azure en vivo: `Host: evil.example` → 421, IP pública → 200 |
| M5 | Deadlock de `ServidorConsultas` con `--hilos 0` o si fallaban todos los servidores | **Corregido** | Validación de clientes e hilos; el índice se abre antes de lanzar hilos; un servidor que falla cierra los buzones | `e2e_aquadata.txt` paso 9: 0 hilos y 0 clientes → error inmediato. CLI `servidor --hilos 0` termina al instante con exit 1 |
| M6 | Token en argumentos de curl, token sin validar en un archivo usado con `source`, Docker como root, systemd sin endurecer, curl no siempre instalado, evidencia destructiva sin confirmar | **Corregido** (TLS: ver §4) | `operacion.sh` lee solo dos claves, valida el formato y pasa el token por la configuración de curl en stdin; estado parseado con Python. `desplegar.sh` valida el token, instala curl y python3, escribe `AQUADATA_HOSTS` y pide confirmación para la evidencia. systemd con `NoNewPrivileges`, `ProtectSystem=strict` y otras protecciones. Docker con usuario `aquadata` y `HEALTHCHECK` | Despliegue en Azure: servicio activo con `ProtectSystem=strict`, `NoNewPrivileges=yes`; la evidencia completa corrió con el nuevo `operacion.sh` (8 operaciones COMPLETADO). Docker 29.9.2: `uid=999(aquadata)`, estado `healthy`, `Host` ajeno → 421. `e2e_web.txt` §7: token corto impide arrancar |
| M7 | `desplegar.sh evidencia` fallaba sin CSV (`./*.csv`); parseo JSON frágil | **Corregido** | `shopt -s nullglob` en el cálculo de sumas; parseo con Python | `bash -n` correcto; evidencia completa en Azure con exit 0 y `sha256.txt` verificable (5/5 OK). El modo compartido no se ejecutó contra una VM (no hay una VM compartida disponible); la causa del fallo (`./*.csv` sin coincidencias) ya no puede ocurrir con `nullglob` |
| M8 | Cadenas de longitud variable sin validar | **Corregido** | `Formato.validar` comprueba la estación y que cada cadena quepa en la longitud declarada | Longitud de cadena `0xFFFF` inyectada: `leer` y `verificar` rechazan el registro con "cadena 1 excede la longitud del registro" en vez de una excepción no controlada |
| M9 | `hilos` hasta 256; `Thread.start` fallido dejaba la operación bloqueada | **Corregido** | Tope `max(16, 4 × procesadores)` en CLI y API (publicado como `entorno.maxHilos`); `Operaciones.lanzar` revierte `actual` si el hilo no arranca | `e2e_aquadata.txt` paso 9: 0 y tope + 1 rechazados |
| M10 | Estado del índice tomado del catálogo aunque `indice.idx` faltara | **Corregido** | `/api/estado` (`indiceVigente`, `problemaIndice`), `/api/indices` (`completos`, `problema`), `meta` y `recuperar` abren el índice real; `recuperar` borra un índice inutilizable | `e2e_web.txt` §6: índice borrado → `indiceVigente=false`, `tamanoIndice=0`, `completos=false`, consultas 409. `e2e_aquadata.txt` paso 5. Verificado en la interfaz: KPI "Pendiente — No existe el índice" |
| M11 | Artefactos y cifras desactualizados | **Corregido** | Regenerados con el código corregido: E2E local, E2E web, demo (UTF-8, con su propio CSV), E2E en contenedor, evidencia de la nube y benchmark local. Corregidos README (401, alcance de `pack_ms`, "un hilo por archivo"), CONTRATO_API (405, vigencia, bloqueo, hosts), MODELO_DATOS, DESPLIEGUE_CLOUD ("sin rutas fijas", mismo dataset), INFORME_FINAL (742/317 µs, 537 MB, 30/33 comprobaciones, cifras de la nube) y el Word/PDF | Ver inventario §7 |

## 4. Hallazgos LOW y límites que quedan abiertos

| ID | Estado | Justificación |
|---|---|---|
| L1 CSV del benchmark sin fecha ni tamaño | Abierto | El contexto (equipo, volumen, fecha) está en el informe y la interfaz muestra la fecha del archivo; agregar columnas cambiaría el formato que consume la API |
| L2 `PruebaWeb` sin modo con token | **Corregido** | `e2e_web.txt` §7 |
| L3 Robustez de la interfaz (`prompt` del token, CSP) | Parcial | Corregido el tope de hilos y el motivo real del índice no vigente. El `prompt` del token y las cabeceras CSP no se cambiaron: no afectan la corrección de los datos |
| L4 Rutas del autor en artefactos | Mayormente corregido | Las E2E muestran la carpeta relativa. Los mensajes de error de validación de rutas siguen mostrando rutas absolutas, a propósito, porque sirven para diagnosticar |
| L5 `POST e2e` sin confirmación | Abierto | Escribe en una carpeta hermana `<datos>_e2e` y nunca toca el repositorio principal |
| L6 CSV no atómico, `--repeticiones 0`, lista de hilos vacía | **Corregido** | El CSV se escribe en un temporal y se mueve; repeticiones mínimo 1; lista vacía rechazada. Un comando desconocido sigue mostrando la ayuda con código 0 |
| L7 Detalles de implementación | Parcial | El estado del índice ya no depende solo del magic (M10) |
| L8 `fsync` del directorio y del journal | Abierto | El journal y el catálogo usan escritura en temporal con `fsync` del archivo y reemplazo atómico. Falta el `fsync` del directorio, que solo importa ante un corte de energía del sistema operativo |
| L9 Superficie HTTP | Parcial | JSON con anidamiento máximo de 32 (antes, un cuerpo malicioso podía agotar la pila). Las lecturas siguen siendo públicas por diseño |
| L10 Esquema fijo en código | Confirmación del profesor (§5.5) | — |
| L11 Docker sin imágenes fijadas por digest | Parcial | Usuario sin privilegios y `HEALTHCHECK` agregados; plantilla de entorno sin token conocido. Las imágenes base siguen con etiqueta `17-jdk`/`17-jre` |
| TLS | Abierto, documentado | El servicio habla HTTP. Para lanzar operaciones desde fuera se recomienda túnel SSH o un proxy TLS (`DESPLIEGUE_CLOUD.md`). La evidencia nunca envía el token por la red |
| Benchmark local con el código corregido | **Hecho**, con salvedad de hardware | `resultados/benchmark_disco_secundario.csv`. Para volver a medir en el NVMe hay que liberar espacio en C: (está al 90 %), dejarlo en reposo y correr `benchmark --dir datos_bench --hilos 1,2,4,8,16 --repeticiones 3` |
| Costo de reindexar al eliminar | Límite de diseño | Purgar o eliminar reconstruye el índice completo: unos 2 s con 1 GB y unos 4 minutos con 20 GB, aunque se borre un registro. Es el precio de un índice siempre exacto |

## 5. Confirmaciones pendientes del profesor (no son defectos de software)

1. **Notas orales del 19/11** ("desperdicio de memoria; trabajar con el máximo de los registros", "1 solo índice", "cada índice un hilo", "los procesos en la nube"): no están en los materiales disponibles. Si el profesor no las reconoce, el diseño sigue cumpliendo el enunciado escrito, pero hay que defender las decisiones con sus razones técnicas (INFORME_FINAL §4 y §5).
2. **Topología:** un servidor virtual con hilos (implementado) frente a varios nodos (no implementado).
3. **Estructura de índices (A8):** un `indice.idx` con cinco columnas que referencian a todos los `Fk`, frente a un índice por archivo.
4. **Formato de registros (A4):** ranuras de 248 B con ~49 % de relleno para registros de longitud variable, frente a un formato empaquetado.
5. **Parametrización del esquema:** hoy se configuran archivos, tamaño, semilla e hilos; el esquema está en el código.
6. **Datos sintéticos calibrados** frente a microdatos oficiales (ANA, OEFA, SEDAPAL).
7. **20 GB:** si era mínimo o ejemplo. Ya se ejecutó el ciclo completo con 20,6 GB; el speedup se midió con 1 GB.
8. **Cola sincronizada:** si es parte obligatoria (está implementada y probada).
9. **Fechas y formato** de la sustentación.

## 6. Commits de la remediación

| Commit | Contenido |
|---|---|
| `f9c975b` fix: keep the index consistent after logical deletion and harden recovery | H1, H2, M2–M5, M8–M10, L6, L9 |
| `d2f5772` fix: harden deployment scripts, systemd unit and container image | M6, M7, M1 (script) |
| `43e04f3` test: cover deletion before PACK, interrupted purge, locking and token mode in E2E | E2E del motor y de la API |
| `0c97b00` fix: bound open runs per INDEX merge thread with a multi-level merge | H4 |
| `0410673` test: add a scale test script for large repositories | `deploy/escala.sh` |
| `5739e2a` fix: keep the demo benchmark out of the reference benchmark CSV | La demo escribía sobre `benchmark.csv` |
| siguientes `docs:` | Artefactos regenerados, documentación, ROADMAP y este informe |

## 7. Inventario de evidencia

Todos los artefactos se generaron con el código de esta remediación. Las sumas SHA-256 de esta tabla son las de los archivos versionados; las de la nube se verifican además con `resultados/cloud/sha256.txt`.

| Artefacto | Qué es | SHA-256 (contenido versionado) |
|---|---|---|
| `resultados/e2e_aquadata.txt` | E2E del motor, local | `a1ae83b4813161203a3d525b3433887814c292d0b45cb0522d29ffe91da5b061` |
| `resultados/e2e_web.txt` | E2E de la API web, local | `86e7690a2e266eb63a853b85ca58755d12dd15c7efebc29870ab3d76a2af01a9` |
| `resultados/demo_salida.txt` | Demo completa por consola (8 × 64 MB) | `58f7dd82a51e444f7ea42e71e561e705251b9667588f8ec92f8651350faca5cc` |
| `resultados/demo_benchmark.csv` | Benchmark de la demo | `77ef54c4b99cfd9c6832f48f8ee2d1f9ade5528b804a8d452df74e035009a757` |
| `resultados/benchmark_disco_secundario.csv` | Benchmark local de 1 GB con el código corregido, disco secundario | `236d2145a0efea4031b7139fea1197be26b949518c98523e7b702fe186fe6731` |
| `resultados/benchmark.csv` | Benchmark local de 1 GB (medición de a2fea75) | `75807b1931a3ce014f9b155e253008f2e2d8a4bf4d4e0a4c357aaa8125a612b5` |
| `resultados/contenedor/e2e_aquadata_contenedor.txt` | E2E del motor en Docker | `ef13e223fedb9bbb450786d6207928102921952db73aec0265a30c80306d70e0` |
| `resultados/escala_20gb.txt` | Ciclo completo con 20,6 GB | `2f5b2aa651c8604bbd5f854608f4307d0c378e9432f29622d18fabc286215223` |
| `resultados/cloud/e2e_aquadata_cloud.txt` | E2E del motor en Azure | `f1a31d867a4fe1f45fe04e9d9d2d37676897ddf621a25cd0c48e464c6bea0b27` |
| `resultados/cloud/evidencia_cloud.txt` | Operaciones por la API en Azure | `4f60820ccf72809bb96135cc4bd3b21885f42686e8cfebce8b41686611085ffe` |
| `resultados/cloud/historial_cloud.jsonl` | Historial acumulado del servidor de Azure | `61b68834de9bb5feca2d910d3991466e81b1dcb07975b7f7ec57e67d816aa69f` |
| `resultados/cloud/benchmark_cloud.csv` | Benchmark en Azure sobre tmpfs | `86d02becd9ebacf53071c7cddbe95a5fa514e8fc0f06d91abbd982c97134bafc` |
| `resultados/cloud/benchmark_cloud_disco.csv` | Benchmark en Azure sobre disco, mismo dataset | `29775cf2adcdcedf708dd220aa1b910dd2bf4a0bc5a4628f69b13e63741df193` |

| Prueba | Resultado |
|---|---|
| E2E del motor, local (5 × 16 MB, 16 hilos) | PASS, 41 comprobaciones, 0 fallos |
| E2E de la API web, local (4 × 8 MB) | PASS, 42 comprobaciones, 0 fallos |
| E2E del motor en contenedor Linux (Docker 29.9.2, imagen con usuario sin privilegios) | PASS, 40 comprobaciones (corrida antes de agregar la comprobación de fusión por niveles) |
| E2E del motor en Azure (5 × 64 MB, 4 hilos) | PASS, 41 comprobaciones |
| Evidencia en Azure (generar, INDEX, purgar, PACK, verificar, benchmark, restauración) | 8 operaciones COMPLETADO; `sha256.txt` 5/5 OK |
| Benchmark en Azure, tmpfs (8 × 64 MB) | INDEX 1,96× (2 hilos) y 1,99× (4); PACK fase A 2,05× (4); índice idéntico al serial |
| Benchmark en Azure, disco, mismo dataset | 1,0× (limita la escritura sincronizada); mismo SHA-256 de índice |
| Benchmark local (1 059 MB, 8 archivos), medición de `a2fea75` en el NVMe | INDEX 2,57× y PACK fase A 2,96× con 8 hilos; índice idéntico al serial en 1, 2, 4, 8 y 16 hilos |
| Benchmark local con el código corregido (mismo dataset, disco secundario a ~460 MB/s) | Fase 1 de INDEX 3,5× con 8 hilos; INDEX total 1,2× y PACK fase A 1,3× porque domina la escritura en ese disco; índice idéntico al serial (`302fde2e…`) en 1, 2, 4, 8 y 16 hilos |
| Ciclo completo con 20,6 GB | Completado; verificación correcta en los tres puntos |

## 8. Cómo reproducir

```bash
cd proyecto-simulador
javac -encoding UTF-8 -d out src/lsdfms/*.java
java -cp out lsdfms.Main e2e --dir datos_e2e --archivos 5 --mb 16
java -cp out lsdfms.Main e2e-web --dir datos_web
java -cp out lsdfms.Main generar --dir datos_bench --archivos 8 --mb 128
java -cp out lsdfms.Main index --dir datos_bench
java -cp out lsdfms.Main benchmark --dir datos_bench --hilos 1,2,4,8,16 --repeticiones 3
bash deploy/escala.sh datos_escala 20 1024 resultados/escala_20gb.txt
EVIDENCIA_CONFIRMADA=si deploy/desplegar.sh evidencia azureuser@4.155.211.134 ~/.ssh/aquadata_azure
```

La prueba de 20 GB necesita unos 50 GB libres durante la ejecución y tarda unos 25 minutos en un SSD NVMe. El benchmark debe correr sin otra carga en la máquina.
