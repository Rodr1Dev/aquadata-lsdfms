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

- [ ] Auditar el uso actual de `RandomAccessFile`, `seek`, lectura/escritura y conversión TXT/DAT.
- [ ] Conservar y corregir la implementación existente donde sea adecuada.
- [ ] Implementar lectura y escritura de registros variables mediante offsets válidos.
- [ ] Añadir validación de límites, longitudes, encoding y archivos truncados.
- [ ] Asegurar cierre de recursos y manejo de excepciones.
- [ ] Evitar cargar el repositorio completo en memoria.
- [ ] Definir un conjunto de datos reproducible y un generador controlado solo si hace falta.

**Entregable:** repositorio persistente que permite acceso aleatorio y lectura de registros variables.  
**Cierre:** E2E de lectura secuencial y aleatoria con registros de longitudes distintas, archivo grande y entradas inválidas.

## Fase 3 — Metadatos y operación de archivos

- [ ] Implementar o adaptar el catálogo de componentes `F1..Fn`.
- [ ] Registrar estructura, tamaño, versión, cantidad de registros y estado de cada archivo.
- [ ] Establecer cómo se recupera el catálogo ante un cierre inesperado.
- [ ] Validar coherencia entre catálogo y archivos físicos.
- [ ] Exponer operaciones de exploración y consulta desde el backend.

**Entregable:** catálogo de metadatos consistente y consultable.  
**Cierre:** E2E que crea/abre varios componentes, reinicia la aplicación y verifica persistencia del catálogo.

## Fase 4 — INDEX

- [ ] Auditar `DataIndex.java` y determinar qué algoritmo y formato implementa actualmente.
- [ ] Comparar su comportamiento con el requisito de índices por campo.
- [ ] Diseñar estructura persistente de índices con referencias a posiciones de registros.
- [ ] Implementar construcción de índices sin delegar el algoritmo central a una biblioteca opaca.
- [ ] Implementar búsqueda/consulta por índice.
- [ ] Permitir reconstrucción y validación de índices.
- [ ] Medir tiempo, volumen procesado y uso de recursos.
- [ ] Mantener una referencia serial para comparar equivalencia cuando se implemente la versión paralela.

**Entregable:** `INDEX` persistente, consultable y medible.  
**Cierre:** E2E de creación de índices, búsqueda de casos conocidos, validación de offsets y reconstrucción tras reinicio.

## Fase 5 — PACK

- [ ] Definir estados de registro y la marca de eliminación.
- [ ] Diseñar estrategia segura para generar el archivo compacto sin destruir prematuramente el original.
- [ ] Copiar únicamente registros activos y preservar su contenido.
- [ ] Actualizar offsets, índices y metadatos después de la compactación.
- [ ] Incorporar manejo de errores, interrupción y recuperación.
- [ ] Evitar compactaciones simultáneas incompatibles con lecturas/escrituras.
- [ ] Medir tamaño antes/después y tiempo de ejecución.

**Entregable:** `PACK` consistente y recuperable.  
**Cierre:** E2E con registros activos/eliminados, registros de longitud variable, múltiples archivos, fallo simulado en una etapa segura y verificación de que no se pierden datos activos.

## Fase 6 — Paralelismo y coordinación

- [ ] Definir unidades independientes de trabajo para `INDEX` y `PACK`.
- [ ] Documentar dependencias, particionamiento, sincronización y recursos compartidos.
- [ ] Implementar ejecución paralela con hilos explícitos cuando sea apropiado al modelo del curso.
- [ ] Evitar carreras sobre archivos, índices, metadatos y archivos temporales.
- [ ] Auditar `SynchronizedQueue.java` y reutilizar su idea solo si encaja con el flujo LSDFMS.
- [ ] Definir propagación de errores y cancelación de tareas.
- [ ] Comparar resultados seriales y paralelos.
- [ ] Medir speedup y explicar límites de escalabilidad.

**Entregable:** motor paralelo verificable para las operaciones seleccionadas.  
**Cierre:** E2E de escenario medio/alto con varios archivos y particiones; resultados equivalentes; artefacto con métricas y logs.

## Fase 7 — Interfaz y experiencia AquaData

- [ ] Inspeccionar la interfaz existente antes de rediseñarla.
- [ ] Aplicar la dirección visual aprobada: Ambiental / Sostenible.
- [ ] Conservar rutas y componentes que ya funcionen.
- [ ] Construir vistas de resumen, archivos, índices, operaciones, monitoreo e historial según el alcance real.
- [ ] Conectar la interfaz a estados y métricas reales del backend.
- [ ] Distinguir claramente estado disponible, ejecutando, completado y fallido.
- [ ] Añadir estados vacíos, carga, error y confirmación para operaciones destructivas.

**Entregable:** interfaz integrada y coherente con el motor LSDFMS.  
**Cierre:** E2E desde la interfaz para explorar archivos, ejecutar INDEX/PACK y consultar el resultado real.

## Fase 8 — Despliegue cloud

- [ ] Confirmar la topología exigida por el profesor antes de elegir infraestructura.
- [ ] Preparar configuración por entorno y eliminar rutas/IP codificadas.
- [ ] Desplegar primero en el mínimo entorno remoto que satisfaga la decisión confirmada.
- [ ] Si se requiere multi-nodo, definir protocolo de comunicación, distribución de tareas, fallos de nodo y coordinación.
- [ ] Si se usa un solo servidor virtual, demostrar que las operaciones se ejecutan remotamente y que el paralelismo se produce dentro del servidor.
- [ ] Documentar acceso, configuración, logs, persistencia y recuperación.

**Entregable:** ejecución remota reproducible.  
**Cierre:** E2E desplegado en cloud, con evidencia del host/entorno y ejecución real de INDEX y PACK.

## Fase 9 — Rendimiento, robustez y entrega

- [ ] Ejecutar escenarios con distintos tamaños y configuraciones.
- [ ] Comparar serial/paralelo con el mismo conjunto de datos y condiciones.
- [ ] Verificar integridad de datos e índices después de cada operación.
- [ ] Documentar limitaciones, métricas, decisiones y resultados.
- [ ] Revisar que README y documentación reflejen lo realmente implementado.
- [ ] Ejecutar E2E final de dificultad media/alta y guardar artefacto repetible.
- [ ] Preparar demostración académica del problema, solución, paralelismo y resultados.

**Entregable:** versión demostrable, documentada y reproducible.

## Decisiones bloqueantes

- [ ] Confirmar si Cloud Computing requiere un único servidor virtual o varios nodos.
- [ ] Confirmar si 20 GB es objetivo de diseño o exigencia.
- [ ] Confirmar el formato final y la estructura de los registros variables.
- [ ] Confirmar la selección y semántica de los cinco índices.

## Registro de hitos

| Fecha | Hito | Commit | Evidencia | Estado |
|---|---|---|---|---|
| 2026-12-15 | Fase 0: auditoría y línea base | `docs: add baseline audit and roadmap status` | `docs/AUDITORIA_INICIAL.md`, `resultados/baseline_e2e_inicial.txt` (PASS) | Completado |
