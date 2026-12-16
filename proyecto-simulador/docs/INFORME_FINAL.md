# Informe de avance (50 %)

## Indexación y compactación paralela de un LSDFMS

**Caso de aplicación:** bitácora de contabilidad de procesos de un centro de cómputo de tiempo compartido
**Curso:** Programación Concurrente y Paralela · **Modalidad:** grupal
**Integrantes:** Tejeda Sebastian · Arroyo Luis · Dulanto Gianpierre · Morales Luis · Bizarro Luis

---

## 1. Problema

Estudiar, analizar, diseñar e implementar una solución de computación paralela
que optimice el rendimiento de un *Large Scale Data File Management System*
(LSDFMS) mediante dos operaciones:

- **INDEX()** — indexación del LSDFMS.
- **PACK()** — compactación del LSDFMS.

El LSDFMS es una sucesión de archivos F1, F2, … FN en modo de acceso directo,
con registros y campos de longitud variable, gestionados con un repositorio de
metadata, y debe estar asociado a un caso real.

## 2. Caso real: contabilidad de procesos de un sistema Time Sharing

En el trabajo anterior construimos un **Simulador de Time Sharing**: un
procesador que atiende muchos procesos repartiendo el tiempo en turnos. Un
centro de cómputo real que trabaja así (por ejemplo, los servidores de
laboratorio de una facultad) necesita guardar **qué pasó con cada proceso**:
quién lo lanzó, cuánta CPU y memoria usó, cuántos turnos recibió y cómo
terminó. Esa bitácora sirve para facturar el uso por usuario, auditar
cancelaciones y diagnosticar el planificador. Los sistemas operativos reales
lo llaman *process accounting*.

Esta bitácora crece sin parar (un servidor genera millones de registros por
día), y por eso es un problema de datos a gran escala:

| Necesidad del centro de cómputo | Operación del LSDFMS |
|---|---|
| "Muéstrame todo el historial del proceso X" | Búsqueda por índice `pid` |
| "¿Qué es el registro N del reporte?" | Búsqueda por índice `id` |
| "Los procesos cancelados no se facturan: quítalos" | Eliminación lógica masiva |
| "El disco se llena con registros ya descartados" | **PACK()** |
| "Tras compactar, las consultas deben seguir funcionando" | **INDEX()** (reindexación) |

**Los datos no son aleatorios.** El generador ejecuta la misma lógica del
simulador (cola de listos, cuota por prioridad, estados READY / WAIT / CANCEL /
FINISH) y escribe lo que va ocurriendo. Cada proceso deja una historia
coherente:

```text
EVENTO  ADMITIDO   "Admitido en memoria: 256 KB, particion 47, usuario eflores"
TURNO   #1  duracion=120ms  restante=80ms  -> READY
TURNO   #2  duracion=80ms   restante=0ms   -> FINISH
EVENTO  FINISH     "Finalizado con codigo de salida 0 tras 2 turnos"
PROCESO usuario=eflores nombre=matlab estado=FINISH cpu=200ms turnos=2
        comando="matlab -batch simulacion_cauce_rimac_424"
```

Cada archivo **Fk es la bitácora del servidor k** del centro de cómputo. Como
permitió el profesor, todos los archivos residen en una sola máquina.

## 3. Diseño del LSDFMS

```text
datos/
├─ metadata.cat            Repositorio de metadata
├─ F001.dat … F008.dat     Datos (un archivo por servidor)
├─ indice_id_p01..pNN.idx  Índice primario por id, particionado
└─ indice_pid_p01..pNN.idx Índice secundario por pid, particionado
```

Todos son **archivos binarios** leídos y escritos con `RandomAccessFile`.

### 3.1 Archivo de datos

`[cabecera 64 bytes][registro][registro]…`

La cabecera guarda: número de archivo, generación (aumenta con cada PACK),
total de registros, registros y bytes eliminados lógicamente, fin de datos e
id mínimo y máximo.

### 3.2 Registro de longitud variable

| Offset | Tipo | Campo | Significado |
|---|---|---|---|
| 0 | int32 | longitud | Tamaño total del registro: **así se delimita** |
| 4 | byte | tipo | 1 = PROCESO, 2 = TURNO, 3 = EVENTO |
| 5 | byte | marca | 0 = activo, 1 = eliminado lógicamente |
| 6 | int64 | id | Clave única del registro |
| 14 | int64 | pid | Proceso al que pertenece |
| 22 | int64 | timestamp | Instante del hecho (ms) |
| 30 | … | carga útil | Depende del tipo |

| Tipo | Campos de la carga útil | Tamaño |
|---|---|---|
| **PROCESO** | memoriaKb, prioridad, cuotaMs, tiempoTotalMs, cpuMs, turnos, estadoFinal, **usuario**, **nombre**, **comando** | variable (≈ 90–130 bytes) |
| **TURNO** | numTurno, duracionMs, restanteMs, estadoPosterior | 43 bytes |
| **EVENTO** | tipoEvento, **mensaje** | variable (≈ 70–110 bytes) |

- **Longitud de registro variable:** tres tipos de registro con estructuras
  distintas conviven en el mismo archivo.
- **Longitud de campo variable:** los campos en negrita son cadenas
  codificadas como 2 bytes de longitud + bytes UTF-8.

### 3.3 Repositorio de metadata (`metadata.cat`)

Archivo binario que describe el sistema: el **esquema** (cada campo de cada
tipo de registro con su tipo de dato y descripción), la **lista de archivos**
F1…Fn con sus estadísticas, y los **índices** existentes. Todas las operaciones
lo consultan para saber qué archivos forman el LSDFMS. Se ve con el comando `meta --esquema`.

### 3.4 Índices

Un índice **no copia datos**: cada entrada mide 16 bytes y contiene

```text
[ clave : 8 bytes ][ ubicación : 8 bytes ]     ubicación = nº de archivo (2 bytes) + offset (6 bytes)
```

Las entradas están **ordenadas por clave**. Como todas miden lo mismo, la
entrada *i* está en la posición `32 + 16·i`, así que se puede hacer **búsqueda
binaria directamente sobre el disco** con `seek()`: O(log n) lecturas sin
cargar el índice en memoria. Con 21 millones de registros se llega a cualquier
registro con 22–23 lecturas (log₂ n = 24.3); con 153 millones, con 25.

- **Índice por `id`** (primario, clave única): devuelve un registro.
- **Índice por `pid`** (secundario, clave repetida): devuelve el historial completo de un proceso.

Cada índice está dividido en particiones por rango de clave (una por hilo
constructor); la consulta elige la partición y hace la búsqueda binaria dentro.

## 4. INDEX(): indexación paralela

Con datos a gran escala los pares (clave, ubicación) no caben en memoria, por
lo que INDEX es un **ordenamiento externo** en dos fases, ambas paralelas:

```text
 F001.dat ─▶ hilo 1 ─▶ runs ordenados ┐                  ┌▶ hilo 1 ─▶ partición 1 (claves más bajas)
 F002.dat ─▶ hilo 2 ─▶ runs ordenados ┼─ cortes de clave ┼▶ hilo 2 ─▶ partición 2
   …                                  │                  │    …
 F008.dat ─▶ hilo 8 ─▶ runs ordenados ┘                  └▶ hilo 8 ─▶ partición 8 (claves más altas)
        FASE 1: recorrer y ordenar                  FASE 2: fusionar por rangos
```

**Fase 1 — una tarea por archivo.** El hilo recorre su archivo; por cada
registro activo guarda (id, ubicación) y (pid, ubicación). Cada 524 288
entradas las ordena con un *merge sort* propio y las vuelca a disco como un
*run* ordenado. Los registros marcados como eliminados se saltan.

**Fase 2 — una tarea por partición.** Se toma una muestra de claves de los
runs y se calculan P−1 claves de corte. Como los runs están ordenados y tienen
entradas de tamaño fijo, una búsqueda binaria con `seek()` indica dónde empieza
cada rango dentro de cada run. Cada hilo fusiona un rango con una **mezcla de k
vías** (montículo mínimo propio) y escribe su partición del índice. Los rangos
son disjuntos: ningún hilo necesita coordinarse con otro.

## 5. PACK(): compactación paralela

1. **Eliminación lógica** (antes de PACK): solo cambia el byte `marca` del
   registro de 0 a 1 mediante acceso directo. El registro sigue en disco. Puede
   ser puntual (por `id` o `pid`, usando el índice) o masiva y paralela
   (`purgar --estado CANCEL`: elimina los procesos cancelados con todos sus turnos y eventos).
2. **PACK** — una tarea por archivo: el hilo copia a un archivo nuevo solo los
   registros activos (**eliminación física**), escribe la nueva cabecera con
   `generación + 1` y reemplaza el original.
3. **Reindexación:** los registros cambiaron de offset, así que los índices
   anteriores se borran y se ejecuta INDEX() en paralelo.

**Consistencia de los índices.** Cada índice guarda la generación de los datos
con la que fue construido. Si no coincide con la actual, la consulta se
rechaza con "índice obsoleto" en lugar de devolver un registro equivocado. El
comando `verificar` recorre los datos en paralelo y comprueba que el índice
tenga exactamente una entrada por registro activo y que una muestra de
referencias apunte al archivo y offset correctos.

## 6. Paralelismo

**Explícito**: nosotros creamos y coordinamos los hilos; no se usa
`ExecutorService`, `parallelStream` ni ninguna librería.

| Elemento | Dónde | Qué hace |
|---|---|---|
| Cola sincronizada | `ColaSincronizada.java` | Lista enlazada FIFO protegida con `synchronized`; `wait()` si está vacía, `notifyAll()` al insertar |
| Hilos trabajadores | `PoolHilos.java` | Crea N objetos `Thread`; cada uno toma tareas de la cola hasta que se cierra; `join()` para esperar |
| Secciones críticas | `Indexador`, `Compactador`, `Eliminador` | Solo al sumar resultados compartidos (`synchronized`) |
| Sin bloqueo en los datos | diseño | Cada hilo es dueño de su archivo o de su rango de claves: no hay dos hilos escribiendo lo mismo |

Operaciones que corren en paralelo: generación, INDEX fase 1, INDEX fase 2,
purga (dos pasadas), PACK y verificación. La evidencia es visible en la
salida: cada línea lleva el nombre del hilo que hizo el trabajo.

```text
  [index-3] INDEX fase 1  F003.dat: 2,385,408 registros activos -> 5 runs
  [fusion-5] INDEX fase 2  indice por id  particion 5/8: fusion de 40 runs -> 2,391,459 entradas
  [pack-2] PACK F002.dat: 2,664,963 -> 2,391,168 registros, 128.1 MB -> 114.4 MB
```

### 6.1 Servidor de consultas concurrentes (cola sincronizada)

El esquema que mostró el profesor en clase está implementado en
`ServidorConsultas.java`:

```text
  cliente 1 ─┐                           ┌─ hilo servidor 1 ─┐
  cliente 2 ─┤── ColaSincronizada ◀──────┤─ hilo servidor 2 ─┤── buscar en índice
    …        │   (solicitudes)           │        …          │   (acceso directo)
  cliente N ─┘                           └─ hilo servidor N ─┘
        ▲                                                        │
        └──────────── buzón del cliente ◀── Respuesta ───────────┘
```

- Varios clientes envían solicitudes por `id` o por `pid` a la cola propia
  (`synchronized`, `wait`, `notifyAll`); los servidores las toman en orden de
  llegada y cada uno tiene su propio `Indice` (lecturas concurrentes sin
  bloqueo entre hilos).
- Cada cliente tiene su **buzón**: las respuestas pueden llegar en un orden
  distinto al de envío, tal como explicó el profesor.
- La corrida de demostración usa 8 clientes × 120 consultas (960 en total),
  con ids/pids existentes y claves que no existen. Cada respuesta se verifica
  de forma **independiente del índice**: se lee el registro apuntado
  directamente del archivo y se comprueba que su clave coincida y que siga
  activo.

## 7. Resultados

Equipo de prueba: Intel Core i5-10300H (4 núcleos físicos, 8 lógicos), 16 GB
de RAM, SSD NVMe, Windows 11, JDK 23.

**Corrida funcional** (`resultados/demo_salida.txt`) — 8 archivos, 1 024.8 MB, 21 327 304 registros, 8 hilos:

| Operación | Resultado | Tiempo |
|---|---|---|
| Generar | 21.3 millones de registros | 1.4 s |
| INDEX() | 2 índices de 21.3 millones de entradas | 3.6 s |
| Buscar por id | 22 lecturas del índice | ≈ 1 ms |
| Purgar CANCEL | 78 859 procesos, 2 215 592 registros marcados | 1.4 s |
| PACK() | 111.3 MB recuperados (1 024.8 → 913.5 MB) | 2.9 s |
| Reindexar | 19.1 millones de entradas | 4.1 s |
| Verificar | 19 102 referencias, 0 errores | 3.4 s |

**Speedup** (`resultados/benchmark.csv`, mejor de 3 corridas):

| Hilos | INDEX | Speedup | Eficiencia | PACK | Speedup | Eficiencia |
|---|---|---|---|---|---|---|
| 1 | 6 358 ms | 1.00 | 100 % | 2 285 ms | 1.00 | 100 % |
| 2 | 4 606 ms | 1.38 | 69 % | 1 751 ms | 1.30 | 65 % |
| 4 | 3 133 ms | **2.03** | 51 % | 1 685 ms | **1.36** | 34 % |
| 8 | 3 955 ms | 1.61 | 20 % | 2 446 ms | 0.93 | 12 % |

**Prueba de escala:** 8 archivos de 1 GB (8 192.7 MB, 170 490 001 registros):
INDEX 57.6 s, purga 34.7 s, PACK 53.3 s (888 MB recuperados), reindexación
44.5 s, verificación correcta, búsqueda por id con 25 lecturas.

**Prueba E2E del servidor de consultas** (`resultados/servidor_e2e.txt`):
escenario de 5 archivos × 16 MB (1 676 269 registros), después de PACK, con
8 clientes × 120 consultas concurrentes (960 en total) y 16 hilos servidores:

| Comprobación | Resultado |
|---|---|
| Solicitudes enviadas / respuestas recibidas | 960 / 960 |
| Errores de verificación (registro leído del disco) | **0** |
| Respuestas fuera del orden de envío | 764 |
| Consultas por id en rango con acierto | 373 de 418 (89.2 %) |
| Referencias de historiales por pid comprobadas | 30 153 |
| Latencia del servidor | 360 µs promedio (máx. 9.3 ms) |
| Tiempo de ida y vuelta | 10.7 ms promedio |
| Verificación de índices | CORRECTO, 0 errores |
| Resultado final | **PASS** (código de salida 0) |

La prueba es repetible con `e2e.bat` o `java -cp out lsdfms.Main e2e`.

### Análisis

- **INDEX mejora hasta 2× con 4 hilos**, que es la cantidad de núcleos
  físicos. La fase 1 (recorrer y ordenar) es la que mejor escala: de 4.3 s a 1.5 s.
- **Con 8 hilos no mejora más.** Los 8 núcleos lógicos son 4 físicos con
  *hyper-threading*, y sobre todo todos los hilos comparten **un solo disco**:
  INDEX escribe unos 600 MB de runs y otros 600 MB de índice, y el disco los
  atiende a su propio ritmo.
- **PACK casi no escala** porque es casi solo entrada/salida: copiar bytes de
  un archivo a otro. El trabajo de CPU es mínimo, y la parte de disco se
  comporta como la fracción serial de la **ley de Amdahl**.
- **En disco duro mecánico el paralelismo empeora el tiempo.** Con los mismos
  datos en un HDD de 5 400 rpm, PACK pasó de 11 s con 1 hilo a 26 s con 8: el
  cabezal salta entre los archivos de cada hilo. Por eso se recomienda SSD.

Conclusión del avance: el paralelismo rinde en la parte de cómputo
(recorrer, decodificar, ordenar, fusionar) y está limitado por el dispositivo
en la parte de E/S. Es justamente la razón por la que los sistemas reales
reparten los archivos en varios discos o servidores.

## 8. Cumplimiento de las indicaciones

| Indicación | Cómo se cumple |
|---|---|
| Caso real, datos con sentido | Contabilidad de procesos; datos generados simulando el planificador |
| Datos a gran escala, en disco | Probado con 1 GB y 8 GB; tamaño configurable (20 GB: `demo.bat <dir> 10 2048`) |
| Varios archivos F1…Fn | Un archivo por servidor; cantidad configurable |
| No usar TXT | Archivos binarios con cabecera |
| Acceso directo (RAF) | Toda la E/S usa `RandomAccessFile` |
| Registros y campos de longitud variable | 3 tipos de registro; cadenas con prefijo de longitud |
| Repositorio de metadata | `metadata.cat`: esquema, archivos, índices |
| Índice = referencias a posiciones, ordenadas por campo | Entradas (clave, archivo + offset) ordenadas |
| Acceso en tiempo logarítmico | Búsqueda binaria en disco; se muestra el número de lecturas |
| PACK elimina físicamente lo marcado | `Compactador.java` |
| Índices correctos después de PACK | Generación + reindexación + `verificar` |
| Paralelismo evidenciado en la reindexación | Hilos con nombre en la salida, benchmark con speedup |
| Cola sincronizada (esquema de clase) | `ServidorConsultas.java`: clientes → cola → servidores → buzones; respuestas fuera de orden verificadas |
| Desde cero, sin librerías | Cola, pool de hilos, merge sort, montículo y búsqueda binaria propios |

## 9. Estado del avance y lo que falta

**Hecho (avance del 50 %):** formato de datos, metadata, generador del caso
real, INDEX y PACK paralelos, eliminación lógica, consultas por índice,
verificación, medición de rendimiento y **servidor de consultas concurrentes
con la cola sincronizada** (con prueba E2E automatizada y artefacto PASS/FAIL).

**Para la entrega final:**

1. Dividir cada archivo en segmentos para que el paralelismo no dependa de la cantidad de archivos.
2. PACK que actualice el índice mientras compacta, en lugar de reconstruirlo completo.
3. Repartir los archivos en varios discos para medir el efecto de la E/S.
4. Recuperación ante fallos a mitad de un PACK.
5. Prueba con 20 GB y gráficos de speedup.

## 10. Consultas para el profesor

1. ¿Qué volumen mínimo espera en la entrega final (20 GB)?
2. ¿Espera una estructura de índice en particular (por ejemplo, árbol B) o basta el índice ordenado con búsqueda binaria?
3. ¿El servidor de consultas concurrentes con la cola sincronizada (implementado en `ServidorConsultas.java`) coincide con el esquema que mostró en clase?
4. ¿Es aceptable Java con `Thread` y `synchronized` como paralelismo explícito?
