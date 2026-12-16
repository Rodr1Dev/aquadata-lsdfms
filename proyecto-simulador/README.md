# AquaData LSDFMS

**Trabajo de aplicación · Programación Concurrente y Paralela**
Sistema de gestión de archivos de datos a gran escala (*Large Scale Data File Management System*) con las operaciones **INDEX()** y **PACK()** paralelas, aplicado a la **calidad del agua del río Rímac**.

- **Caso de aplicación:** bitácora de monitoreo de 12 puntos referenciales del valle del Rímac (cuencas Alta, Media y Baja) con 11 parámetros fisicoquímicos y de metales. Cada archivo `F001.dat … Fnnn.dat` es un componente/lote de monitoreo con registros binarios de longitud variable: `MEDICION`, `ESTACION` y `ALERTA`.
- **Motor:** Java 17 puro, **sin librerías externas** (RAF, hilos `Thread` propios, cola sincronizada propia, ordenamiento externo, montículo y búsqueda binaria propios).
- **Interfaz:** web local con dirección visual **Ambiental / Sostenible** (verde bosque, verde agua, menta, referencias al río Rímac), servida por el backend HTTP del JDK, más CLI y menú interactivo.
- **Evidencia:** `resultados/` contiene artefactos repetibles PASS/FAIL, benchmark real, historial persistente y capturas de la interfaz.

---

## 1. Requisitos y compilación

Requisito: **JDK 17 o superior** (`java -version` y `javac -version`).

```bat
cd proyecto-simulador
compilar.bat
```

En Linux/macOS:

```bash
mkdir -p out && javac -encoding UTF-8 -d out src/lsdfms/*.java
```

Scripts de Windows:

| Script | Qué hace |
|---|---|
| `compilar.bat` | Compila `src/lsdfms/*.java` en `out\`. |
| `web.bat [puerto] [carpeta_datos]` | Inicia la interfaz web + API en `http://127.0.0.1:8080`. |
| `demo.bat [carpeta] [archivos] [MB]` | Recorrido completo: generar → INDEX → buscar → purgar → PACK → verificar. |
| `e2e.bat` | Prueba E2E del motor y recuperación (`resultados\e2e_aquadata.txt`). |
| `e2e_web.bat` | Prueba E2E de la interfaz con Chrome headless (`resultados\e2e_web.txt` + capturas). Requiere Node 22+. |
| `menu.bat` | Menú interactivo por consola. |

---

## 2. Inicio rápido

```bat
rem 1. Interfaz web (repositorio en .\datos)
web.bat

rem 2. Abrir http://127.0.0.1:8080 y usar Procesamiento:
rem    Generar datos -> INDEX -> Mediciones -> Purgar -> PACK -> Verificar -> Reportes
```

O por línea de comandos:

```bat
java -cp out lsdfms.Main generar   --dir datos --archivos 5 --mb 64 --hilos 8
java -cp out lsdfms.Main index     --dir datos --hilos 8
java -cp out lsdfms.Main buscar    --dir datos --parametro 2 --limite 5
java -cp out lsdfms.Main purgar    --dir datos --parametro 7 --hilos 8
java -cp out lsdfms.Main pack      --dir datos --hilos 8
java -cp out lsdfms.Main verificar --dir datos --hilos 8
java -cp out lsdfms.Main benchmark --dir datos --hilos 1,2,4,8 --repeticiones 2
```

Todos los comandos aceptan `--dir <carpeta>` (defecto `datos`) y `--resultados <carpeta>` (defecto `resultados`). Otras opciones:

```bat
java -cp out lsdfms.Main buscar     --fecha --desde 2025-03-01 --hasta 2025-03-31 --limite 5
java -cp out lsdfms.Main buscar     --estacion 106 --limite 5
java -cp out lsdfms.Main buscar     --id 10000000008
java -cp out lsdfms.Main purgar     --estacion 106 --hilos 8
java -cp out lsdfms.Main purgar     --nivel 3 --hilos 8
java -cp out lsdfms.Main purgar     --antes 2025-06-01 --hilos 8
java -cp out lsdfms.Main eliminar   --id 10000000008
java -cp out lsdfms.Main meta       --dir datos --esquema
java -cp out lsdfms.Main recuperar  --dir datos --hilos 8
java -cp out lsdfms.Main servidor-web --dir datos --resultados resultados --web web --puerto 8080 --host 127.0.0.1
```

Para otra carpeta o volumen:

```bat
demo.bat C:\lsdfms_datos 8 128
rem Equivalente: 5 archivos x 64 MB = 320 MB (nuestro escenario de benchmark final)
java -cp out lsdfms.Main generar --dir C:\lsdfms_datos --archivos 5 --mb 64 --hilos 8
```

> **Recomendación:** usar un **SSD**. El paralelismo acelera el cómputo (recorrer, decodificar, ordenar, fusionar); en un disco mecánico varios hilos leyendo/escribiendo a la vez hacen saltar el cabezal y el tiempo puede empeorar. La escala real depende del disco y la RAM disponibles (ver `docs/INFORME_FINAL.md`).

---

## 3. Interfaz web

`web.bat` levanta el backend y sirve `web/index.html` + `web/css/estilos.css` + `web/js/*.js` (sin CDN ni recursos externos; funciona offline). Módulos en la barra lateral:

1. **Inicio:** estado del repositorio, KPIs reales (archivos, registros activos, tamaño, índices actualizados), estado de los 5 índices, actividad reciente y acciones rápidas.
2. **Mediciones:** constructor de consultas por `id`, `estacion`, `parametro`, rango `fecha` o `cuenca`; muestra total, mostrados, lecturas de índice en disco, tiempo, omitidos eliminados y tabla de resultados con detalle expandible. Maneja índice ausente/obsoleto con acción para ejecutar INDEX.
3. **Puntos de muestreo:** 12 estaciones del catálogo con cuenca, distrito, altitud, coordenadas, descripción y cantidad de registros; salto directo a sus mediciones.
4. **Archivos:** componentes `F001..Fnnn`, tamaño, activos, eliminados lógicos, generación, rangos de id y modal de inspección secuencial de registros reales.
5. **Índices:** los 5 índices con estado (Actualizado / Obsoleto / No construido), particiones, entradas, tamaño, generación y propósito; explicación de la búsqueda binaria O(log n).
6. **Procesamiento:** lanzador de INDEX, Verificar, PACK (confirmación), Purgar (criterio + confirmación), Recuperar, Generar datos (confirmación) y Benchmark (confirmación). Panel en vivo con progreso real (`tareasHechas/tareasTotal`), etapa, duración y logs de los hilos; bloquea operaciones concurrentes.
7. **Monitoreo:** métricas reales de JVM/sistema (núcleos, hilos activos/pico, heap, tiempo activo, carga del sistema si el SO la expone), operación actual y recientes.
8. **Reportes e historial:** historial persistente de operaciones, tabla/gráfico del benchmark real, resultado del artefacto E2E, lista de artefactos descargables.
9. **Configuración:** rutas, puerto, hilos, versión, topología, procedencia de datos, catálogo de parámetros/umbrales, cuencas, esquema y propósito de índices.

La API JSON está documentada en [`docs/CONTRATO_API.md`](docs/CONTRATO_API.md). Las operaciones destructivas exigen confirmación explícita en la UI y `"confirmar": true` en la API.

---

## 4. Modelo de datos y caso real

- **Registros binarios de longitud variable** (`int32 longitud` como delimitador, big-endian, cadenas UTF-8 con prefijo de 2 bytes):
  - `MEDICION` (tipo 1): `id`, `estacion`, `timestamp`, `parametro`, `cuenca` + `valor` (float64), `nivel`, `unidad`, `metodo`, `observacion`.
  - `ESTACION` (tipo 2): campos comunes + `altitud`, `latitud`, `longitud`, `nombre`, `distrito`, `descripcion`.
  - `ALERTA` (tipo 3): campos comunes + `nivel`, `mensaje`, `accion`.
- **5 índices** persistentes particionados por rango de clave, con entradas de 16 bytes `(clave, archivo<<48 | offset)` ordenadas por `(clave, ubicación)`:
  `id` (primaria única), `estacion`, `parametro`, `fecha` (ordenado, soporta rangos), `cuenca`.
- **Metadata** binaria `metadata.cat` (esquema, archivos, índices, generaciones), escritura atómica y reconstrucción desde cabeceras físicas.
- **Procedencia híbrida:** catálogo referencial curado de 12 puntos del valle del Rímac (coordenadas aproximadas, no es registro oficial de ANA/OEFA) + mediciones/alertas sintéticas calibradas por semilla con gradiente aguas abajo, estacionalidad (lluvias dic–mar) y episodios de contaminación. Los umbrales por parámetro son operativos referenciales inspirados en los ECA para agua (D.S. 004-2017-MINAM) y no sustituyen la norma oficial. Detalle completo en [`docs/MODELO_DATOS.md`](docs/MODELO_DATOS.md).

---

## 5. INDEX(), PACK() y paralelismo

### INDEX() — ordenamiento externo en 2 fases, paralelo

```text
F001.dat ─▶ hilo(s) ─▶ runs ordenados (5 campos) ┐                       ┌▶ partición 1 de cada índice
F002.dat ─▶ hilo(s) ─▶ runs ordenados             ┼─ cortes por clave ──┼▶ partición 2 ...
  …                                                │  (sin vacías)        │
F00n.dat ─▶ hilo(s) ─▶ runs ordenados             ┘                       └▶ partición P
      FASE 1: recorrer + ordenar (merge sort propio)        FASE 2: mezcla k-vías (montículo propio)
```

- **Fase 1:** una tarea por archivo; si hay más hilos que archivos, cada archivo se divide en **segmentos con límites de registro reales** (hasta 8 por archivo) para que el paralelismo no dependa de la cantidad de archivos. Cada hilo guarda claves y ubicaciones de los 5 campos, ordena con merge sort propio y vuelca runs de 16 B por entrada.
- **Fase 2:** una tarea por partición y campo (5 índices). Se toman cuantiles de una muestra de claves para definir cortes; cada hilo fusiona su rango con un montículo mínimo propio y escribe `indice_<campo>_pNN.idx`. Si un corte se repite (campos de baja cardinalidad como `cuenca`), se omiten particiones vacías.
- **Consulta:** se elige la partición por la primera clave y se hace búsqueda binaria en disco con `seek()`; O(log n) lecturas sin cargar el índice en memoria. Las claves repetidas y los rangos se recorren por bloques secuenciales; las tuplas exactas `(clave, ubicación)` se buscan con búsqueda binaria compuesta O(log n).

### PACK() — compactación paralela, transaccional y recuperable

1. **Fase A (paralela, un hilo por archivo):** copia solo registros activos a `Fnnn.dat.tmp`, escribe cabecera con `generación+1`, `eliminados=0` y **valida** el temporal (cabecera, generación, tamaño, total). Los originales no se tocan.
2. **Punto de confirmación:** escribe `pack.journal` con archivos y generaciones esperadas.
3. **Commit:** reemplaza atómicamente cada `.tmp` por `Fnnn.dat`. Si el proceso cae, `Recuperador` completa los pendientes con los `.tmp` validados (roll-forward); los índices antiguos quedan obsoletos y las consultas los rechazan por generación.
4. **Finalización:** borra índices obsoletos, actualiza `metadata.cat` y elimina el journal; luego se ejecuta `INDEX()` paralelo.
5. **Fallo antes del journal:** `recuperar` elimina temporales huérfanos; los originales e índices siguen válidos.

### Paralelismo explícito

- `ColaSincronizada<T>`: lista enlazada FIFO con monitor (`synchronized`, `wait`, `notifyAll`).
- `PoolHilos`: crea `N` objetos `Thread` propios que consumen tareas; sin `ExecutorService` ni streams paralelos. Cada tarea completada reporta progreso real a `Progreso`.
- Secciones críticas mínimas: solo acumular resultados compartidos (`synchronized`). Cada hilo es dueño de su archivo, segmento, partición o rango.
- **Servidor de consultas concurrentes** (`ServidorConsultas`): clientes → `ColaSincronizada` de solicitudes → hilos servidores con sus propios `Indice` → buzones por cliente (respuestas fuera de orden); cada respuesta se verifica **leyendo el registro directamente del disco**, sin usar el índice. Prueba E2E con 8 clientes × 120 consultas.

---

## 6. Pruebas E2E y evidencia

### 6.1 E2E del motor (`e2e_aquadata.txt`)

```bat
java -cp out lsdfms.Main e2e --dir datos_e2e --salida resultados\e2e_aquadata.txt --archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos 8
```

Escenario (5 archivos × 16 MB, 683 845 registros): generar → **INDEX serial (1 hilo) vs paralelo (8 hilos)** con huella lógica idéntica de los 5 índices → consultas por los 5 campos → **purga lógica** de plomo → **PACK con fallo simulado pre-commit** y recuperación sin cambios → **PACK con fallo simulado mid-commit**, rechazo de índice obsoleto, **roll-forward**, reindexación y verificación de que los 618 261 registros activos se preservan (suma y xor de ids idénticos) → **servidor concurrente** 960/960 respuestas, 0 errores → **catálogo corrupto reconstruido** → verificación final (datos ↔ catálogo ↔ 5 índices). Resultado: **PASS**.

### 6.2 E2E de la interfaz web (`e2e_web.txt` + `ui_e2e_*.png`)

```bat
node herramientas\e2e_web.mjs
```

Inicia el backend real, abre Chrome headless por CDP y recorre la UI como usuario: repositorio vacío → Generar (con confirmación) → INDEX → Inicio → consulta de Mediciones por `parametro` → Puntos de muestreo → "Ver mediciones" → Archivos → Inspeccionar → Purgar (confirmación) → PACK (confirmación) → Verificar → Índices → Monitoreo → Benchmark → Reportes → Configuración. Comprueba 30+ condiciones contra la API y el DOM, sin errores de consola, sin excepciones JS, sin peticiones externas. Resultado: **PASS** (ver `resultados/e2e_web.txt`).

### 6.3 Benchmark real (`benchmark.csv`)

Medido en el equipo de pruebas (AMD Ryzen 7 7435HS, 8 núcleos físicos / 16 lógicos, 11.7 GB RAM, Windows 11, OpenJDK 17.0.16, SSD) sobre **5 archivos × 64 MB** (inicialmente 320 MB y 2 719 062 registros; tras purgar plomo y compactar: 289 MB, 2 457 788 registros), mejor de 2 repeticiones:

| Hilos | INDEX ms | Speedup INDEX | Eficiencia | PACK ms | Speedup PACK | Eficiencia |
|---|---|---|---|---|---|---|
| 1 | 1 408 | 1.00 | 100 % | 440 | 1.00 | 100 % |
| 2 | 1 070 | 1.32 | 66 % | 336 | 1.31 | 65 % |
| 4 | 896 | **1.57** | 39 % | 376 | 1.17 | 29 % |
| 8 | 1 004 | 1.40 | 18 % | 357 | **1.23** | 15 % |

**Lectura:** INDEX es un ordenamiento externo con costo de CPU y E/S; con 4 hilos (núcleos físicos) logra 1.57× y con 8 vuelve a bajar porque hyper-threading y un solo disco compiten por el mismo ancho de banda. PACK es casi puro copiado de bytes, por lo que se acerca al límite de Amdahl de E/S (1.23× con 8 hilos). El E2E del servidor y las consultas muestran latencias de servidor de ~1 ms promedio leyendo índices con `seek()`.

### 6.4 Artefactos en `resultados/`

| Archivo | Contenido |
|---|---|
| `e2e_aquadata.txt` | Artefacto PASS/FAIL del E2E completo del motor. |
| `e2e_web.txt` | Artefacto PASS/FAIL del E2E de la interfaz + backend real. |
| `benchmark.csv` | Tiempos, speedup y eficiencia por hilos (escenario 5×64 MB). |
| `historial.jsonl` | Historial persistente real de operaciones CLI/web. |
| `ui_e2e_*.png`, `capturas/*.png` | Capturas de la interfaz durante los recorridos E2E y del repositorio final. |
| `legacy_v1/` | Evidencia histórica de la línea base v1 (time-sharing), conservada como referencia. |

---

## 7. Recuperación y solución de problemas

| Problema | Causa / solución |
|---|---|
| `No existe el repositorio de metadata` | Ejecutar `generar` o `recuperar` (reconstruye el catálogo si hay archivos físicos). |
| `El indice ... esta obsoleto` (HTTP 409) | Los datos fueron compactados; ejecutar `index` (o `recuperar`). |
| Error tras un PACK interrumpido | `java -cp out lsdfms.Main recuperar --dir datos --hilos 8` completa el journal y reindexa. |
| Consultas devuelven menos de lo esperado | Puede haber eliminados lógicos pendientes de `PACK`; ejecutar `pack`. |
| UI sin conexión / pill "Error" | Verificar que `servidor-web` esté en ejecución y que el puerto sea el correcto. |

Detalles operativos y de despliegue en [`docs/DESPLIEGUE.md`](docs/DESPLIEGUE.md). Estado de adaptación y decisiones pendientes en `../aquadata_adaptation_docs/ROADMAP.md`.

---

## 8. Contenido de la carpeta

```text
proyecto-simulador/
├─ README.md
├─ compilar.bat / demo.bat / web.bat / e2e.bat / e2e_web.bat / menu.bat
├─ Dockerfile / .dockerignore / deploy/           Preparación de despliegue (Opción A)
├─ docs/
│  ├─ AUDITORIA_INICIAL.md    Fase 0: línea base y brechas
│  ├─ MODELO_DATOS.md         Fase 1: formato v2, 5 índices, contrato PACK
│  ├─ CONTRATO_API.md         Contrato de la API HTTP
│  ├─ DESPLIEGUE.md           Guía local y preparación cloud
│  ├─ EVIDENCIAS.md           Índice de evidencia y checksums
│  └─ INFORME_FINAL.md        Informe académico completo
├─ herramientas/
│  └─ e2e_web.mjs             E2E de interfaz con Chrome headless + CDP
├─ resultados/                Artefactos reales (ver tabla anterior)
├─ web/                       Interfaz estática (HTML/CSS/JS, sin dependencias)
└─ src/lsdfms/                Código Java 17
   ├─ Main.java               CLI, menú, comandos
   ├─ Formato.java            Formato binario v2 (AQDF/LSIX/LSMD)
   ├─ Dominio.java            Catálogos del Rímac, umbrales y niveles
   ├─ Registro.java           Decodificación/descripción de registros
   ├─ Generador.java          Datos sintéticos calibrados del caso real
   ├─ Metadata.java           Catálogo metadata.cat atómico y reconstruible
   ├─ CabeceraArchivo.java    Cabecera de Fnnn.dat
   ├─ LectorSecuencial.java / EscritorBloques.java   E/S por bloques sobre RAF
   ├─ Indexador.java          INDEX(): ordenamiento externo paralelo (5 campos)
   ├─ Indice.java             Búsqueda binaria O(log n), rangos y conteos en disco
   ├─ Eliminador.java         Borrado lógico puntual y purga paralela por criterio
   ├─ Compactador.java        PACK(): copia activa + journal + commit atómico
   ├─ Recuperador.java        Roll-forward del journal, limpieza y reconstrucción
   ├─ Verificador.java        Consistencia catálogo ↔ datos ↔ 5 índices
   ├─ ServidorConsultas.java  Servidor concurrente sobre cola sincronizada
   ├─ PruebaE2E.java          Escenario E2E completo + artefacto PASS/FAIL
   ├─ Benchmark.java          Speedup y eficiencia serial/paralelo
   ├─ PoolHilos.java / ColaSincronizada.java / Progreso.java / Consola.java
   ├─ Ordenamiento.java / ListaLong.java / Bytes.java / Fechas.java / Json.java
   ├─ MotorOperaciones.java   Ejecutor común CLI/API + métricas
   ├─ OperacionManager.java   Operación asíncrona, progreso y logs reales
   ├─ Historial.java          Historial persistente JSONL
   ├─ ServicioConsultas.java  Vistas JSON y consultas para la API
   └─ ServidorWeb.java        HttpServer del JDK + estáticos + MiniJson
```

---

## 9. Equipo

- Tejeda Sebastian
- Arroyo Luis
- Dulanto Gianpierre
- Morales Luis
- Bizarro Luis
