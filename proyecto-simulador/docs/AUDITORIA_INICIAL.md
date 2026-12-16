# Fase 0 — Auditoría inicial y línea base

**Fecha:** 2026-12-15
**Alcance:** estado del repositorio antes de cualquier cambio de adaptación.

## 1. Mapa del repositorio

```text
proyecto final/
├─ aquadata_adaptation_docs/   Especificación de adaptación (SPECS, README, CODESTYLE, ROADMAP)
├─ drive-download-.../         Materiales de clase del profesor (referencia, no se versiona)
├─ DataIndex.java              Ejemplo de clase (indexación en memoria sobre PPCCPP.DAT)
├─ indicaciones_profesor_...   Resumen de indicaciones de clase
└─ proyecto-simulador/         Aplicación real existente (Java 17, sin librerías externas)
   ├─ compilar.bat / demo.bat / menu.bat / e2e.bat
   ├─ docs/INFORME_AVANCE.md
   ├─ resultados/              Evidencia previa (demo, benchmark, E2E del servidor)
   └─ src/lsdfms/              24 clases Java
```

- **Lenguaje/entorno medido:** OpenJDK 17.0.16 (LTS), Windows 11, AMD Ryzen 7 7435HS (8 núcleos físicos, 16 lógicos), 11.7 GB de RAM.
- **Dependencias externas:** ninguna. Solo JDK (`java.io.RandomAccessFile`, `java.nio.file`, hilos propios).
- **Puntos de entrada:** `lsdfms.Main` (menú interactivo o comandos), scripts `.bat`.

## 2. Inventario del motor existente

| Clase | Responsabilidad | Estado auditado |
|---|---|---|
| `Main` | CLI, menú y demo | Funciona; comandos `generar`, `index`, `buscar`, `eliminar`, `purgar`, `pack`, `verificar`, `servidor`, `e2e`, `benchmark`, `meta`, `demo`. |
| `Formato` | Constantes del formato binario v1 (time-sharing) | Cabecera 64 B, registro variable con `len/tipo/marca/id/pid/ts`, 2 índices (`id`, `pid`). |
| `Generador` | Datos del caso time-sharing | Simula planificación por turnos; escribe 3 tipos de registro (PROCESO/TURNO/EVENTO) en paralelo por archivo. |
| `Registro` | Decodificación de registros v1 | Solo visualización. |
| `Metadata` | Catálogo `metadata.cat` | Esquema, archivos y índices; se reescribe completo sin reemplazo atómico. |
| `CabeceraArchivo` | Cabecera de `Fnnn.dat` | `magic/version/num/generacion/totales/eliminados/finDatos/idMin/idMax`. |
| `Indexador` | `INDEX()`: ordenamiento externo en 2 fases | Fase 1 por archivo (merge sort propio + runs), Fase 2 por partición de clave (mezcla k-vías con montículo propio). Solo 2 campos (`id`, `pid`). |
| `Indice` | Búsqueda binaria en disco sobre índice particionado | O(log n) lecturas; `buscar` y `buscarTodos`; rechaza índices con generación obsoleta. |
| `Compactador` | `PACK()`: copia activos a `.tmp` y reemplaza | Paralelo por archivo; sin journal ni recuperación si falla a mitad; borra índices y actualiza catálogo. |
| `Eliminador` | Borrado lógico | Puntual por índice o masivo en 2 pasadas (criterio estado/usuario). |
| `Verificador` | Consistencia datos ↔ índices | Muestreo paralelo + conteo de entradas por índice. |
| `ServidorConsultas` | Servidor concurrente sobre `ColaSincronizada` | Clientes → cola → hilos servidores → buzones; respuestas fuera de orden verificadas contra disco. |
| `Benchmark` | Comparación serial vs paralelo | Mide `INDEX` (fases 1 y 2) y `PACK` simulado; escribe CSV con speedup/eficiencia. |
| `PruebaE2E` | Escenario E2E del servidor de consultas | Genera → INDEX → purga → PACK → reindexa → servidor → verifica; artefacto PASS/FAIL. |
| `PoolHilos`, `ColaSincronizada` | Paralelismo explícito | Hilos `Thread` propios + cola FIFO con `synchronized/wait/notifyAll`; sin `ExecutorService`. |
| `LectorSecuencial`, `EscritorBloques` | E/S por bloques de 1 MB sobre RAF | Lectura/escritura secuencial con offsets; marcas de eliminación regrabadas en su posición. |
| `Ordenamiento`, `ListaLong`, `Bytes`, `Consola` | Utilidades propias | Merge sort, arreglo dinámico, codec big-endian, salida sincronizada. |

## 3. Línea base ejecutada (sin modificaciones)

Compilación:

```text
javac -encoding UTF-8 -d out src\lsdfms\*.java   -> OK
```

E2E previo (`resultados/legacy_v1/servidor_e2e.txt`, 5×16 MB, 8 clientes × 120 consultas, 16 hilos): **PASS**.

E2E ejecutado en esta auditoría (`resultados/legacy_v1/baseline_e2e_inicial.txt`, 5 archivos × 16 MB, 8 clientes × 120 consultas, 16 hilos):

```text
PASO 1. GENERAR DATOS DEL CASO REAL: 5 archivos, 1,676,269 registros, 80.5 MB
PASO 2. INDEX(): 2 índices construidos (id, pid)
PASO 4. PACK + REINDEXACIÓN: 329,139 registros eliminados físicamente
PASO 5. SERVIDOR DE CONSULTAS: 960/960 respuestas, 0 errores de verificación
PASO 6. VERIFICACIÓN: CORRECTO, 0 errores
RESULTADO: PASS (código de salida 0)
```

## 4. Brechas frente a la especificación de adaptación

| Requisito / fase | Estado inicial | Brecha |
|---|---|---|
| Caso de aplicación AquaData (calidad de agua del Rímac) | Implementado sobre bitácora time-sharing | El dominio, registros y UI no corresponden a AquaData. Se debe migrar el dominio conservando el motor y documentar procedencia de datos. |
| 5 índices | 2 índices (`id`, `pid`) | Faltan 3 índices con campos reales del dominio y consultas por rango. |
| Metadatos y recuperación | Catálogo binario reescrito sin atomicidad | Falta escritura atómica, reconstrucción del catálogo y validación catálogo ↔ disco. |
| PACK recuperable | `.tmp` + `Files.move` sin journal | Un fallo a mitad deja archivos mezclados y catálogo/índices incoherentes; sin prueba de fallo. |
| INDEX paralelo independiente de archivos | Fase 1 = 1 tarea por archivo | Con pocos archivos y muchos hilos no se aprovechan los hilos; falta segmentación. |
| Interfaz web AquaData | Solo CLI/menú | No existe backend HTTP, API ni interfaz Ambiental/Sostenible con módulos. |
| Observabilidad | Logs de consola y artefacto E2E | Falta estado de operación en curso, progreso, historial persistente y métricas consultables. |
| Despliegue remoto | No preparado | Falta configuración por entorno, guía/Dockerfile y decisión de topología (bloqueante). |
| Documentación de modelo de datos | `INFORME_AVANCE.md` describe v1 | Falta especificación v2 AquaData, contrato de formatos y migración. |

## 5. Materiales de curso revisados y decisión de alcance

- `SPECS.md`, `README.md`, `CODESTYLE.md`, `ROADMAP.md` (carpeta `aquadata_adaptation_docs/`).
- `indicaciones_profesor_proyecto_actualizado.md` (síntesis de clase y hoja de aplicación).
- `TRABAJO DE APLICACIÓN - Indexación y Compactación de Datos a Gran Escala` (enunciado).
- Ejemplos de clase: `DataIndex.java`, `SynchronizedQueue.java`, `Create_RAF.java`, `Demo_RAF2.java`, `ClusterComputing_1.java`, `MultiThreading_UbiGeo_*`, `SO_Tools.java`, `PP_Library.java`, datos `UbiGeo.txt`, `CCPP.txt`, `Configuracion.txt`, etc.

**Decisión registrada (ADR-001):** el proyecto existente implementa el caso time-sharing descrito en `INFORME_AVANCE.md`; la especificación de adaptación (`SPECS.md` §4, `ROADMAP.md` Fase 1 y módulos del README) define el producto **AquaData** con calidad de agua del río Rímac. Para no reconstruir desde cero, se conserva el motor LSDFMS (RAF, ordenamiento externo, búsqueda binaria en disco, pool explícito, cola sincronizada, verificación y benchmark) y se migra la capa de dominio a un **formato v2 AquaData** con 5 índices, manteniendo el historial de git y la compatibilidad de las utilidades del motor. La topología cloud, el volumen de 20 GB y la fuente definitiva de datos se registran como decisiones pendientes/parametrizables, no como requisitos inventados.

**Entregable de fase:** diagnóstico reproducible y línea base verificada (este documento + `resultados/baseline_e2e_inicial.txt`).
