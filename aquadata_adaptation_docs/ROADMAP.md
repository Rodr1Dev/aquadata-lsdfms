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

**Evidencia:** `proyecto-simulador/docs/AUDITORIA_INICIAL.md`, `proyecto-simulador/resultados/legacy_v1/baseline_e2e_inicial.txt` (E2E base v1 PASS, 5×16 MB, 960/960 consultas, 0 errores). Compilación con JDK 17.0.16 sin librerías externas.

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

## Fase 2 — Persistencia y acceso directo

- [x] Auditar el uso actual de `RandomAccessFile`, `seek`, lectura/escritura y conversión TXT/DAT.
- [x] Conservar y corregir la implementación existente donde sea adecuada.
- [x] Implementar lectura y escritura de registros variables mediante offsets válidos.
- [x] Añadir validación de límites, longitudes, encoding y archivos truncados.
- [x] Asegurar cierre de recursos y manejo de excepciones.
- [x] Evitar cargar el repositorio completo en memoria.
- [x] Definir un conjunto de datos reproducible y un generador controlado solo si hace falta.

**Evidencia:** `LectorSecuencial`, `EscritorBloques`, `Metadata.leerRegistro`, `Registro`, `CabeceraArchivo` y `Formato` v2 validan longitudes, truncamiento, offsets, UTF-8 y cabeceras; E2E de consultas aleatorias por los 5 índices y acceso directo `(archivo, offset)` con 683 845 registros (`resultados/e2e_aquadata.txt`). Generador parametrizable por archivos, MB y semilla (`Generador.java`). Regenerable con `e2e.bat` / comando E2E.

## Fase 3 — Metadatos y operación de archivos

- [x] Implementar o adaptar el catálogo de componentes `F1..Fn`.
- [x] Registrar estructura, tamaño, versión, cantidad de registros y estado de cada archivo.
- [x] Establecer cómo se recupera el catálogo ante un cierre inesperado.
- [x] Validar coherencia entre catálogo y archivos físicos.
- [x] Exponer operaciones de exploración y consulta desde el backend.

**Evidencia:** `Metadata.java` (escritura atómica `metadata.cat.tmp`, `leerORecuperar`), `Recuperador.java`, `Verificador.java` (comprueba catálogo ↔ cabeceras ↔ tamaños ↔ generaciones) y API `/api/archivos`, `/api/indices`, `/api/estado`. El E2E corrompe `metadata.cat` y verifica su reconstrucción desde cabeceras físicas (5 archivos, 5 índices) + verificación final con 0 errores. Reinicio de aplicación demostrado en el E2E web (backend real servido por HTTP) y verificación de persistencia del historial y del catálogo.

## Fase 4 — INDEX

- [x] Auditar `DataIndex.java` y determinar qué algoritmo y formato implementa actualmente.
- [x] Comparar su comportamiento con el requisito de índices por campo.
- [x] Diseñar estructura persistente de índices con referencias a posiciones de registros.
- [x] Implementar construcción de índices sin delegar el algoritmo central a una biblioteca opaca.
- [x] Implementar búsqueda/consulta por índice.
- [x] Permitir reconstrucción y validación de índices.
- [x] Medir tiempo, volumen procesado y uso de recursos.
- [x] Mantener una referencia serial para comparar equivalencia cuando se implemente la versión paralela.

**Evidencia:** `DataIndex.java` auditado en `docs/AUDITORIA_INICIAL.md` (índice en memoria sobre `PPCCPP.DAT` con bubble sort y offsets fijos; no persistente). Implementación v2 propia en `Indexador.java` (ordenamiento externo 2 fases, merge sort y montículo k-vías propios) e `Indice.java` (búsqueda binaria O(log n), rangos, `contiene`, `buscarConLimite`, `contar`). 5 índices persistentes: `id`, `estacion`, `parametro`, `fecha`, `cuenca`. E2E: INDEX serial 980 ms vs paralelo 675 ms (1.45×) con **huella lógica idéntica** de los 5 índices y consultas correctas por los 5 campos. Benchmark real en `resultados/benchmark.csv` (INDEX 1.57× con 4 hilos sobre 289 MB / 2.46 M registros); métricas reales de JVM en `/api/monitoreo`.

## Fase 5 — PACK

- [x] Definir estados de registro y la marca de eliminación.
- [x] Diseñar estrategia segura para generar el archivo compacto sin destruir prematuramente el original.
- [x] Copiar únicamente registros activos y preservar su contenido.
- [x] Actualizar offsets, índices y metadatos después de la compactación.
- [x] Incorporar manejo de errores, interrupción y recuperación.
- [x] Evitar compactaciones simultáneas incompatibles con lecturas/escrituras.
- [x] Medir tamaño antes/después y tiempo de ejecución.

**Evidencia:** `Eliminador.java` (marca 0/1; borrado puntual y purga paralela por parámetro/estación/nivel/fecha), `Compactador.java` (Fase A paralela con validación de `.tmp`, journal `pack.journal`, commit atómico, borrado de índices obsoletos y actualización de metadatos) y `Recuperador.java` (roll-forward y limpieza). E2E: purga de plomo 65 584 registros, fallo `pre` recuperado sin cambios, fallo `mid` con journal + rechazo de índice obsoleto + roll-forward + reindexación; activos preservados 618 261 con suma/xor de ids idénticos; tamaño 80.0 → 72.3 MB. La API serializa una operación a la vez y el journal rechaza un PACK pendiente; no hay bloqueo entre procesos CLI independientes (documentado en limitaciones). Tiempos antes/después en `benchmark.csv`, `historial.jsonl` y E2E.

## Fase 6 — Paralelismo y coordinación

- [x] Definir unidades independientes de trabajo para `INDEX` y `PACK`.
- [x] Documentar dependencias, particionamiento, sincronización y recursos compartidos.
- [x] Implementar ejecución paralela con hilos explícitos cuando sea apropiado al modelo del curso.
- [x] Evitar carreras sobre archivos, índices, metadatos y archivos temporales.
- [x] Auditar `SynchronizedQueue.java` y reutilizar su idea solo si encaja con el flujo LSDFMS.
- [x] Definir propagación de errores y cancelación de tareas.
- [x] Comparar resultados seriales y paralelos.
- [x] Medir speedup y explicar límites de escalabilidad.

**Evidencia:** `ColaSincronizada.java` propia (synchronized/wait/notifyAll; idea de `SynchronizedQueue.java` de clase revisada y reimplementada desde cero) usada por `PoolHilos.java` y `ServidorConsultas.java`; hilos explícitos con nombre; cada tarea completa reporta progreso real (`Progreso.java`); errores se propagan por `PoolHilos` y se vacía la cola pendiente; `Indexador` segmenta archivos (hasta 8 segmentos) para desacoplar el paralelismo de la cantidad de archivos; `Compactador`, `Eliminador` y `Verificador` paralelos por archivo. Documentado en `docs/INFORME_FINAL.md` §6. E2E serial vs paralelo con huella idéntica + servidor concurrente 960/960 respuestas 0 errores 668 fuera de orden; benchmark `resultados/benchmark.csv`: INDEX 1.57× (4 hilos), PACK 1.23× (8 hilos), con explicación del límite de E/S.

## Fase 7 — Interfaz y experiencia AquaData

- [x] Inspeccionar la interfaz existente antes de rediseñarla.
- [x] Aplicar la dirección visual aprobada: Ambiental / Sostenible.
- [x] Conservar rutas y componentes que ya funcionen.
- [x] Construir vistas de resumen, archivos, índices, operaciones, monitoreo e historial según el alcance real.
- [x] Conectar la interfaz a estados y métricas reales del backend.
- [x] Distinguir claramente estado disponible, ejecutando, completado y fallido.
- [x] Añadir estados vacíos, carga, error y confirmación para operaciones destructivas.

**Evidencia:** interfaz estática en `proyecto-simulador/web/` (HTML/CSS/JS sin CDN ni librerías; 9 módulos: Inicio, Mediciones, Puntos de muestreo, Archivos, Índices, Procesamiento, Monitoreo, Reportes e historial, Configuración) servida por `ServidorWeb.java` (HttpServer del JDK) con API documentada en `docs/CONTRATO_API.md`. Antes solo existía CLI/menú, que se conserva (`Main.java`). E2E real con Chrome headless + CDP (`herramientas/e2e_web.mjs`): **PASS** en 15 pasos y 30+ comprobaciones (`resultados/e2e_web.txt`), 0 errores de consola, 0 excepciones JS, 0 peticiones externas; capturas `resultados/ui_e2e_*.png` y `resultados/capturas/*.png`.

## Fase 8 — Despliegue cloud

- [ ] Confirmar la topología exigida por el profesor antes de elegir infraestructura. — **Pendiente de confirmación del profesor** (Opción A: un servidor virtual vs Opción B: varios nodos).
- [x] Preparar configuración por entorno y eliminar rutas/IP codificadas.
- [ ] Desplegar primero en el mínimo entorno remoto que satisfaga la decisión confirmada. — **Bloqueado**: no hay credenciales de nube ni topología confirmada en este entorno; no se ejecutó despliegue remoto.
- [ ] Si se requiere multi-nodo, definir protocolo de comunicación, distribución de tareas, fallos de nodo y coordinación. — No iniciado: no añadir complejidad distribuida sin confirmación (`SPECS.md` §9, §11).
- [ ] Si se usa un solo servidor virtual, demostrar que las operaciones se ejecutan remotamente y que el paralelismo se produce dentro del servidor. — Preparado para Opción A; falta ejecutar en la VM remota.
- [ ] Documentar acceso, configuración, logs, persistencia y recuperación. — Guía preparada en `docs/DESPLIEGUE.md`; completar con IP/credenciales/evidencia del servidor remoto cuando se despliegue.

**Evidencia preparada:** `Dockerfile`, `.dockerignore`, `deploy/docker-compose.yml`, `deploy/aquadata.service`, `deploy/aquadata.env.example` y `docs/DESPLIEGUE.md` (Opción A con variables de entorno, volúmenes persistentes, healthcheck `/health`, logs, recuperación y seguridad; Opción B documentada como pendiente). La configuración por entorno se realiza con `--dir`, `--resultados`, `--web`, `--host`, `--puerto` y variables `AQUADATA_*`; no hay rutas absolutas ni IP fijas en el código. El daemon local de Docker no estaba en ejecución, por lo que la imagen no se construyó en este entorno. **Entregable de fase: parcial / bloqueado por decisión y credenciales de nube.**

## Fase 9 — Rendimiento, robustez y entrega

- [x] Ejecutar escenarios con distintos tamaños y configuraciones.
- [x] Comparar serial/paralelo con el mismo conjunto de datos y condiciones.
- [x] Verificar integridad de datos e índices después de cada operación.
- [x] Documentar limitaciones, métricas, decisiones y resultados.
- [x] Revisar que README y documentación reflejen lo realmente implementado.
- [x] Ejecutar E2E final de dificultad media/alta y guardar artefacto repetible.
- [x] Preparar demostración académica del problema, solución, paralelismo y resultados.

**Evidencia:** escenarios ejecutados 2×2 MB, 3×4 MB, 5×16 MB (E2E) y 5×64 MB (demo/benchmark: 320 MB → 289 MB, 2 719 062 → 2 457 788 registros); E2E final `resultados/e2e_aquadata.txt` **PASS** y E2E web `resultados/e2e_web.txt` **PASS**; benchmark real `resultados/benchmark.csv`; historial `resultados/historial.jsonl`; documentación `README.md` (raíz y proyecto), `docs/INFORME_FINAL.md`, `docs/MODELO_DATOS.md`, `docs/CONTRATO_API.md`, `docs/DESPLIEGUE.md`, `docs/EVIDENCIAS.md` (con SHA-256 de artefactos y capturas). **Entregable: versión demostrable, documentada y reproducible** (con Fase 8 remota pendiente de confirmación/credenciales).

## Decisiones bloqueantes

- [ ] Confirmar si Cloud Computing requiere un único servidor virtual o varios nodos. — **Pendiente de confirmación del profesor**; se preparó Opción A y no se implementó multi-nodo.
- [x] Confirmar si 20 GB es objetivo de diseño o exigencia. — Tratado como referencia de diseño, no como requisito literal (el profesor lo mencionó como ejemplo, `indicaciones_profesor_proyecto_actualizado.md` §3). No se probó 20 GB en este equipo; se documentan límites reales medidos (320 MB / 2.7 M registros) y arquitectura acotada en memoria.
- [x] Confirmar el formato final y la estructura de los registros variables. — Adoptado y documentado formato v2 `AQDF` (`docs/MODELO_DATOS.md`) con 3 tipos de registro variable y migración desde v1 (ADR-001 en `docs/AUDITORIA_INICIAL.md`).
- [x] Confirmar la selección y semántica de los cinco índices. — Definidos e implementados: `id` (primaria única), `estacion`, `parametro`, `fecha` (rango), `cuenca` (secundarias); documentados en `docs/MODELO_DATOS.md` y verificados en E2E/benchmark.

## Registro de hitos

| Fecha | Hito | Commit | Evidencia | Estado |
|---|---|---|---|---|
| 2026-12-15 | Fase 0: auditoría y línea base | `2f37ea1` | `docs/AUDITORIA_INICIAL.md`, `resultados/legacy_v1/baseline_e2e_inicial.txt` (PASS) | Completado |
| 2026-12-15 | Fase 1: modelo de datos y contrato API | `c9375e2` | `docs/MODELO_DATOS.md`, `docs/CONTRATO_API.md` | Completado |
| 2026-12-15 | Fase 7: interfaz web AquaData (worktree `feat/web-ui`, fusionado) | `a02ae1d` | `proyecto-simulador/web/` (HTML/CSS/JS sin dependencias) | Completado |
| 2026-12-16 | Fases 2–7: motor AquaData v2 (5 índices, PACK recuperable, segmentación, API/historial) | `ded6194` | `src/lsdfms/`, `docs/CONTRATO_API.md`; pruebas locales e2e/benchmark | Completado |
| 2026-12-16 | Fases 2–7 y 9: evidencias E2E, benchmark real, capturas, informe y despliegue preparado | `docs: add final report, deployment guide and evidence` | `resultados/e2e_aquadata.txt` PASS, `e2e_web.txt` PASS, `benchmark.csv`, `capturas/`, `docs/EVIDENCIAS.md`, `docs/INFORME_FINAL.md`, `docs/DESPLIEGUE.md` | Completado (Fase 8 remota pendiente) |
