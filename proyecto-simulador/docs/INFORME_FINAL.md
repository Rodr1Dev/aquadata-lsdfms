# AquaData LSDFMS — Informe del trabajo de aplicación

**Curso:** Programación Concurrente y Paralela
**Tema:** Indexación y compactación de datos a gran escala
**Caso de aplicación:** bitácora de monitoreo de calidad del agua del río Rímac
**Integrantes:** Tejeda Sebastian, Arroyo Luis, Dulanto Gianpierre, Morales Luis, Bizarro Luis

## 1. Problema

El enunciado define un LSDFMS como una sucesión de archivos F1, F2, …, FN de acceso directo, con registros y campos de longitud variable, administrados mediante un repositorio de metadatos y con estructuras de índices que permiten llegar a cualquier registro en tiempo logarítmico. Se pide estudiar, diseñar e implementar una solución paralela para dos operaciones: INDEX() y PACK().

En una primera versión usamos como caso la bitácora de un centro de cómputo de tiempo compartido. Resultó confusa: los datos hablaban de "procesos" (por ejemplo, 24 085 procesos en un archivo) y en la revisión se entendía que eran hilos o procesos del propio programa. Cambiamos el caso por uno donde los datos no se confunden con la ejecución: el monitoreo de calidad del agua del río Rímac, que además es uno de los ejemplos que el profesor mencionó en clase (sensores en el cauce, SEDAPAL).

## 2. El caso del río Rímac

Doce puntos de muestreo recorren el valle, desde Chicla (3 750 msnm) hasta la desembocadura en el Callao, agrupados en Cuenca Alta, Media y Baja. En cada ronda de 15 minutos las sondas en línea miden pH, turbidez, oxígeno disuelto, conductividad y temperatura; cada dos horas llegan los resultados de laboratorio de DBO5, plomo, cadmio, arsénico, coliformes termotolerantes y nitratos. Cuando un valor supera el umbral de alerta se escribe un registro de alerta con la acción sugerida (avisar a OEFA, ajustar el coagulante en La Atarjea, revisar colectores).

Hay tres tipos de registro con estructuras y longitudes distintas (medición, ficha de estación, alerta), y dentro de cada uno hay campos numéricos de tamaño fijo y cadenas de longitud variable (unidad, método, observación, nombre, mensaje). Eso cubre lo que el enunciado llama longitud de registro variable y longitud de campo variable.

Los valores son sintéticos pero no aleatorios sueltos: siguen el gradiente aguas abajo (más turbidez, sales, materia orgánica y coliformes; menos oxígeno), la temporada de lluvias de diciembre a abril, el ciclo diario de temperatura y episodios de relaves en la cuenca alta, huaicos y descargas urbanas. Los umbrales se inspiran en los ECA para agua (D.S. 004-2017-MINAM) de forma simplificada. No presentamos estos datos como oficiales.

## 3. Indicaciones del profesor y cómo se atienden

| Indicación | Implementación |
|---|---|
| Caso real, datos con sentido, no un TXT | Bitácora del Rímac en archivos binarios con cabecera y esquema |
| Varios componentes F1..Fn en disco | `F001.dat … Fnnn.dat`; probado con 1 GB (8 × 128 MB); el generador admite hasta 999 archivos |
| Acceso directo (RAF) | `RandomAccessFile` con `seek`; ranura i en `80 + (i-1)·W` |
| "Tiene que haber desperdicio de memoria; se trabaja con el máximo de los registros" | Ranuras de ancho fijo W = 248 bytes, el máximo del esquema; el relleno (~50 %) se mide y se muestra |
| Metadata | `metadata.cat` (esquema, archivos, relleno, índice), escritura atómica, reconstrucción |
| "1 solo índice", "cada índice un hilo" | Un archivo `indice.idx` con una columna por campo; en la fase 2 de INDEX cada columna la escribe su propio hilo |
| "Particiona la data", "paralelismo funcional y a nivel de datos" | Fase 1 de INDEX reparte tramos de ranuras entre hilos (datos); fase 2 asigna un hilo por índice (funcional) |
| PACK elimina físicamente lo marcado | Purga lógica + PACK paralelo con journal y recuperación |
| Evidenciar paralelismo | Logs con el nombre de cada hilo, monitoreo de hilos en la interfaz, benchmark 1..16 hilos |
| Programar desde cero | Ordenamiento, mezcla de k vías, montículo, búsqueda binaria, cola sincronizada y JSON propios; sin librerías externas |
| "Los procesos deben estar en la nube / servidor remoto" | Servicio web empaquetado (Docker y systemd) para una VM cloud; ver sección 9 |

## 4. Almacenamiento: ranuras de ancho fijo con registros variables

Cada archivo tiene una cabecera de 80 bytes (número de archivo, generación, ancho de ranura, ranuras ocupadas, eliminados, bytes útiles, fin de datos, rango de id) seguida de ranuras de 248 bytes. Un registro ocupa los primeros `longitud` bytes de su ranura; el resto es relleno.

Partimos de un formato empaquetado (registro tras registro, sin huecos). Lo cambiamos por las ranuras por tres razones. Primero, es lo que pidió el profesor y lo que hacen `Create_RAF` y `Demo_RAF2`. Segundo, con ranuras fijas la posición de cualquier registro se calcula, y eso permite partir un mismo archivo entre varios hilos: el tramo de ranuras [a, b) empieza en `80 + a·W` y se lee sin tocar lo anterior. Con el formato empaquetado solo se podía repartir por archivo completo, y con pocos archivos sobraban hilos. Tercero, una referencia que no cae en el inicio de una ranura se detecta de inmediato.

El precio es el relleno: en un repositorio de 1 059 MB, 537 MB son relleno (50,7 %). La interfaz lo muestra junto al espacio ocupado por registros eliminados, que es lo que PACK recupera.

## 5. INDEX(): diseño paralelo

El índice no copia datos: cada entrada mide 16 bytes (clave y ubicación = número de archivo << 48 | offset). Todas las columnas tienen N entradas (N = registros activos), así que la columna k empieza en `32 + k·N·16` y la búsqueda binaria salta con `seek` a la entrada que necesita. Una consulta sobre 4,4 millones de entradas hace unas 22 lecturas para ubicar la clave.

La construcción es un ordenamiento externo en dos fases:

**Fase 1 — paralelismo de datos.** Las ranuras de todos los archivos se parten en tramos de 262 144. Los tramos se ponen en una `ColaSincronizada` y los hilos `index-1 … index-N` los van tomando. Cada hilo lee su tramo con un buffer propio de 1 MB, extrae las cinco claves de cada registro activo, ordena cada campo con un merge sort propio y escribe cinco runs. No hay datos compartidos durante el trabajo: cada tarea escribe en sus propios archivos y en su propia casilla de un arreglo; el único contador compartido (registros activos) se actualiza dentro de un bloque `synchronized`.

**Fase 2 — paralelismo funcional.** Se lanzan cinco hilos con nombre: `indice-id`, `indice-estacion`, `indice-parametro`, `indice-fecha` e `indice-cuenca`. Cada uno fusiona los runs de su campo con un montículo propio (mezcla de k vías) y escribe su columna en el mismo archivo `indice.idx.tmp`. Como el tamaño de cada columna se conoce al terminar la fase 1, las regiones están calculadas de antemano y no se solapan; cada hilo abre su propio `RandomAccessFile`, de modo que no hace falta sincronizar escrituras.

**Coordinación y errores.** `PoolHilos` crea los hilos a mano (sin `ExecutorService`). Si una tarea falla, se vacía la cola, se espera a los demás hilos y la excepción sube al coordinador; el índice anterior no se toca porque el nuevo se escribe en un temporal y solo al final, tras comprobar que cada columna tiene N entradas, se reemplaza de forma atómica.

**Referencia serial.** Con un hilo todo se ejecuta en secuencia. Como las columnas quedan ordenadas por (clave, ubicación), el archivo serial y el paralelo son idénticos byte a byte; el benchmark y la E2E lo comprueban con SHA-256.

## 6. Eliminación lógica, PACK() y recuperación

La purga recorre los archivos en paralelo (un hilo por archivo) y cambia el byte de marca de los registros que cumplen el criterio: estación dada de baja, parámetro invalidado, nivel o antigüedad. Las fichas de estación nunca se purgan. Cada hilo actualiza solo la cabecera de su archivo.

PACK sigue un protocolo en cuatro pasos:

1. Fase A en paralelo: cada hilo copia a `Fk.dat.tmp` solo las ranuras activas, escribe la cabecera con la generación siguiente, hace `fsync` y valida el temporal (tamaño, generación y que lo leído coincida con lo declarado).
2. Se escribe `pack.journal` con cada archivo y la generación esperada. Es el punto de confirmación.
3. Cada temporal reemplaza a su original con un `move` atómico.
4. Se borra el índice (las posiciones cambiaron), se actualiza la metadata y se borra el journal. Luego se reindexa en paralelo.

Si el proceso muere antes del journal, los originales siguen intactos y la recuperación borra los temporales. Si muere después, la recuperación termina los reemplazos con los temporales ya validados. Mientras exista un journal no se acepta otro PACK. La E2E lo prueba lanzando `pack --fallo pre` y `pack --fallo mid` en una JVM hija que se corta con `Runtime.halt`, y comprueba que la huella SHA-256 del contenido activo es la misma antes y después.

## 7. Consultas concurrentes

El servidor de consultas reproduce el esquema de cola sincronizada visto en clase: varios clientes envían solicitudes (ficha por id o "qué se midió en esta ronda" por fecha) a una `ColaSincronizada`; los hilos servidores las resuelven contra el índice y dejan la respuesta en el buzón del cliente, sin respetar el orden de llegada. Cada respuesta se verifica leyendo el registro directamente del disco. En la E2E, 8 clientes × 120 consultas: 960 respuestas, 0 errores, 742 fuera de orden, latencia media del servidor 317 µs.

La interfaz web usa el pool de hilos del servidor HTTP del JDK para atender varias solicitudes a la vez (paralelismo implícito) y ejecuta las operaciones del LSDFMS en un hilo propio que usa `PoolHilos` (paralelismo explícito). Un candado de lectura/escritura impide que una consulta lea un archivo que PACK está reemplazando.

## 8. Resultados

Benchmark sobre 1 059 MB (8 archivos, 4 478 931 registros), Windows 11, Ryzen 7 7435HS (8 núcleos físicos, 16 lógicos), SSD, mejor de 3 corridas (`resultados/benchmark.csv`):

| Hilos | INDEX | Fase 1 | Fase 2 | Speedup INDEX | PACK (fase A) | Speedup PACK | Índice = serial |
|---|---|---|---|---|---|---|---|
| 1 | 2 137 ms | 1 352 ms | 784 ms | 1,00 | 1 637 ms | 1,00 | sí |
| 2 | 1 265 ms | 860 ms | 405 ms | 1,69 | 1 097 ms | 1,49 | sí |
| 4 | 938 ms | 496 ms | 442 ms | 2,28 | 711 ms | 2,30 | sí |
| 8 | 832 ms | 370 ms | 462 ms | 2,57 | 553 ms | 2,96 | sí |
| 16 | 924 ms | 379 ms | 545 ms | 2,31 | 943 ms | 1,74 | sí |

Lectura de los números:

- La fase 1 escala 3,7× con 8 hilos: es trabajo de CPU (extraer claves y ordenar) sobre tramos independientes. Con 16 ya no mejora, porque solo hay 24 tramos y la máquina tiene 8 núcleos físicos.
- La fase 2 pasa de 784 ms a unos 400-450 ms y no mejora más: son cinco hilos como máximo (uno por índice) y su trabajo es sobre todo escribir y sincronizar 340 MB de índice, así que manda el ancho de banda del disco. Con 16 hilos empeora porque compite con más actividad de E/S y de recolección de memoria.
- PACK es casi pura E/S (leer 1 GB y escribir otro tanto) con un hilo por archivo: llega a 2,96× con 8 hilos, uno por archivo. Con 16 hilos no hay más archivos que repartir y la corrida salió peor (943 ms), un resultado que varía entre ejecuciones porque depende del estado del SSD.
- Por la ley de Amdahl, con una parte que no escala (escrituras al disco, fusión limitada a cinco hilos) el speedup total de INDEX queda en 2,6×; la eficiencia cae del 84 % con 2 hilos al 32 % con 8.

## 9. Despliegue en la nube

El profesor indicó que los procesos deben correr en un servidor remoto y que se puede asumir un solo servidor. Adoptamos un servidor virtual: la misma JVM atiende la API y ejecuta INDEX y PACK con todos sus hilos en la VM. No lo presentamos como clúster: los hilos comparten la memoria y el disco de una máquina.

Primero se analizó la VM que ya tenía el equipo en DigitalOcean: 1 vCPU y 2 GB de RAM, y además atiende un sistema en producción con PostgreSQL. No servía para mostrar paralelismo y desplegar ahí arriesgaba ese sistema, así que se creó una VM dedicada en **Azure for Students**:

| Dato | Valor |
|---|---|
| VM | `aquadata-vm`, región westus2, `Standard_B4s_v2` |
| CPU | Intel Xeon Platinum 8370C, 4 vCPU = 2 núcleos físicos con hyperthreading |
| Memoria / disco | 16 GB / Premium SSD 30 GB (ráfagas por créditos) |
| Sistema | Ubuntu 24.04, OpenJDK 17.0.21, servicio systemd `aquadata` |
| Acceso | `http://4.155.211.134:8080`, operaciones protegidas con token |

La suscripción de estudiante solo permite cinco regiones (westus, westus2, westus3, northcentralus, brazilsouth) y tiene una cuota de 6 vCPU por región. La VM se creó con la CLI de Azure desde Cloud Shell y la aplicación se instaló con `deploy/desplegar.sh instalar`.

Ejecutado en la VM con `deploy/desplegar.sh evidencia` (artefactos en `resultados/cloud/` con sus SHA-256):

- generar 8 × 64 MB (2 236 710 registros, 529 MB) → INDEX (16 tramos, 5 hilos de índice) → purga de la estación RJ-03 (181 564 registros) → PACK con reindexación → verificación correcta (21 525 referencias) → benchmark 1, 2 y 4 hilos;
- la E2E completa en la VM (5 × 64 MB, 4 hilos): **PASS**, incluidos los cortes de PACK en una JVM hija;
- al terminar, el script regenera el repositorio completo (8 × 64 MB) y lo indexa, para que la interfaz no quede mostrando la estación purgada;
- la interfaz servida desde Azure (capturas `06_cloud_inicio_azure.jpg` y `07_cloud_configuracion_azure.jpg`).

El benchmark que se lanza desde la interfaz o la API en la VM trabaja sobre una copia del repositorio en memoria (`AQUADATA_BENCH_DIR=/dev/shm/aquadata-bench`, tmpfs). Así mide el paralelismo de CPU sin que el disco lo tape, y el repositorio principal queda intacto y disponible para consultas mientras corre. Resultado (`resultados/cloud/benchmark_cloud.csv`, 8 × 64 MB, mejor de 3):

| Hilos | INDEX | Fase 1 | Fase 2 | Speedup | PACK | Speedup | Índice = serial |
|---|---|---|---|---|---|---|---|
| 1 | 838 ms | 597 ms | 241 ms | 1,00 | 357 ms | 1,00 | sí |
| 2 | 421 ms | 303 ms | 117 ms | 1,99 | 201 ms | 1,78 | sí |
| 4 | 400 ms | 284 ms | 115 ms | 2,10 | 175 ms | 2,04 | sí |

Con 2 hilos el speedup es casi ideal (99 % de eficiencia en INDEX). Pasar a 4 hilos apenas mejora porque la VM tiene solo 2 núcleos físicos: los otros 2 vCPU son hyperthreads que comparten unidades de ejecución. La interfaz muestra esta distinción ("4 hilos de CPU · 2 núcleos"), leída de `/proc/cpuinfo`.

Como contraste, el mismo benchmark con los datos en el disco administrado de la VM (`resultados/cloud/benchmark_cloud_disco.csv`): la fase 1 de INDEX sigue escalando (644 → 493 → 470 ms), pero INDEX completo se queda en unos 2 s con cualquier número de hilos, porque la fase 2 termina sincronizando 157 MB de índice a un disco que escribe a unos 140 MB/s (medido con `dd ... conv=fdatasync`). PACK dio 16,8 s, 17,0 s y 3,2 s: el disco Premium P4 trabaja por créditos de ráfaga y su rendimiento cambia de una corrida a otra, así que esos tiempos miden el disco y no el algoritmo. Es la misma conclusión que en local: la parte limitada por E/S no escala con más hilos.

## 10. Verificación

| Prueba | Resultado | Artefacto |
|---|---|---|
| E2E del motor (5 × 16 MB, 30 comprobaciones) | PASS | `resultados/e2e_aquadata.txt` |
| E2E de la API web (33 comprobaciones) | PASS | `resultados/e2e_web.txt` |
| E2E dentro del contenedor Linux | PASS | `resultados/contenedor/e2e_aquadata_contenedor.txt` |
| E2E en la VM de Azure (5 × 64 MB, 4 hilos) | PASS | `resultados/cloud/e2e_aquadata_cloud.txt` |
| INDEX, purga, PACK y verificación por la API en Azure | completados | `resultados/cloud/evidencia_cloud.txt` |
| Benchmark en Azure (copia en tmpfs y disco) | índice idéntico al serial | `resultados/cloud/benchmark_cloud.csv`, `benchmark_cloud_disco.csv` |
| Benchmark 1..16 hilos con equivalencia SHA-256 | índice idéntico en todas las configuraciones | `resultados/benchmark.csv` |
| Demo completa (8 × 64 MB) | completada | `resultados/demo_salida.txt` |

## 11. Limitaciones

- Los datos son sintéticos calibrados; un importador de microdatos oficiales tendría que convertirlos al formato de ranuras.
- El volumen probado es 1 GB; el diseño trabaja por bloques y no carga el repositorio en memoria, pero 20 GB no se ejecutó en esta máquina.
- El relleno de ranuras duplica el espacio aproximado respecto de un formato empaquetado.
- La fase 2 de INDEX no puede usar más de cinco hilos (uno por índice) y queda limitada por la escritura en disco.
- La CLI y el servidor web no deben operar a la vez sobre la misma carpeta: el candado de lectura/escritura vive dentro de la JVM del servidor.
- Topología de un solo servidor; la distribución en varios nodos no se implementó.
- La VM de Azure consume créditos mientras está encendida: hay que apagarla (`az vm deallocate`) o borrar el grupo de recursos `aquadata` después de la presentación.
