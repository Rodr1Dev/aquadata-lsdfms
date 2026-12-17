# AquaData LSDFMS — Roadmap de adaptación

## Reglas de ejecución

- Este roadmap se aplica sobre el repositorio existente. No iniciar un scaffold nuevo.
- Antes de cada etapa, inspeccionar el estado real y actualizar este documento.
- No borrar ni reemplazar módulos funcionales sin evidencia y explicación.
- Cada cambio debe tener alcance acotado, forma de verificación y criterio de cierre.
- Priorizar pruebas end-to-end para flujos completos y escenarios de dificultad media/alta.
- No crear pruebas unitarias después de implementar una funcionalidad. Si una prueba aislada fuera imprescindible, enumerar primero los modos de fallo que debe cubrir y justificarla.
- Evitar pruebas tautológicas y pruebas que solo detecten cambios de texto/implementación.
- Al cerrar una etapa: ejecutar formato, verificaciones pertinentes y E2E; guardar un artefacto repetible (por ejemplo, reporte, logs, capturas o dataset de salida con checksum).
- Realizar commits en hitos significativos usando Conventional Commits: `prefix: description`.
- No avanzar ocultando fallos. Registrar bloqueos y decisiones pendientes.

## Fase 0 — Reconocimiento y línea base

- [x] Identificar la raíz real del proyecto y distinguir código de aplicación, demos académicas, datos y documentos.
- [x] Inventariar estructura de carpetas, lenguajes, versiones, dependencias, scripts y puntos de entrada.
- [x] Leer `SPECS.md`, `README.md`, `CODESTYLE.md` y los materiales del curso.
- [x] Inspeccionar especialmente `Create_RAF.java`, `Demo_RAF2.java`, `DataIndex.java`, `SynchronizedQueue.java`, `ClusterComputing_1.java`, `SO_Tools.java` y `PP_Library.java`.
- [x] Determinar qué archivos pertenecen a AquaData y cuáles son ejercicios independientes.
- [x] Ejecutar el proyecto actual sin modificarlo y guardar el resultado de la línea base.
- [x] Registrar fallos de compilación, rutas dependientes del equipo, datos faltantes y comportamientos incompletos.
- [x] Crear un mapa de clases/módulos y un inventario de funcionalidades existentes.

**Evidencia:** `proyecto-simulador/docs/AUDITORIA_INICIAL.md`, `proyecto-simulador/resultados/baseline_e2e_inicial.txt` (E2E base PASS, 5×16 MB, 960/960 consultas, 0 errores). Compilación con JDK 17.0.16 sin librerías externas.

**Entregable:** diagnóstico del estado actual y lista priorizada de brechas.  
**Cierre:** existe una forma reproducible de compilar/ejecutar o se documenta exactamente por qué no es posible.

## Fase 1 — Requisitos y modelo de datos

- [x] Traducir el enunciado LSDFMS a flujos funcionales observables.
- [x] Documentar el caso de uso de calidad del agua del río Rímac y la procedencia de los datos.
- [x] Definir el modelo parametrizable de campos y registros variables respetando compatibilidad con los datos actuales.
- [x] Definir metadatos mínimos por archivo, estructura, registro, índice y estado de procesamiento.
- [x] Definir la convención de borrado lógico y la semántica de `PACK`.
- [x] Definir los cinco índices previstos y su relación con campos reales del dominio, confirmando que no sean índices decorativos.
- [x] Documentar formatos binarios/textuales, codificación, delimitadores, longitudes, offsets y reglas de validación.
- [x] Diseñar una migración si el formato actual no satisface los requisitos.

**Evidencia:** `proyecto-simulador/docs/MODELO_DATOS.md` (formato v2 `AQDF`, 3 tipos de registro variable, 5 índices: `id`, `estacion`, `parametro`, `fecha`, `cuenca`, contrato de `PACK` con journal y procedencia híbrida documentada). `proyecto-simulador/docs/CONTRATO_API.md` (flujos observables y API).

**Entregable:** especificación del modelo de datos y contrato de persistencia.  
**Cierre:** cada decisión está respaldada por el código, el enunciado o una decisión explícita.

## Fase 2 — Persistencia y acceso directo

- [x] Auditar el uso actual de `RandomAccessFile`, `seek`, lectura/escritura y conversión TXT/DAT.
- [x] Conservar y corregir la implementación existente donde sea adecuada.
- [x] Implementar lectura y escritura de registros variables mediante offsets válidos.
- [x] Añadir validación de límites, longitudes, encoding y archivos truncados.
- [x] Asegurar cierre de recursos y manejo de excepciones.
- [x] Evitar cargar el repositorio completo en memoria.
- [x] Definir un conjunto de datos reproducible y un generador controlado solo si hace falta.

**Entregable:** repositorio persistente que permite acceso aleatorio y lectura de registros variables.  
**Cierre:** E2E de lectura secuencial y aleatoria con registros de longitudes distintas, archivo grande y entradas inválidas.

**Evidencia:** formato v2 con ranuras de ancho fijo W = 248 bytes (máximo del esquema) y registros/campos variables (ADR-002 en `docs/MODELO_DATOS.md`, sección 3.1). `resultados/e2e_aquadata.txt` paso 2: acceso por posición al primer, medio y último registro de cada lote; rechazo de referencia desalineada, posición fuera de rango y archivo truncado. Lectura por bloques de 1 MB (`LectorSecuencial`), nunca el repositorio completo en memoria.

## Fase 3 — Metadatos y operación de archivos

- [x] Implementar o adaptar el catálogo de componentes `F1..Fn`.
- [x] Registrar estructura, tamaño, versión, cantidad de registros y estado de cada archivo.
- [x] Establecer cómo se recupera el catálogo ante un cierre inesperado.
- [x] Validar coherencia entre catálogo y archivos físicos.
- [x] Exponer operaciones de exploración y consulta desde el backend.

**Entregable:** catálogo de metadatos consistente y consultable.  
**Cierre:** E2E que crea/abre varios componentes, reinicia la aplicación y verifica persistencia del catálogo.

**Evidencia:** `metadata.cat` con escritura atómica y marca de fin, `Metadata.reconstruir` y `Recuperador`. E2E paso 4: catálogo borrado y luego corrompido, reconstruido desde las cabeceras e idéntico al original; el servidor ejecuta la recuperación al arrancar. API `GET /api/archivos`, `/api/archivos/{n}/registros`, `/api/registro`.

## Fase 4 — INDEX

- [x] Auditar `DataIndex.java` y determinar qué algoritmo y formato implementa actualmente.
- [x] Comparar su comportamiento con el requisito de índices por campo.
- [x] Diseñar estructura persistente de índices con referencias a posiciones de registros.
- [x] Implementar construcción de índices sin delegar el algoritmo central a una biblioteca opaca.
- [x] Implementar búsqueda/consulta por índice.
- [x] Permitir reconstrucción y validación de índices.
- [x] Medir tiempo, volumen procesado y uso de recursos.
- [x] Mantener una referencia serial para comparar equivalencia cuando se implemente la versión paralela.

**Entregable:** `INDEX` persistente, consultable y medible.  
**Cierre:** E2E de creación de índices, búsqueda de casos conocidos, validación de offsets y reconstrucción tras reinicio.

**Evidencia:** `DataIndex.java` ordena en memoria una matriz `P[i][k]` con burbuja; se conservó su idea (una columna por campo en un solo índice) y se llevó a disco: `indice.idx` con 5 columnas (`id`, `estacion`, `parametro`, `fecha`, `cuenca`), ordenamiento externo propio y búsqueda binaria con `seek`. E2E paso 3: conteos de las 5 columnas iguales a un recorrido secuencial independiente, 50 ids conocidos encontrados, índice serial = paralelo por SHA-256; paso 7: reconstrucción tras PACK. `GET /api/consultas` informa lecturas del índice frente a log₂ N.

## Fase 5 — PACK

- [x] Definir estados de registro y la marca de eliminación.
- [x] Diseñar estrategia segura para generar el archivo compacto sin destruir prematuramente el original.
- [x] Copiar únicamente registros activos y preservar su contenido.
- [x] Actualizar offsets, índices y metadatos después de la compactación.
- [x] Incorporar manejo de errores, interrupción y recuperación.
- [x] Evitar compactaciones simultáneas incompatibles con lecturas/escrituras.
- [x] Medir tamaño antes/después y tiempo de ejecución.

**Entregable:** `PACK` consistente y recuperable.  
**Cierre:** E2E con registros activos/eliminados, registros de longitud variable, múltiples archivos, fallo simulado en una etapa segura y verificación de que no se pierden datos activos.

**Evidencia:** PACK con fase A paralela validada, `pack.journal` y commit atómico; `Recuperador` hace roll-forward o limpia temporales; candado de lectura/escritura en el servidor. E2E paso 6: corte real en una JVM hija antes y después del journal, huella SHA-256 del contenido activo idéntica antes y después, espacio recuperado = ranuras eliminadas, y un PACK nuevo rechazado mientras exista journal.

## Fase 6 — Paralelismo y coordinación

- [x] Definir unidades independientes de trabajo para `INDEX` y `PACK`.
- [x] Documentar dependencias, particionamiento, sincronización y recursos compartidos.
- [x] Implementar ejecución paralela con hilos explícitos cuando sea apropiado al modelo del curso.
- [x] Evitar carreras sobre archivos, índices, metadatos y archivos temporales.
- [x] Auditar `SynchronizedQueue.java` y reutilizar su idea solo si encaja con el flujo LSDFMS.
- [x] Definir propagación de errores y cancelación de tareas.
- [x] Comparar resultados seriales y paralelos.
- [x] Medir speedup y explicar límites de escalabilidad.

**Entregable:** motor paralelo verificable para las operaciones seleccionadas.  
**Cierre:** E2E de escenario medio/alto con varios archivos y particiones; resultados equivalentes; artefacto con métricas y logs.

**Evidencia:** fase 1 de INDEX con paralelismo de datos (tramos de 262 144 ranuras repartidos por `ColaSincronizada`) y fase 2 con paralelismo funcional (un hilo por índice escribiendo regiones disjuntas del mismo archivo), según las notas del profesor del 19/11. `resultados/benchmark.csv` (1 GB, 8 archivos): INDEX 2 137 → 832 ms (2,57×), PACK 1 637 → 553 ms (2,96×) con 8 hilos, índice idéntico al serial con 1, 2, 4, 8 y 16 hilos. Límites explicados en `docs/INFORME_FINAL.md`, sección 8.

## Fase 7 — Interfaz y experiencia AquaData

- [x] Inspeccionar la interfaz existente antes de rediseñarla.
- [x] Aplicar la dirección visual aprobada: Ambiental / Sostenible.
- [x] Conservar rutas y componentes que ya funcionen.
- [x] Construir vistas de resumen, archivos, índices, operaciones, monitoreo e historial según el alcance real.
- [x] Conectar la interfaz a estados y métricas reales del backend.
- [x] Distinguir claramente estado disponible, ejecutando, completado y fallido.
- [x] Añadir estados vacíos, carga, error y confirmación para operaciones destructivas.

**Entregable:** interfaz integrada y coherente con el motor LSDFMS.  
**Cierre:** E2E desde la interfaz para explorar archivos, ejecutar INDEX/PACK y consultar el resultado real.

**Evidencia:** interfaz `web/` (Ambiental / Sostenible, sin CDN) con las diez vistas conectadas a la API real, confirmación de operaciones destructivas, estados ejecutando/completado/fallido, progreso por tareas y log por hilo. `resultados/e2e_web.txt` (42 comprobaciones, PASS, incluido el modo con token) recorre la API en el orden de la interfaz; `resultados/capturas/` muestra inicio, consulta por rango de fechas, acceso directo a un registro eliminado, benchmark y PACK sobre 1 GB ejecutados desde el navegador.

## Fase 8 — Despliegue cloud

- [x] Confirmar la topología exigida por el profesor antes de elegir infraestructura.
- [x] Preparar configuración por entorno y eliminar rutas/IP codificadas.
- [x] Desplegar primero en el mínimo entorno remoto que satisfaga la decisión confirmada.
- [x] Si se requiere multi-nodo, definir protocolo de comunicación, distribución de tareas, fallos de nodo y coordinación. (No aplica: se confirmó un solo servidor.)
- [x] Si se usa un solo servidor virtual, demostrar que las operaciones se ejecutan remotamente y que el paralelismo se produce dentro del servidor.
- [x] Documentar acceso, configuración, logs, persistencia y recuperación.

**Entregable:** ejecución remota reproducible.  
**Cierre:** E2E desplegado en cloud, con evidencia del host/entorno y ejecución real de INDEX y PACK.

**Evidencia:** topología de un servidor virtual (decisión del equipo según las notas de clase del 19/11: "se puede asumir un solo servidor", "los procesos deben estar en la nube"; falta confirmación escrita, ver `FINAL_AUDIT_REPORT.md` §5). La VM de DigitalOcean del equipo se analizó y se descartó: 1 vCPU, 2 GB y un sistema en producción. Se desplegó en una VM dedicada de Azure for Students (`aquadata-vm`, westus2, `Standard_B4s_v2`: 4 vCPU sobre 2 núcleos físicos, 16 GB, Ubuntu 24.04) con `deploy/desplegar.sh instalar`; interfaz pública en `http://4.155.211.134:8080`, operaciones protegidas con token. `deploy/desplegar.sh evidencia` ejecutó en la VM generar (529 MB), INDEX, purga, PACK, verificación y benchmark, y la E2E completa en PASS (`resultados/cloud/`, con SHA-256). Paralelismo dentro del servidor, medido sobre una copia en tmpfs desde la propia API: INDEX 1,96× y PACK 1,79× con 2 hilos, 1,99× y 2,05× con 4, e índice idéntico al serial (`resultados/cloud/benchmark_cloud.csv`; contraste en disco con el mismo dataset en `benchmark_cloud_disco.csv`). Servicio endurecido con systemd y validación de `Host` con `AQUADATA_HOSTS`. Imagen Docker y E2E en contenedor como alternativa (`resultados/contenedor/`).

## Fase 9 — Rendimiento, robustez y entrega

- [x] Ejecutar escenarios con distintos tamaños y configuraciones.
- [x] Comparar serial/paralelo con el mismo conjunto de datos y condiciones.
- [x] Verificar integridad de datos e índices después de cada operación.
- [x] Documentar limitaciones, métricas, decisiones y resultados.
- [x] Revisar que README y documentación reflejen lo realmente implementado.
- [x] Ejecutar E2E final de dificultad media/alta y guardar artefacto repetible.
- [x] Preparar demostración académica del problema, solución, paralelismo y resultados.

**Entregable:** versión demostrable, documentada y reproducible.

**Evidencia:** escenarios de 4×8 MB, 5×16 MB, 8×64 MB (demo), 8×128 MB (benchmark) y 20×1 GB (ciclo completo con 20,6 GB, `resultados/escala_20gb.txt`); E2E del motor (41 comprobaciones) y de la API (42) en PASS; E2E dentro del contenedor Linux en PASS; documentación actualizada (`proyecto-simulador/README.md`, `docs/MODELO_DATOS.md`, `docs/CONTRATO_API.md`, `docs/INFORME_FINAL.md`, `docs/DESPLIEGUE_CLOUD.md`). Remediación de la auditoría independiente en `FINAL_AUDIT_REPORT.md`.

## Decisiones bloqueantes

- [x] Confirmar si Cloud Computing requiere un único servidor virtual o varios nodos. Un servidor virtual, con los procesos ejecutándose en la nube (notas de clase del 19/11/2026; la auditoría pide respaldarlo por escrito, `FINAL_AUDIT_REPORT.md` §5).
- [ ] Confirmar si 20 GB es objetivo de diseño o exigencia. Se ejecutó el ciclo completo con 20,6 GB (`resultados/escala_20gb.txt`) y la fusión del índice quedó acotada a 64 runs por hilo; el speedup se midió con 1 GB. Queda abierta la respuesta del profesor.
- [x] Confirmar el formato final y la estructura de los registros variables. Ranuras del tamaño del registro máximo con registros y campos variables ("tiene que haber desperdicio de memoria; se trabaja con el máximo de los registros", notas de clase; falta confirmación escrita).
- [x] Confirmar la selección y semántica de los cinco índices. Un solo índice con cinco columnas, cada una construida por su hilo ("1 solo índice", "cada índice un hilo", notas de clase; falta confirmación escrita).

## Registro de hitos

| Fecha | Hito | Commit | Evidencia | Estado |
|---|---|---|---|---|
| 2026-12-15 | Fase 0: auditoría y línea base | `docs: add baseline audit and roadmap status` | `docs/AUDITORIA_INICIAL.md`, `resultados/baseline_e2e_inicial.txt` (PASS) | Completado |
| 2026-12-15 | Fase 1: modelo de datos y contrato de API | `docs: define AquaData data model and API contract` | `docs/MODELO_DATOS.md`, `docs/CONTRATO_API.md` | Completado |
| 2026-12-16 | Fases 2 a 6: motor v2 del Rímac (ranuras, índice de 5 columnas, PACK recuperable) | `feat: migrate LSDFMS engine to AquaData v2 slot format` | `resultados/e2e_aquadata.txt` (PASS) | Completado |
| 2026-12-16 | Fase 7: interfaz web y E2E de la API | `feat: add AquaData web interface and HTTP E2E`, `fix: reject non-local Host headers when the API runs without a token` | `resultados/e2e_web.txt` (PASS), `resultados/capturas/` | Completado |
| 2026-12-16 | Fase 6: benchmark serial vs paralelo en 1 GB | `test: record serial vs parallel benchmark on 1 GB` | `resultados/benchmark.csv` | Completado |
| 2026-12-16 | Fase 8: imagen Docker y scripts de despliegue | `feat: add container image and single-VM deployment scripts`, `fix: keep the operations token off HTTP and the command line in deploy scripts` | `resultados/contenedor/e2e_aquadata_contenedor.txt` (PASS) | Completado |
| 2026-12-16 | Fase 9: documentación final | `docs: rewrite README and final report for the Rimac case` | `proyecto-simulador/README.md`, `docs/INFORME_FINAL.md` | Completado |
| 2026-12-16 | Fase 8: despliegue y evidencia en Azure for Students | `feat: deploy to Azure and record cloud evidence` | `resultados/cloud/` (E2E PASS, benchmark), `resultados/capturas/06_*`, `07_*` | Completado |
| 2026-12-16 | Fase 7 y 9: interfaz alineada al enunciado (Cómo funciona, series, mapa, CPU) y documentación completa en Word | `feat: add assignment diagrams, time series, river map and live CPU chart to the UI`, `docs: add complete project documentation` | `docs/Documentacion_AquaData_LSDFMS.docx`, `resultados/capturas/08_*`–`12_*`, `resultados/e2e_web.txt` (33 comprobaciones, PASS) | Completado |
| 2026-12-16 | Fase 7: topología real de CPU, historial de CPU en el servidor y estado coherente de la interfaz | `fix: show real CPU topology, server-side CPU history and accurate UI state`, `docs: refresh evidence, screenshots and report with the new cloud runs` | `resultados/cloud/`, `resultados/capturas/` | Completado |
| 2026-12-17 | Remediación de la auditoría: índice coherente tras eliminar, recuperación de purga cortada, bloqueo entre procesos, copia segura del benchmark, Host con token, scripts y contenedor endurecidos | `fix: keep the index consistent after logical deletion and harden recovery`, `fix: harden deployment scripts, systemd unit and container image`, `test: cover deletion before PACK, interrupted purge, locking and token mode in E2E` | `resultados/e2e_aquadata.txt` (41, PASS), `resultados/e2e_web.txt` (42, PASS), `resultados/contenedor/`, `resultados/cloud/` | Completado |
| 2026-12-17 | Fase 9: fusión acotada del índice y ciclo completo con 20,6 GB | `fix: bound open runs per INDEX merge thread with a multi-level merge`, `test: add a scale test script for large repositories` | `resultados/escala_20gb.txt` | Completado |
| 2026-12-17 | Fase 9: artefactos, documentación e informe de auditoría actualizados | `docs: describe the index contract, locking, host checks and hardened deployment`, `docs: update the final report, Word/PDF, roadmap and audit report after the remediation` | `FINAL_AUDIT_REPORT.md`, `docs/`, Word y PDF | Completado |
