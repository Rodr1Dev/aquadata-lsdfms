# Modelo de datos y contrato de persistencia (AquaData LSDFMS v2)

**Estado:** implementado y verificado (E2E `resultados/e2e_aquadata.txt`).
**Autoridad:** enunciado del trabajo de aplicación, indicaciones del profesor (clase y notas del 19/11/2026), especificación de adaptación (`aquadata_adaptation_docs/SPECS.md`) y código del motor.

## 1. Caso de uso: calidad del agua del río Rímac

AquaData LSDFMS administra la bitácora de monitoreo de calidad del agua del río Rímac como una sucesión de archivos binarios de acceso directo `F001.dat … Fnnn.dat`. Cada `Fk` es un lote consecutivo de la bitácora y contiene:

- la ficha (registro ESTACION) de los 12 puntos de muestreo, al inicio del lote;
- las mediciones de cada ronda de monitoreo (cada 15 minutos): 5 parámetros de sonda en línea en todas las estaciones, y cada 2 horas los 6 parámetros de laboratorio;
- un registro ALERTA a continuación de cada medición que cruza el umbral de ALERTA o EMERGENCIA.

Un "registro" es siempre una medición, una ficha o una alerta. El sistema no maneja procesos del sistema operativo; la palabra "proceso" no aparece en los datos.

| Necesidad del monitoreo | Operación |
|---|---|
| Ficha de un registro por su id | columna `id` del índice |
| Historial de la estación RJ-10 La Atarjea | columna `estacion` |
| Todas las mediciones de Plomo | columna `parametro` |
| Qué se midió entre dos fechas | rango sobre la columna `fecha` |
| Registros de la Cuenca Baja | columna `cuenca` |
| Dar de baja mediciones invalidadas | purga lógica y luego `PACK()` |
| Reconstruir referencias tras compactar | `INDEX()` paralelo |

## 2. Procedencia de los datos (fuente híbrida)

| Fuente | Qué aporta | Justificación |
|---|---|---|
| Catálogo de estaciones (curado) | 12 puntos referenciales del valle: código, nombre, distrito, cuenca, altitud, coordenadas aproximadas | Geografía pública del valle; no es el registro oficial de estaciones de ANA, OEFA ni SEDAPAL |
| Parámetros y umbrales | 11 parámetros con unidad, método y cuatro niveles operativos | Inspirados en los ECA para agua (D.S. 004-2017-MINAM, categorías 3 y 4), simplificados; no sustituyen la norma |
| Mediciones y alertas (sintético calibrado) | Valores deterministas por semilla con gradiente aguas abajo, temporada de lluvias (diciembre a abril), ciclo diario y episodios de relaves, huaicos y descargas urbanas | Se revisó Datos Abiertos (OEFA) y no había puntos del Rímac; los datos se etiquetan como sintéticos calibrados y no se presentan como oficiales |

## 3. Formato binario de los archivos de datos

`Fnnn.dat = [cabecera 80 bytes][ranura 0][ranura 1] … [ranura n-1]`, big-endian (`Bytes.java` sobre `RandomAccessFile`).

### 3.1 Ranuras de ancho fijo y registros de longitud variable (ADR-002)

Las notas del profesor del 19/11 piden "desperdicio de memoria" y "trabajar con el máximo de los registros", igual que `Create_RAF.java` (que rellena cada línea hasta un ancho fijo) y `Demo_RAF2.java` (que salta con `seek((k-1)*W)`). Por eso cada registro se guarda en una **ranura de W bytes**, con W igual a la longitud del registro más grande que admite el esquema:

| Tipo | Máximo | |
|---|---|---|
| MEDICION | 225 bytes | |
| ESTACION | 248 bytes | ← W |
| ALERTA | 243 bytes | |

El registro conserva su longitud real (campo `longitud`) y sus cadenas de longitud variable; el resto de la ranura es relleno con ceros. Consecuencias:

- acceso directo por posición: la ranura `i` (desde 1) está en `80 + (i-1)·W`;
- particionado trivial de los datos: el tramo de ranuras `[a, b)` se lee sin recorrer el resto del archivo, lo que permite repartir un mismo archivo entre varios hilos;
- validación fuerte de referencias: un offset que no cae en `80 + k·W` se rechaza;
- costo: alrededor del 50 % del archivo es relleno (la metadata lo reporta como `relleno`).

### 3.2 Cabecera (80 bytes)

| Offset | Tipo | Campo |
|---|---|---|
| 0 | int32 | magic `AQDF` (`0x41514446`) |
| 4 | int32 | versión = 2 |
| 8 | int32 | número de archivo |
| 12 | int32 | generación (+1 en cada PACK) |
| 16 | int32 | ancho de ranura W |
| 20 | int32 | reservado |
| 24 | int64 | ranuras ocupadas (activos + eliminados lógicos) |
| 32 | int64 | registros eliminados lógicamente |
| 40 | int64 | bytes útiles (suma de longitudes reales) |
| 48 | int64 | bytes útiles de los eliminados |
| 56 | int64 | fin de datos = 80 + ranuras · W |
| 64 | int64 | id mínimo |
| 72 | int64 | id máximo |

`CabeceraArchivo.leer` rechaza magic o versión distintos, W fuera de rango, un fin de datos que no corresponda a las ranuras declaradas y archivos más cortos que lo declarado (truncados).

### 3.3 Registro

| Offset | Tipo | Campo |
|---|---|---|
| 0 | int32 | longitud real (38 ≤ longitud ≤ W) |
| 4 | byte | tipo: 1 MEDICION, 2 ESTACION, 3 ALERTA |
| 5 | byte | marca: 0 activo, 1 eliminado lógicamente |
| 6 | int64 | id (único: número de archivo · 10¹⁰ + secuencia) |
| 14 | int64 | estación (101–112) |
| 22 | int64 | timestamp (ms epoch UTC) |
| 30 | int32 | parámetro (0 en ESTACION, 1–11 en MEDICION y ALERTA) |
| 34 | int32 | cuenca (1 Alta, 2 Media, 3 Baja) |
| 38 | … | carga útil |

- **MEDICION:** valor float64 (38), nivel byte (46), cadenas `unidad` (≤12), `metodo` (≤40), `observacion` (≤120).
- **ESTACION:** altitud int32 (38), latitud·10⁶ int32 (42), longitud·10⁶ int32 (46), cadenas `nombre` (≤40), `distrito` (≤32), `descripcion` (≤120).
- **ALERTA:** nivel byte (38), cadenas `mensaje` (≤120), `accion` (≤80).

Cadena variable = 2 bytes con la longitud + bytes UTF-8. Los topes están en `Formato.MAX_*`; el generador rechaza cualquier texto que los supere.

### 3.4 Catálogos

Cuencas 1–3, niveles 0 ÓPTIMO / 1 VIGILANCIA / 2 ALERTA / 3 EMERGENCIA y los 11 parámetros con sus umbrales están en `Dominio.java` y se exponen en `GET /api/esquema`.

| Código | Parámetro | Unidad | Óptimo / Vigilancia / Alerta / Emergencia |
|---|---|---|---|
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

## 4. Índice: un solo archivo, una columna por campo

Las notas del profesor ("1 solo índice", "cada índice un hilo") coinciden con `DataIndex.java`, donde una matriz `P[i][k]` guarda, para cada campo `k`, el orden de las posiciones. AquaData lo lleva a disco en `indice.idx`:

```text
[cabecera 32 B][columna id][columna estacion][columna parametro][columna fecha][columna cuenca]
```

- Cabecera: magic `LSIX` (0), versión 2 (4), número de columnas 5 (8), W (12), entradas por columna N (16), generación de datos con la que se construyó (24).
- Cada columna tiene N entradas de 16 bytes (`clave int64 + ubicación int64`), ordenadas por `(clave, ubicación)`. N = registros activos.
- La columna k empieza en `32 + k·N·16`; la entrada i de esa columna está en `32 + k·N·16 + i·16`.
- Ubicación = `(número de archivo << 48) | offset de la ranura`. El índice nunca copia el dato.
- Consulta: búsqueda binaria con `seek()` (O(log N) lecturas). Para claves repetidas se usan dos búsquedas (cota inferior y superior) para contar sin recorrer, y se leen solo las entradas que se muestran.

| Columna | Clave | Tipo | Uso |
|---|---|---|---|
| `id` | `OFF_ID` | única | ficha de un registro |
| `estacion` | `OFF_ESTACION` | repetida | historial de un punto |
| `parametro` | `OFF_PARAMETRO` | repetida (0 = fichas) | mediciones de un parámetro |
| `fecha` | `OFF_TS` | ordenada | rangos temporales |
| `cuenca` | `OFF_CUENCA` | repetida | ámbito territorial |

El índice queda obsoleto cuando la suma de generaciones de F1..Fn cambia (después de PACK); `Indice.abrir` lo rechaza con un mensaje que pide ejecutar INDEX.

## 5. INDEX(): paralelismo de datos y paralelismo funcional

1. **Fase 1 (datos).** Las ranuras de todos los archivos se parten en tramos de 262 144 ranuras. Los hilos trabajadores (`index-N`) toman tramos de una `ColaSincronizada`, leen su tramo con `LectorSecuencial`, extraen las 5 claves de cada registro activo, ordenan cada campo con el merge sort propio y escriben un run por campo en `tmp_runs/`.
2. **Fase 2 (funcional).** Cinco hilos con nombre (`indice-id`, `indice-estacion`, `indice-parametro`, `indice-fecha`, `indice-cuenca`) fusionan los runs de su campo con un montículo propio y escriben su columna en `indice.idx.tmp`. Las columnas son regiones disjuntas calculadas de antemano, así que las escrituras no necesitan sincronización.
3. El coordinador comprueba que cada columna tenga N entradas, escribe la cabecera, hace `fsync` y reemplaza `indice.idx` de forma atómica.

Con `hilos = 1` todo corre en un hilo: es la referencia serial. El archivo resultante es idéntico byte a byte al paralelo porque las columnas están ordenadas por `(clave, ubicación)`; el benchmark y la E2E lo comprueban con SHA-256.

## 6. Repositorio de metadatos (`metadata.cat`)

Binario con magic `LSMD`, versión 2: fecha, última operación, esquema (registro, campo, tipo, descripción), archivos (tamaño, ranuras, eliminados, bytes útiles, bytes útiles eliminados, generación, W, id mínimo y máximo), columnas del índice (entradas, tamaño, generación) y marca final `END!` para detectar escrituras incompletas. Se escribe en `metadata.cat.tmp`, `fsync` y reemplazo atómico. Si falta, está corrupto o no coincide con las cabeceras físicas, `Recuperador` lo reconstruye con `Metadata.reconstruir`.

## 7. Borrado lógico y `PACK()`

- **Borrado lógico:** la marca del registro pasa de 0 a 1 en su ranura y se hace `fsync`; después la cabecera del archivo suma el registro a `eliminados` (otro `fsync`) y se actualiza el catálogo. Al terminar, purgar y eliminar reconstruyen el índice: las posiciones no cambian (eso lo hace PACK), solo desaparecen las entradas de los registros marcados.
- **Contrato del índice:** `indice.idx` contiene solo registros activos. Como no existe inserción, un índice cuyo número de entradas no coincide con los activos del catálogo refleja eliminaciones posteriores al último INDEX y se considera no vigente (`Indice.abrir` lo rechaza y el estado lo informa). Así `verificar`, `buscar`, el servidor de consultas y la API dan el mismo resultado antes y después de PACK.
- **Purga cortada:** si el proceso muere entre el volcado de marcas y la cabecera, `recuperar` recuenta las marcas reales de cada archivo, corrige la cabecera, reconstruye el catálogo y retira el índice desfasado; después hay que ejecutar INDEX.
- **Criterios de purga** (`Eliminador`, un hilo por archivo): `parametro=P`, `estacion=E`, `nivel=N`, `antes=fecha`. Nunca se purgan las fichas ESTACION.
- **PACK transaccional:**
  1. Fase A paralela (un hilo por archivo): copia solo las ranuras activas a `Fnnn.dat.tmp`, cabecera con generación + 1, `fsync`, y valida el temporal (cabecera, tamaño, generación, conteos leídos = declarados).
  2. Punto de confirmación: `pack.journal` con cada archivo y la generación esperada.
  3. Commit: reemplazo atómico de cada original por su temporal.
  4. Final: borrar el índice obsoleto, actualizar metadata y borrar el journal; el coordinador reconstruye el índice con INDEX().
- **Recuperación:** con journal se completan los reemplazos pendientes (roll-forward); sin journal se borran los temporales huérfanos y los originales siguen valiendo. Un PACK nuevo se niega mientras exista un journal. En ambos casos se recuentan las marcas (ver purga cortada) y un registro corrupto hace fallar la recuperación en vez de declarar el repositorio coherente.
- **Bloqueo entre procesos:** `.lsdfms.lock` en la carpeta de datos, tomado con `FileLock` por el servidor web (toda su vida) y por las operaciones de escritura de la consola.
- **Fallos inyectables:** `pack --fallo pre` y `pack --fallo mid` terminan la JVM con `Runtime.halt(3)` en el punto indicado; la E2E los ejecuta en una JVM hija.

## 8. Validación

- Registro: longitud en `[38, W]`, tipo 1–3, marca 0–1, cuenca 1–3, parámetro 0 solo para ESTACION y 1–11 para el resto, estación entre las 12 del catálogo, y cada cadena de longitud variable (2 bytes de longitud + UTF-8) dentro de la longitud declarada del registro.
- Referencias: archivo existente, offset dentro de los datos y alineado a ranura, registro válido.
- `Verificador`: catálogo = cabeceras y tamaños; índice vigente (si no, falla con el motivo); cada columna con tantas entradas como activos; muestra datos → índice en las 5 columnas por búsqueda binaria compuesta `(clave, ubicación)`; muestra índice → datos con clave correcta, registro activo y claves ordenadas.

## 9. Migración desde v1

La versión anterior (magic `LSDF`, bitácora de un centro de cómputo con registros PROCESO/TURNO/EVENTO y dos índices) se reemplazó por el dominio del Rímac. Se conservaron las piezas del motor: `RandomAccessFile` con buffers propios, merge sort, mezcla de k vías con montículo, búsqueda binaria en disco, `PoolHilos`, `ColaSincronizada`, servidor de consultas y benchmark. Los repositorios v1 se rechazan por magic/versión y deben regenerarse; la implementación v1 sigue en el historial de git.
