# Fase 1 — Modelo de datos y contrato de persistencia (AquaData LSDFMS v2)

**Estado:** adoptado el 2026-12-15 (ADR-001 en `AUDITORIA_INICIAL.md`).
**Autoridad:** enunciado del trabajo de aplicación, indicaciones del profesor, especificación de adaptación (`aquadata_adaptation_docs/SPECS.md`) y código existente del motor LSDFMS.

## 1. Caso de uso: calidad del agua del río Rímac

AquaData LSDFMS administra la bitácora de monitoreo de calidad del agua del río Rímac (Lima, Perú) como una sucesión de archivos binarios de acceso directo `F001.dat … Fnnn.dat` (componentes del repositorio). Cada archivo `Fk` es un **lote/sector de monitoreo** que contiene:

- el catálogo local de **puntos de muestreo (estaciones)** que le corresponden,
- las **mediciones** fisicoquímicas y de metales tomadas en esas estaciones a lo largo del tiempo,
- las **alertas** operativas emitidas cuando una medición cruza un umbral de vigilancia.

Consultas de dominio que motivan los índices:

| Necesidad del monitoreo | Operación LSDFMS |
|---|---|
| "Muéstrame la ficha del registro X" | Consulta por índice `id` (clave única) |
| "Historial completo de la estación RJ-06 Chosica" | Consulta por índice `estacion` |
| "Todas las mediciones de Plomo (Pb)" | Consulta por índice `parametro` |
| "¿Qué pasó entre el 2025-06-01 y el 2025-06-30?" | Rango sobre índice `fecha` (ordenado) |
| "Registros de la Cuenca Baja" | Consulta por índice `cuenca` |
| "Dar de baja muestras invalidadas de un parámetro / estación" | Eliminación lógica (`marca=1`) y luego **PACK()** |
| "Reindexar tras compactar" | **INDEX()** paralelo |

## 2. Procedencia de los datos (fuente híbrida)

| Fuente | Qué aporta | Procedencia / justificación |
|---|---|---|
| **Catálogo de estaciones (curado)** | 12 puntos referenciales a lo largo del valle del Rímac: código, nombre, distrito, cuenca (Alta/Media/Baja), altitud y coordenadas aproximadas. | Construido a partir de geografía pública del valle (distritos ribereños y localidades conocidas). Las coordenadas son aproximadas y **no** constituyen un registro oficial de estaciones de ANA/OEFA. |
| **Catálogo de parámetros y umbrales** | 11 parámetros (pH, turbidez, oxígeno disuelto, conductividad, temperatura, DBO5, Pb, Cd, As, coliformes termotolerantes, nitratos), unidades y umbrales operativos de nivel. | Parámetros e unidades usuales en monitoreo de agua superficial; umbrales referenciales inspirados en los ECA para agua (D.S. 004-2017-MINAM, categorías 3 y 4) y simplificados para el simulador. **No sustituyen la norma oficial.** |
| **Mediciones y alertas (sintético calibrado)** | Valores deterministas generados por semilla que siguen un gradiente aguas abajo (más turbidez, conductividad, DBO5, metales y coliformes; menor oxígeno disuelto), estacionalidad y episodios de contaminación que disparan alertas. | El generador es parte del proyecto (`Generador.java`). Se exploró el portal de Datos Abiertos del Perú (OEFA, monitoreos de agua en evaluaciones ambientales tempranas, 50 MB, 13 evaluaciones) y no contenía puntos del Rímac; por eso no se reemplazaron datos oficiales inexistentes por datos ficticios presentados como oficiales. Los datos generados se etiquetan explícitamente como **representativos/sintéticos calibrados**. |

La fuente es **híbrida**: catálogo referencial curado + mediciones sintéticas calibradas. Cualquier reemplazo futuro por microdatos oficiales de ANA requiere el mismo esquema binario v2 (o un importador) y se documenta como fuente separada.

## 3. Formato binario v2 de los archivos de datos

`Fnnn.dat` = `[cabecera 64 bytes][registro][registro]…[registro]`. Todo es big-endian, codificado con `Bytes.java` sobre `RandomAccessFile`.

### 3.1 Cabecera (64 bytes)

| Offset | Tipo | Campo |
|---|---|---|
| 0 | int32 | magic `AQDF` (`0x41514446`) |
| 4 | int32 | versión del formato = 2 |
| 8 | int32 | número de archivo (`n`) |
| 12 | int32 | generación (aumenta en 1 con cada PACK) |
| 16 | int64 | total de registros físicos (activos + eliminados lógicamente) |
| 24 | int64 | registros marcados como eliminados lógicamente |
| 32 | int64 | bytes ocupados por registros eliminados lógicamente |
| 40 | int64 | fin de datos (offset del primer byte tras el último registro) |
| 48 | int64 | id mínimo |
| 56 | int64 | id máximo |

### 3.2 Registro de longitud variable

El campo `longitud` (int32) delimita cada registro y es el primer campo de todos los tipos.

| Offset | Tipo | Campo | Descripción |
|---|---|---|---|
| 0 | int32 | longitud | bytes totales del registro (incluye estos 4 bytes); `38 ≤ longitud ≤ 65536` |
| 4 | byte | tipo | 1 = MEDICION, 2 = ESTACION, 3 = ALERTA |
| 5 | byte | marca | 0 = activo, 1 = eliminado lógicamente (PACK lo elimina físicamente) |
| 6 | int64 | id | clave única del registro |
| 14 | int64 | estacion | código de estación (101–112) |
| 22 | int64 | timestamp | instante en milisegundos epoch UTC |
| 30 | int32 | parametro | 0 = catálogo (registro ESTACION), 1–11 = parámetro medido |
| 34 | int32 | cuenca | 1 = Cuenca Alta, 2 = Cuenca Media, 3 = Cuenca Baja |
| 38 | … | carga útil | según tipo |

**MEDICION (tipo 1):**

| Offset relativo | Tipo | Campo |
|---|---|---|
| 38 | float64 (IEEE 754) | valor |
| 46 | byte | nivel (0 ÓPTIMO, 1 VIGILANCIA, 2 ALERTA, 3 EMERGENCIA) |
| 47 | cadena variable | unidad |
| … | cadena variable | metodo (p. ej. sonda multiparamétrica / laboratorio) |
| … | cadena variable | observacion |

**ESTACION (tipo 2):**

| Offset relativo | Tipo | Campo |
|---|---|---|
| 38 | int32 | altitud (msnm) |
| 42 | int32 | latitud × 1 000 000 (grados) |
| 46 | int32 | longitud × 1 000 000 (grados) |
| 50 | cadena variable | nombre |
| … | cadena variable | distrito |
| … | cadena variable | descripcion |

**ALERTA (tipo 3):**

| Offset relativo | Tipo | Campo |
|---|---|---|
| 38 | byte | nivel (1–3) |
| 39 | cadena variable | mensaje |
| … | cadena variable | accion |

**Cadena variable:** 2 bytes big-endian con la longitud en bytes + bytes UTF-8 (máx. 65 535; en la práctica < 512). Es el mecanismo que da longitud variable a los campos.

### 3.3 Catálogos de dominio

- **Cuencas:** 1 = Cuenca Alta, 2 = Cuenca Media, 3 = Cuenca Baja.
- **Niveles:** 0 = ÓPTIMO, 1 = VIGILANCIA, 2 = ALERTA, 3 = EMERGENCIA.
- **Parámetros:**

| Código | Parámetro | Unidad | Umbral operativo (ÓPTIMO / VIGILANCIA / ALERTA / EMERGENCIA) |
|---|---|---|---|
| 0 | Catálogo (solo ESTACION) | — | — |
| 1 | pH | pH | 6.5–8.5 / 6.0–9.0 / 5.5–9.5 / fuera |
| 2 | Turbidez | NTU | ≤25 / ≤50 / ≤100 / >100 |
| 3 | Oxígeno disuelto | mg/L | ≥6 / ≥5 / ≥4 / <4 |
| 4 | Conductividad eléctrica | µS/cm | ≤500 / ≤1000 / ≤1500 / >1500 |
| 5 | Temperatura | °C | ≤20 / ≤23 / ≤25 / >25 |
| 6 | DBO5 | mg/L | ≤3 / ≤6 / ≤10 / >10 |
| 7 | Plomo (Pb) | mg/L | ≤0.001 / ≤0.0025 / ≤0.005 / >0.005 |
| 8 | Cadmio (Cd) | mg/L | ≤0.0005 / ≤0.001 / ≤0.0025 / >0.0025 |
| 9 | Arsénico (As) | mg/L | ≤0.005 / ≤0.01 / ≤0.02 / >0.02 |
| 10 | Coliformes termotolerantes | NMP/100 mL | ≤1000 / ≤2000 / ≤4000 / >4000 |
| 11 | Nitratos | mg/L | ≤10 / ≤20 / ≤40 / >40 |

## 4. Índices (5 en total)

Cada índice es un conjunto de particiones `indice_<campo>_pNN.idx`, cada una con `[cabecera 32 B][entradas de 16 B]` ordenadas por `(clave, ubicación)`.

- Cabecera de partición: magic `LSIX` (0), versión 2 (4), código de campo (8), total de particiones (12), entradas de la partición (16), generación de los datos con la que se construyó (24).
- Entrada: `long clave (8 B) + long ubicación (8 B)`.
- Ubicación: `(número de archivo << 48) | offset dentro del archivo`. Solo referencias, nunca copia del dato.

| # | Campo | Clave extraída | Tipo | Uso de dominio |
|---|---|---|---|---|
| 0 | `id` | `OFF_ID` (int64) | primaria, única | Ficha de un registro; acceso directo O(log n) |
| 1 | `estacion` | `OFF_ESTACION` (int64) | secundaria, repetida | Historial de una estación; `Purgar` por estación |
| 2 | `parametro` | `OFF_PARAMETRO` (int32→int64) | secundaria, repetida | Mediciones de un parámetro; catálogo (`0`) para estaciones |
| 3 | `fecha` | `OFF_TS` (int64) | secundaria, ordenada | Consultas por rango temporal (`desde`–`hasta`) |
| 4 | `cuenca` | `OFF_CUENCA` (int32→int64) | secundaria, repetida | Ámbito territorial (Alta/Media/Baja) |

Las entradas de cada índice se ordenan por `(clave, ubicación)`. El índice `fecha` puede recorrerse secuencialmente en disco para rangos. Los 5 índices se construyen con el mismo `INDEX()` paralelo; `Verificador` comprueba los 5.

## 5. Repositorio de metadatos (`metadata.cat`)

Archivo binario con magic `LSMD`, versión 2: fecha, última operación, esquema (registro, campo, tipo, descripción), lista de archivos `F1..Fn` (tamaño, total, eliminados, bytes eliminados, generación, idMin, idMax) e índices existentes (campo, archivo, particiones, entradas, tamaño, generación). Se escribe de forma atómica (`metadata.cat.tmp` → reemplazo) y puede reconstruirse desde las cabeceras físicas (`Metadata.reconstruir`) si falta o está corrupto.

## 6. Borrado lógico, purga y contrato de `PACK()`

- **Borrado lógico:** cambiar `marca` de 0 a 1 en el registro (acceso directo). El registro sigue ocupando espacio y su cabecera actualiza `eliminados` y `bytesEliminados`. Los índices no cambian de generación: las consultas leen el registro apuntado y omiten los marcados como eliminados.
- **Criterios de purga (eliminación lógica masiva paralela):** `parametro=P`, `estacion=E`, `nivel=N`, `antes=<fecha>` (política de retención). Se ejecuta una pasada por archivo en paralelo.
- **`PACK()` transaccional y recuperable:**
  1. **Fase A (paralela, un hilo por archivo):** copiar solo registros activos a `Fnnn.dat.tmp`, escribir cabecera nueva con `generación+1`, `eliminados=0`, `totalRegistros=copiados`, y validar el temporal (cabecera, generación, tamaño, total, idMin/idMax). Los originales no se tocan.
  2. **Punto de confirmación:** escribir el journal `pack.journal` con la lista de archivos y generaciones esperadas.
  3. **Commit:** reemplazar atómicamente cada `Fnnn.dat.tmp` por `Fnnn.dat`. Si el proceso se interrumpe, `Recuperador` lee el journal y **completa** los reemplazos pendientes usando los `.tmp` ya validados (roll-forward). Los índices antiguos quedan obsoletos porque su generación ya no coincide con la suma de generaciones de datos.
  4. **Finalización:** borrar índices obsoletos, actualizar metadatos y eliminar el journal. El coordinador ejecuta luego `INDEX()` paralelo para reconstruir los 5 índices.
  5. **Fallo antes del punto de confirmación:** los `.tmp` huérfanos se eliminan en la recuperación; los originales y los índices antiguos siguen siendo válidos.
- **Inyección de fallos para verificación:** `pack --fallo pre` (tras Fase A, antes del journal) y `pack --fallo mid` (tras reemplazar el primer archivo) permiten demostrar la recuperación en E2E.

## 7. Migración desde el formato v1 (time-sharing)

El código previo (v1, magic `LSDF`) usaba 2 índices (`id`, `pid`) y registros PROCESO/TURNO/EVENTO. La migración v2 conserva las clases y algoritmos del motor (`Indexador`, `Indice`, `Compactador`, `PoolHilos`, `ColaSincronizada`, `LectorSecuencial`, `EscritorBloques`, `Ordenamiento`, `ListaLong`, `Benchmark`, `ServidorConsultas`) y reemplaza la capa de dominio. Los repositorios v1 no se mezclan con v2: se detectan por magic/versión y deben regenerarse con el generador AquaData; el historial de git conserva la implementación v1 (commit de línea base). No hay datos v1 persistidos en el repositorio.

## 8. Reglas de validación

- Longitud de registro entre `38` y `65 536`; tipo en `{1,2,3}`; marca en `{0,1}`; cuenca en `{1,2,3}`; parámetro en `0..11` (0 solo para ESTACION; 1..11 para MEDICION y ALERTA); nivel en `0..3`; cadenas dentro de los límites del registro; referencias de índice con archivo y offset dentro de `Fnnn.dat` y apuntando a un registro con la clave esperada.
- `LectorSecuencial` valida longitud y truncamiento; `CabeceraArchivo` valida magic, versión y `finDatos`; `Indice` valida magic/versión/generación; `Metadata.leer` valida magic/versión y `Metadata.reconstruir` regenera el catálogo desde disco.
- `Verificador` comprueba: catálogo ↔ cabeceras ↔ tamaños; cantidad de entradas de cada índice = registros activos; muestra de registros activos presente en los 5 índices mediante búsqueda binaria compuesta `(clave, ubicación)`; muestra de entradas de índice → registro activo con la clave y ubicación correctas.
