# AquaData LSDFMS — Indexación y compactación paralela de la bitácora del río Rímac

**Trabajo de aplicación · Programación Concurrente y Paralela**

Sistema de gestión de archivos de datos a gran escala (*Large Scale Data File Management System*) con las operaciones **INDEX()** y **PACK()** en paralelo, aplicado al monitoreo de calidad del agua del río Rímac.

Cada archivo `F001.dat … Fnnn.dat` es un lote de la bitácora de monitoreo: las fichas de 12 puntos de muestreo (de Chicla a la desembocadura), las mediciones de 11 parámetros (pH, turbidez, oxígeno disuelto, metales, coliformes…) tomadas cada 15 minutos y las alertas emitidas cuando un valor supera su umbral. Los datos son sintéticos calibrados (ver `docs/MODELO_DATOS.md`, sección 2); no son registros oficiales.

Java 17 sin librerías externas: `RandomAccessFile`, hilos creados a mano, cola sincronizada propia, merge sort y montículo propios, servidor HTTP del JDK.

## Requisitos

- JDK 17 o superior (`java -version`, `javac -version`). Verificado con OpenJDK 17.0.20 (Windows 11) y 17.0.21 (Linux en contenedor).
- Para el despliegue: Docker, o una VM Linux con acceso SSH (ver `docs/DESPLIEGUE_CLOUD.md`).

## Compilar y ejecutar

```bat
compilar.bat
java -cp out lsdfms.Main generar --archivos 8 --mb 64
java -cp out lsdfms.Main index
java -cp out lsdfms.Main servidor-web
```

Luego abrir `http://127.0.0.1:8080`. En Linux/macOS: `javac -encoding UTF-8 -d out src/lsdfms/*.java` y los mismos comandos `java`.

Accesos directos (Windows): `demo.bat` recorre todo el flujo, `menu.bat` abre el menú interactivo, `e2e.bat` ejecuta la prueba E2E.

### Línea de comandos

```bat
java -cp out lsdfms.Main generar   --archivos 8 --mb 64 [--semilla 2026]
java -cp out lsdfms.Main index     [--hilos 8]
java -cp out lsdfms.Main buscar    --id 10000000013
java -cp out lsdfms.Main buscar    --campo estacion --clave 110
java -cp out lsdfms.Main buscar    --campo fecha --desde 2025-01-02T08:00 --hasta 2025-01-02T08:59
java -cp out lsdfms.Main leer      --archivo 1 --pos 21
java -cp out lsdfms.Main purgar    --estacion 103          (o --parametro 7, --nivel 3, --antes 2025-01-05)
java -cp out lsdfms.Main eliminar  --id 10000000013
java -cp out lsdfms.Main pack      [--hilos 8] [--fallo pre|mid]
java -cp out lsdfms.Main recuperar
java -cp out lsdfms.Main verificar [--paso 2000]
java -cp out lsdfms.Main servidor  --clientes 8 --consultas 120
java -cp out lsdfms.Main benchmark --hilos 1,2,4,8,16
java -cp out lsdfms.Main e2e       [--archivos 5 --mb 16]
java -cp out lsdfms.Main e2e-web
java -cp out lsdfms.Main meta      --esquema
java -cp out lsdfms.Main servidor-web [--puerto 8080] [--host 127.0.0.1]
```

Todos aceptan `--dir <carpeta>` (por defecto `datos`, o la variable `AQUADATA_DIR`). Conviene poner los datos en un SSD: en un disco mecánico varios hilos escribiendo a la vez empeoran el tiempo. `--hilos` va de 1 a max(16, 4 × procesadores lógicos).

Un solo proceso escribe a la vez en un repositorio: el servidor web toma un bloqueo (`.lsdfms.lock`) mientras está encendido, y `generar`, `index`, `pack`, `purgar`, `eliminar`, `recuperar`, `benchmark` y `demo` por consola lo piden y fallan con un mensaje si otro proceso lo tiene. Las consultas (`buscar`, `leer`, `meta`, `verificar`) no lo necesitan.

En `servidor-web`, si se define `AQUADATA_BENCH_DIR` (por ejemplo `/dev/shm/aquadata-bench`), el benchmark lanzado desde la interfaz copia el repositorio a la subcarpeta `copia-benchmark` y mide ahí: el repositorio principal no se toca y las consultas siguen respondiendo. Al terminar solo se borran los archivos de la copia, y el servidor no arranca si esa carpeta coincide con los datos, los resultados o la interfaz. En la VM de Azure apunta a tmpfs, porque en su disco administrado la escritura sincronizada tapa el paralelismo.

## Cómo funciona

- **Acceso directo con ranuras.** Cada registro (de longitud variable, con cadenas de longitud variable) ocupa una ranura de W = 248 bytes, el máximo que admite el esquema. La ranura `i` está en `80 + (i-1)·248`. El relleno (~50 % del archivo) es el costo de poder saltar a cualquier posición y de poder partir un archivo entre hilos.
- **INDEX().** Un solo archivo `indice.idx` con una columna por campo (`id`, `estacion`, `parametro`, `fecha`, `cuenca`), como la matriz `P[i][k]` de `DataIndex.java`. Fase 1, paralelismo de datos: hilos `index-N` procesan tramos de ranuras y producen runs ordenados. Fase 2, paralelismo funcional: un hilo por índice (`indice-id`, `indice-estacion`, …) fusiona sus runs y escribe su columna. Las consultas hacen búsqueda binaria en disco (≈ log₂ N lecturas).
- **Eliminación lógica y PACK().** Purgar o eliminar marca registros sin moverlos y reconstruye el índice sin ellos, así que `verificar` y todas las consultas coinciden antes y después de PACK; las ranuras siguen ocupadas hasta el PACK. Si el número de entradas del índice no coincide con los activos (por ejemplo, una purga cortada antes de reindexar), el índice se considera no vigente. PACK copia las ranuras activas a temporales en paralelo (un hilo por archivo, hasta el número de hilos pedido), escribe un journal y reemplaza los originales; si el proceso se corta, `recuperar` (o el arranque del servidor) lo completa o lo revierte, recuenta las marcas reales y corrige cabeceras desfasadas. Después se reindexa.
- **Metadatos.** `metadata.cat` describe esquema, archivos (incluido el relleno) e índice; se escribe de forma atómica y se reconstruye desde las cabeceras si falta.
- **Interfaz web.** Inicio, Cómo funciona (los esquemas del enunciado con datos reales: Data/Index/MetaData, registro K, DATA → INDEX), Mediciones con series temporales y umbrales, Puntos de muestreo con mapa del cauce, Archivos, Índices, Procesamiento (con progreso y log por hilo), Monitoreo con el historial de CPU que muestrea el propio servidor, Reportes e historial, Configuración. Todo lo que muestra sale de la API.

La documentación completa del proyecto está en `docs/Documentacion_AquaData_LSDFMS.docx` (y su versión PDF). Detalles técnicos: `docs/MODELO_DATOS.md` (formatos), `docs/CONTRATO_API.md` (API), `docs/INFORME_FINAL.md` (diseño, paralelismo y resultados), `docs/DESPLIEGUE_CLOUD.md` (despliegue).

## Pruebas E2E y evidencia

| Comando | Qué verifica | Artefacto |
|---|---|---|
| `java -cp out lsdfms.Main e2e` | generar, acceso directo, entradas inválidas, INDEX serial = paralelo (SHA-256), conteos contra recorrido secuencial, catálogo borrado/corrupto, purga y baja por id con VERIFICAR antes de PACK, purga cortada entre marcas y cabecera, índice borrado, PACK cortado en otra JVM antes y después del journal, recuperación sin pérdida de registros activos, verificación, servidor de consultas concurrentes, bloqueo entre procesos, parámetros inválidos, registro corrupto y carpeta de benchmark peligrosa (40 comprobaciones) | `resultados/e2e_aquadata.txt` |
| `java -cp out lsdfms.Main e2e-web` | la API en el orden de la interfaz, confirmaciones, defensas (415, 403, 421), exclusión de operaciones simultáneas, VERIFICAR entre purga y PACK, estado con `indice.idx` borrado y, con un segundo servidor arrancado con token, 401 sin token o con token erróneo, 403 por Origin, 421 por Host y 202 con el token correcto (42 comprobaciones) | `resultados/e2e_web.txt` |
| `java -cp out lsdfms.Main benchmark` | tiempos y speedup de INDEX y de la fase A de PACK (copia de ranuras activas a temporales, sin confirmar ni reindexar) con 1..N hilos, y equivalencia del índice | `resultados/benchmark.csv` |
| E2E dentro del contenedor | lo mismo que `e2e`, en Linux | `resultados/contenedor/e2e_aquadata_contenedor.txt` |
| `bash deploy/escala.sh datos_escala 20 1024 resultados/escala_20gb.txt` | ciclo completo con 20,6 GB (generar, INDEX con fusión por niveles, buscar, verificar, purgar, PACK, verificar); borra la carpeta al terminar | `resultados/escala_20gb.txt` |
| `deploy/desplegar.sh evidencia` | INDEX, purga, PACK, verificación, benchmark (copia en tmpfs y en disco) y E2E ejecutados en la VM de Azure | `resultados/cloud/` |

`resultados/capturas/` tiene capturas de la interfaz sobre un repositorio de 1 GB. Los códigos de salida son 0 solo si todas las comprobaciones pasan.

## Recuperación ante fallos conocidos

| Situación | Qué hacer |
|---|---|
| `Hay un PACK interrumpido (pack.journal)` | `java -cp out lsdfms.Main recuperar` (el servidor web lo hace al arrancar) |
| `metadata.cat corrupto` o ausente | `recuperar` lo reconstruye desde las cabeceras de F001..Fn |
| `El indice esta obsoleto` | `index` (ocurre después de PACK) |
| `El indice no refleja las eliminaciones posteriores al ultimo INDEX` | `index` (una purga o baja se cortó antes de reindexar; `recuperar` corrige antes las cabeceras) |
| `Otro proceso esta usando el repositorio` | detener el servidor web o esperar a la otra operación de consola |
| `Version de formato ... no soportada` | datos de la versión anterior: regenerar con `generar` |
| `Archivo truncado` | el archivo está dañado; regenerar o restaurar la copia |

## Estructura

```text
proyecto-simulador/
├─ compilar.bat / demo.bat / menu.bat / e2e.bat
├─ Dockerfile, deploy/           imagen y despliegue en VM (systemd)
├─ docs/                         auditoría, modelo de datos, API, informe, despliegue
├─ resultados/                   artefactos E2E, benchmark, capturas, demo
├─ web/                          interfaz (HTML, CSS, JS sin dependencias)
└─ src/lsdfms/
   ├─ Main                       comandos, menú y demo
   ├─ Formato, Dominio, Registro formato binario, catálogos del Rímac, decodificación
   ├─ CabeceraArchivo, Metadata  cabeceras y repositorio de metadatos
   ├─ LectorSecuencial, EscritorBloques, Bytes   E/S por bloques sobre RandomAccessFile
   ├─ Generador                  bitácora de monitoreo (paralelo por archivo)
   ├─ Indexador, Indice          INDEX() y búsqueda binaria en disco
   ├─ Eliminador, Compactador, Recuperador       purga lógica, PACK() y recuperación
   ├─ Verificador                consistencia metadata <-> datos <-> índice
   ├─ PoolHilos, ColaSincronizada                paralelismo explícito
   ├─ ServidorConsultas          clientes concurrentes sobre una cola sincronizada
   ├─ ServidorWeb, Operaciones, Json             API HTTP y operaciones en segundo plano
   ├─ Benchmark, PruebaE2E, PruebaWeb            medición y pruebas E2E
   └─ Ordenamiento, ListaLong, Consola           utilidades propias
```

## Integrantes

- Tejeda Sebastian
- Arroyo Luis
- Dulanto Gianpierre
- Morales Luis
- Bizarro Luis
