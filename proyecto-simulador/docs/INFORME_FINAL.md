# Informe final — AquaData LSDFMS

## Indexación y compactación paralela de un LSDFMS aplicada a la calidad del agua del río Rímac

**Curso:** Programación Concurrente y Paralela · **Modalidad:** grupal
**Integrantes:** Tejeda Sebastian · Arroyo Luis · Dulanto Gianpierre · Morales Luis · Bizarro Luis

---

## 1. Problema y objetivo

Un **Large Scale Data File Management System (LSDFMS)** es una sucesión de archivos `F1, F2, …, FN` organizados en modo de **acceso directo**, con registros y campos de **longitud variable**, gestionados mediante un **repositorio de metadatos** y una **estructura de índices** que permite recuperar cualquier registro en tiempo logarítmico.

El objetivo del trabajo es estudiar, analizar, diseñar e implementar una solución de **computación paralela** que optimice el rendimiento de un LSDFMS mediante dos operaciones:

- **`INDEX()`** — construcción de índices persistentes que contienen referencias a las posiciones de los registros, ordenadas por campo.
- **`PACK()`** — compactación que elimina físicamente los registros marcados para eliminación, conserva los activos y mantiene consistentes índices y metadatos.

La solución se asocia a un caso real y trabaja sobre archivos binarios en disco, no sobre colecciones completas en memoria.

## 2. Caso de aplicación: AquaData y el río Rímac

**AquaData LSDFMS** administra la bitácora de monitoreo de calidad del agua del valle del río Rímac. Cada archivo `Fk` es un componente/lote de monitoreo que contiene registros binarios de tres tipos:

- **`ESTACION`**: ficha del punto de muestreo (código, nombre, distrito, cuenca, altitud, coordenadas, descripción).
- **`MEDICION`**: valor de un parámetro fisicoquímico o metal (pH, turbidez, oxígeno disuelto, conductividad, temperatura, DBO5, plomo, cadmio, arsénico, coliformes termotolerantes, nitratos), con unidad, método, nivel de alerta y observación.
- **`ALERTA`**: evento operativo generado cuando una medición alcanza nivel `ALERTA` o `EMERGENCIA`, con mensaje y acción recomendada.

La **procedencia de datos es híbrida y explícita** (`docs/MODELO_DATOS.md`):

- **Catálogo referencial curado** de 12 puntos del valle del Rímac, 4 por cuenca (Alta, Media y Baja), con distritos y coordenadas aproximadas. No es un registro oficial de ANA/OEFA.
- **Mediciones y alertas sintéticas calibradas** por semilla: siguen un gradiente aguas abajo (mayor turbidez, conductividad, DBO5, metales y coliformes; menor oxígeno disuelto), estacionalidad de lluvias (diciembre–marzo) y episodios de contaminación. Los umbrales son operativos referenciales inspirados en los ECA para agua (D.S. 004-2017-MINAM) y no sustituyen la norma oficial.
- Se exploró el portal de Datos Abiertos del Perú (conjunto OEFA de monitoreos de agua en evaluaciones ambientales tempranas, ~50 MB, 13 evaluaciones) y no contenía puntos del Rímac; por ello los registros generados se etiquetan como representativos y no se presentan como datos oficiales.

El generador es determinista y paralelo (una tarea por archivo); el tamaño y la semilla son parametrizables (`--archivos`, `--mb`, `--semilla`).

## 3. Diseño del LSDFMS (formato v2 `AQDF`)

### 3.1 Archivos y registros

- `Fnnn.dat` = `[cabecera 64 B][registro][registro]…`; cabecera con magic `AQDF`, versión 2, número de archivo, generación (aumenta con cada `PACK`), total de registros, eliminados lógicos, bytes eliminados, fin de datos e id mínimo/máximo.
- **Registro de longitud variable:** `int32 longitud` (delimita el registro), `tipo`, `marca` (0 activo / 1 eliminado lógico), `id` (int64), `estacion` (int64), `timestamp` (int64), `parametro` (int32), `cuenca` (int32) y carga útil específica. Las cadenas son campos variables con prefijo de longitud (2 bytes) + UTF-8. El esquema completo está en `docs/MODELO_DATOS.md`.
- **Acceso directo:** toda la E/S usa `RandomAccessFile` con `seek()` y buffers propios de 1 MB (`LectorSecuencial`, `EscritorBloques`); `Metadata.leerRegistro` lee un registro en `(archivo, offset)` sin recorrer el archivo.

### 3.2 Índices (5)

Cada índice se particiona por rango de clave: `indice_<campo>_pNN.idx` = `[cabecera 32 B][entrada 16 B]…`, con entradas `(clave int64, ubicación int64)` ordenadas por `(clave, ubicación)`, donde `ubicación = (nº archivo << 48) | offset`. Un índice guarda **solo referencias**, nunca copia el dato.

| Campo | Tipo | Uso de dominio |
|---|---|---|
| `id` | primaria única | Ficha de un registro (búsqueda exacta O(log n)) |
| `estacion` | secundaria repetida | Historial de una estación de muestreo |
| `parametro` | secundaria repetida | Registros de un parámetro; clave 0 = catálogo de estaciones |
| `fecha` | secundaria ordenada | Consultas por rango temporal (`desde`–`hasta`) |
| `cuenca` | secundaria repetida | Ámbito territorial (Alta / Media / Baja) |

La consulta elige la partición por la primera clave y hace búsqueda binaria con `seek()`: O(log n) lecturas sin cargar el índice en memoria (con 2,4 M registros y 8 particiones, ~18-22 lecturas). Para claves repetidas se recorre el tramo contiguo por bloques; para rangos se localiza la cota inferior y se avanza por el índice `fecha`. Las tuplas exactas `(clave, ubicación)` se buscan con búsqueda binaria compuesta O(log n), usada por el verificador.

### 3.3 Repositorio de metadatos

`metadata.cat` (magic `LSMD`, versión 2) describe el esquema, los archivos `F1..Fn` con sus estadísticas y generación, y los índices existentes. Se escribe de forma **atómica** (`metadata.cat.tmp` → reemplazo) y puede **reconstruirse** desde las cabeceras físicas si falta o está corrupto (`Metadata.leerORecuperar` / `Recuperador`).

## 4. `INDEX()`: ordenamiento externo paralelo en dos fases

Con datos a gran escala los pares `(clave, ubicación)` de los 5 campos no caben en memoria; `INDEX()` es un **ordenamiento externo** con paralelismo explícito:

1. **Fase 1 — recorrer y ordenar (paralela):** cada tarea recorre un archivo o un **segmento** de él. Si hay más hilos que archivos, cada archivo se divide en hasta 8 segmentos con límites que caen exactamente al inicio de un registro (calculados con un recorrido previo de longitudes). Cada hilo acumula `CAP_RUN = 262 144` registros activos con sus 5 claves y ubicación; al llenar el bloque ordena cada campo con un **merge sort propio** (`Ordenamiento`) y vuelca runs ordenados de 16 B por entrada. Los registros con `marca=ELIMINADO` no se indexan.
2. **Fase 2 — fusionar por rangos (paralela):** por cada campo se toman cuantiles de una muestra de claves de los runs para definir P−1 cortes; una búsqueda binaria con `seek()` calcula dónde empieza cada rango en cada run. Cada tarea fusiona su rango con una **mezcla de k vías sobre montículo mínimo propio** (`Indexador.fusionarParticion`) y escribe una partición del índice. Se eliminan particiones vacías consecutivas cuando un corte se repite (campos de baja cardinalidad como `cuenca`).
3. **Publicación:** se mueven las particiones parciales a sus nombres definitivos, se actualiza `metadata.cat` y se limpia `tmp_runs`. Es idempotente: puede reejecutarse tras una interrupción.

Cada índice lleva en su cabecera la **generación** (suma de generaciones de los archivos) con la que fue construido; si no coincide con la actual, la consulta se rechaza con “índice obsoleto”.

## 5. `PACK()`: compactación paralela, transaccional y recuperable

1. **Borrado lógico previo:** `Eliminador` marca `marca=1` por `id`, `estacion` (acceso directo vía índice) o en masa por criterio de dominio (`parametro`, `estacion`, `nivel`, `antes`), en paralelo por archivo con `LectorSecuencial` en modo `rw` que regraba la marca en su misma posición. El archivo no se reduce hasta `PACK`.
2. **Fase A (paralela, un hilo por archivo):** copia solo los registros activos a `Fnnn.dat.tmp`, escribe cabecera con `generacion+1`, `eliminados=0`, `totalRegistros=copiados`, y **valida** el temporal (cabecera, número, generación, total, `finDatos` = tamaño). Los originales no se tocan.
3. **Punto de confirmación (`pack.journal`):** se escribe atómicamente un journal con cada archivo y las generaciones esperadas.
4. **Commit:** reemplaza atómicamente cada `.tmp` validado por `Fnnn.dat`. Si el proceso cae a mitad, `Recuperador` lee el journal y **completa** los reemplazos pendientes con los `.tmp` (roll-forward); el archivo ya reemplazado se reconoce por su generación. Los índices antiguos quedan obsoletos y las consultas los rechazan.
5. **Finalización:** se borran índices obsoletos, se actualiza `metadata.cat`, se elimina el journal y el coordinador ejecuta `INDEX()` paralelo. Si el fallo ocurre antes del journal (Fase A), `recuperar` elimina los `.tmp` huérfanos y los originales e índices siguen válidos.

Para verificación se inyectan fallos controlados con `pack --fallo pre` y `pack --fallo mid`; el escenario E2E demuestra ambos caminos y comprueba que la huella de registros activos (cantidad, suma y xor de ids) se preserva exactamente.

## 6. Paralelismo y coordinación

**Paralelismo explícito**, sin `ExecutorService` ni streams paralelos:

| Elemento | Clase | Papel |
|---|---|---|
| Cola sincronizada FIFO | `ColaSincronizada<T>` | Lista enlazada propia protegida con `synchronized`; `wait()` si está vacía, `notifyAll()` al insertar/cerrar. |
| Pool de hilos trabajadores | `PoolHilos` | Crea `N` objetos `Thread` con nombre (`index-1`, `fusion-2`, `pack-3`, `purga-4`, `verif-5`); consumen tareas de la cola; propagan el primer error y vacían lo pendiente. Cada tarea completada reporta progreso real a `Progreso`. |
| Secciones críticas | `Indexador`, `Compactador`, `Eliminador`, `Verificador` | Solo para acumular resultados compartidos (`synchronized`). |
| Propiedad de datos | diseño | Cada hilo es dueño de su archivo, segmento, partición o rango: no hay dos hilos escribiendo la misma región. |
| Servidor de consultas | `ServidorConsultas` | Clientes → cola sincronizada de solicitudes → hilos servidores con su propio `Indice` por campo → buzón por cliente; respuestas fuera de orden verificadas leyendo el registro directamente del disco. |

**Unidades de trabajo:** en `INDEX`, Fase 1 por archivo/segmento y Fase 2 por campo y partición; en `PACK`, un archivo por tarea; en purga, un archivo por tarea; en verificación, un archivo por tarea y muestreo de entradas de índice. La segmentación de Fase 1 permite aprovechar los hilos aunque haya menos archivos que hilos (con 5 archivos y 8 hilos se generan 10 tareas).

**Observabilidad:** cada línea de log de tarea incluye el nombre del hilo (`Consola.hilo`). El gestor de operaciones web captura logs y progreso reales (`tareasHechas/tareasTotal`, etapa, duración) y los expone en `/api/operacion` y en la UI; el historial persistente se guarda en `resultados/historial.jsonl`. No se muestran métricas simuladas.

## 7. Interfaz web AquaData

Backend `ServidorWeb` sobre `com.sun.net.httpserver` (JDK, sin dependencias) y frontend estático `web/` (HTML/CSS/JS vanilla, sin CDN, funciona offline) con dirección visual **Ambiental / Sostenible** (verde bosque, verde agua, menta, fondos claros, ondas SVG del río). Módulos: Inicio, Mediciones, Puntos de muestreo, Archivos, Índices, Procesamiento, Monitoreo, Reportes e historial, Configuración. Distingue estados inactivo/en ejecución/completado/fallido, exige confirmación para operaciones destructivas (`generar`, `purgar`, `pack`, `benchmark`), bloquea operaciones concurrentes y ofrece estados vacío/carga/error. El contrato de la API está en `docs/CONTRATO_API.md`.

## 8. Verificación y resultados

### 8.1 E2E completo del motor (`resultados/e2e_aquadata.txt`: **PASS**)

Escenario: 5 archivos × 16 MB, 683 845 registros iniciales; INDEX serial (1 hilo) vs paralelo (8 hilos); consultas por los 5 índices; purga lógica de plomo; PACK con fallo pre-commit y mid-commit; servidor concurrente; catálogo corrompido; verificación final.

| Comprobación | Resultado |
|---|---|
| INDEX serial vs paralelo | 980 ms vs 675 ms (**1.45×**; fase 1 607→307 ms; 10 segmentos); huella lógica de los 5 índices **IDÉNTICA** |
| Consultas por los 5 índices | `id` ubicación exacta en 18 lecturas; `estacion`, `parametro`, `cuenca` contienen el registro; rango `fecha` ±2 días devuelve 20 resultados dentro del rango y rango futuro vacío |
| Purga lógica (`parametro=7`, Plomo) | 65 584 registros marcados (7.7 MB); tamaño en disco sin cambios (80.0 MB); activos 683 845 → 618 261; registro marcado legible con marca ELIMINADO |
| PACK fallo pre-commit | Excepción controlada; 5 temporales eliminados por recuperación; generaciones e índices intactos; sin pérdida |
| PACK fallo mid-commit | Journal presente; índice obsoleto rechazado; roll-forward completó 5 archivos; generaciones +1; reindexación de 5 índices con 618 261 entradas; 0 → journal eliminado |
| Preservación de activos | 618 261 registros (suma ids = 18 401 172 291 504 346, xor = 49 999 997 362) **IDÉNTICOS**; tamaño 80.0 → 72.3 MB |
| Servidor concurrente (8 clientes × 120 consultas, 8 hilos) | 960/960 respuestas; **0 errores**; 668 respuestas fuera de orden; 14 646 referencias verificadas contra disco; latencia servidor ~1 014 µs promedio |
| Catálogo corrupto | Reconstruido desde cabeceras físicas (5 archivos, 5 índices) |
| Verificación final | 306 muestras × 5 campos = 1 530 referencias; 2 005 entradas de índice; **0 errores**; consulta posterior a PACK correcta |

### 8.2 E2E de la interfaz web (`resultados/e2e_web.txt`: **PASS**)

Chrome headless conducido por CDP contra el backend real y un repositorio nuevo: 30+ comprobaciones en 15 pasos (repositorio vacío → generar con confirmación → INDEX → Inicio → consulta de mediciones por parámetro con 50 filas y lecturas de índice → 12 estaciones → “Ver mediciones” → inspección de `F001.dat` → purgar 9 798 registros → PACK 12.0 → 10.9 MB, 5 índices reindexados con 94 866 entradas → verificar `CORRECTO` → Índices → Monitoreo con métricas reales de JVM → Benchmark hilos 1,2 → Reportes → Configuración). Resultado: **0 errores de consola, 0 excepciones JS, 0 peticiones externas**. Capturas en `resultados/ui_e2e_*.png`.

### 8.3 Benchmark real (`resultados/benchmark.csv`)

Equipo: AMD Ryzen 7 7435HS (8 núcleos físicos / 16 lógicos), 11.7 GB RAM, SSD, Windows 11, OpenJDK 17.0.16. Datos: 5 archivos × 64 MB (inicialmente 320 MB, 2 719 062 registros; tras purgar plomo y compactar: 289 MB, 2 457 788 registros antes del benchmark; los índices ocupan 188 MB). Mejor de 3 repeticiones:

| Hilos | INDEX ms | Speedup INDEX | Eficiencia | PACK ms | Speedup PACK | Eficiencia |
|---|---|---|---|---|---|---|
| 1 | 1 408 | 1.00 | 100 % | 440 | 1.00 | 100 % |
| 2 | 1 070 | 1.32 | 66 % | 336 | 1.31 | 65 % |
| 4 | 896 | **1.57** | 39 % | 376 | 1.17 | 29 % |
| 8 | 1 004 | 1.40 | 18 % | 357 | **1.23** | 15 % |

**Análisis:** `INDEX` mejora hasta 1.57× con 4 hilos (núcleos físicos); a 8 hilos el hyper-threading y el único SSD compiten por ancho de banda y aparece la fracción serial de E/S (fase 2 y escritura de runs/índices). `PACK` es casi puro copiado de bytes y se acerca al límite de Amdahl de E/S (1.23× con 8 hilos). Los resultados son coherentes con el E2E (1.45× con 5×16 MB) y con la prueba de la línea base v1. Un benchmark ejecutado con el antivirus/servicio del sistema activo mostró un outlier puntual (4 hilos: 3 082 ms); se repitió con 3 repeticiones y el artefacto final contiene la corrida limpia. Los tiempos reales dependen del disco y la carga del equipo.

### 8.4 Prueba de recuperación manual y API

- `pack --fallo mid` seguido de `recuperar` en un repositorio de prueba: journal completado por roll-forward y 5 índices reconstruidos; `verificar` → `CORRECTO`.
- API HTTP verificada en puerto 8099: `/health`, `/`, `/css/estilos.css`, `/api/estado`, `/api/archivos`, `/api/indices`, `/api/consultas?campo=parametro&clave=2`, `/api/estaciones` (12), `/api/config`, `/api/monitoreo`, `/api/historial`, más el flujo completo de operaciones asíncronas.

## 9. Cumplimiento de las indicaciones del profesor

| Indicación | Cómo se cumple |
|---|---|
| Caso real, datos con sentido | Calidad de agua del río Rímac: estaciones, parámetros, mediciones, alertas; generador con gradiente por cuenca, estacionalidad y episodios; procedencia híbrida documentada |
| Datos a gran escala en disco | Repositorio probado con 2.7 M registros / 320 MB y E2E de 683 k registros; E/S por bloques y ordenamiento externo acotado; tamaño parametrizable |
| Varios archivos F1…Fn | 5 archivos en escenarios finales; cantidad configurable |
| No usar TXT simple | Archivos binarios `AQDF` con cabecera, registros delimitados por longitud y campos variables UTF-8 |
| Acceso directo (RAF) | Toda la E/S con `RandomAccessFile` + `seek()`; lectura aleatoria por `(archivo, offset)` |
| Registros y campos de longitud variable | 3 tipos de registro con estructuras distintas y cadenas con prefijo de longitud |
| Repositorio de metadata | `metadata.cat` atómico, reconstruible y validado contra cabeceras físicas |
| Índice = referencias ordenadas por campo | 5 índices `(clave, ubicación)` particionados por rango, sin copiar datos |
| Acceso logarítmico | Búsqueda binaria en disco O(log n); se reportan lecturas de índice por consulta |
| INDEX desde cero | Merge sort, montículo k-vías, particionado por cuantiles y búsqueda binaria propios |
| PACK elimina físicamente lo marcado | `Compactador` copia solo activos, valida, journal y commit atómico |
| Índices correctos tras PACK | Generación + roll-forward + reindexación paralela + `Verificador` (catálogo ↔ datos ↔ 5 índices) |
| Paralelismo evidenciado en reindexación | Hilos con nombre, segmentación, benchmark con speedup y E2E serial vs paralelo con huella idéntica |
| Cola sincronizada (esquema de clase) | `ColaSincronizada` usada por el pool y por `ServidorConsultas`; respuestas fuera de orden verificadas |
| Interfaz y observabilidad | Web Ambiental/Sostenible con 9 módulos, estados reales, progreso, logs, historial y artefactos |
| Desde cero, sin librerías | Solo JDK 17; sin dependencias externas; frontend sin CDN |

## 10. Límites, decisiones y trabajo pendiente

- **Cloud (Fase 8):** no se ejecutó despliegue remoto. No hay credenciales de nube ni topología confirmada por el profesor (Opción A: un servidor virtual con hilos locales; Opción B: varios nodos). Se preparó la Opción A (`Dockerfile`, `deploy/docker-compose.yml`, `deploy/aquadata.service`, `docs/DESPLIEGUE.md`); el daemon de Docker local no estaba activo para validar la imagen. No se afirma que la ejecución local equivalga a cloud.
- **Volumen 20 GB:** el profesor lo mencionó como ejemplo, no como mínimo formal. No se probó 20 GB en este equipo; la arquitectura es acotada en memoria y escala con el disco (5 índices implican ~80 B por registro activo más los runs temporales). Se documenta el límite real medido.
- **Autenticación:** no implementada; se recomienda red privada/VPN o proxy con TLS y autenticación si se expone fuera de un entorno académico.
- **Topología multi-nodo:** no implementada para no añadir complejidad distribuida sin confirmación (coherente con `SPECS.md` §9 y §11).
- **Precisión de datos:** catálogo de estaciones y umbrales son referenciales; si se dispone de microdatos oficiales de ANA, deben importarse con el mismo esquema v2 y registrarse como fuente separada.

## 11. Conclusiones

1. Se conservó el motor LSDFMS existente (RAF, ordenamiento externo, búsqueda binaria, pool explícito, cola sincronizada, verificación y benchmark) y se migró la capa de dominio al caso AquaData con formato binario v2 y 5 índices, sin librerías externas.
2. `INDEX()` escala de forma medible en la parte de cómputo (1.45×–1.57× con 4–8 hilos según escenario) con resultados lógicamente idénticos a la versión serial; el límite es la E/S de un único disco.
3. `PACK()` es consistente y recuperable: el journal, la validación de temporales, el roll-forward y la reindexación preservan todos los registros activos y eliminan físicamente los marcados, incluso ante fallos simulados a mitad del commit.
4. La aplicación final integra interfaz web, API, consola, historial y artefactos E2E reproducibles; el flujo completo fue verificado por pruebas reales (motor, interfaz, API y recuperación). Queda pendiente únicamente el despliegue remoto en la topología que confirme el profesor.
