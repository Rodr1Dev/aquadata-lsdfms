# LSDFMS — Indexación y compactación paralela de datos a gran escala

**Trabajo de aplicación · Programación Concurrente y Paralela · Avance del 50 %**

Sistema de gestión de archivos de datos a gran escala (*Large Scale Data File
Management System*) con las operaciones **INDEX()** y **PACK()** en paralelo.

**Caso real:** la bitácora de contabilidad de procesos de un centro de cómputo
de *tiempo compartido* (continuación de nuestro **Simulador de Time Sharing**).
Cada servidor del centro escribe un archivo `F001.dat … Fn.dat` con todo lo que
le ocurre a cada proceso: admisión, turnos de CPU, esperas, cancelación o fin.

Java puro (JDK 17+), **sin librerías externas**: `RandomAccessFile`, hilos
creados a mano y una cola sincronizada propia.

---

## Cómo ejecutarlo (Windows)

Requisito: **JDK 17 o superior** (`java -version` y `javac -version` deben funcionar).

| Qué | Cómo |
|---|---|
| Demostración completa | doble clic en **`demo.bat`** |
| Menú interactivo | doble clic en **`menu.bat`** |
| Solo compilar | `compilar.bat` |
| Prueba E2E (artefacto `resultados/servidor_e2e.txt`) | doble clic en **`e2e.bat`** |

`demo.bat` compila y recorre todo: genera 8 archivos de 64 MB (≈10 millones de
registros), indexa, consulta, elimina lógicamente, mide 1 vs N hilos,
compacta, reindexa y verifica. Tarda alrededor de un minuto.

Para más volumen o para otra carpeta de datos:

```bat
rem 8 archivos de 128 MB (1 GB)
demo.bat C:\lsdfms_datos 8 128
rem 10 archivos de 2 GB (20 GB)
demo.bat C:\lsdfms_datos 10 2048
```

> **Importante:** poner la carpeta de datos en un **SSD**. En un disco duro
> mecánico varios hilos escribiendo a la vez obligan al cabezal a saltar y el
> paralelismo empeora el tiempo en lugar de mejorarlo (ver el informe, sección 7).

### Línea de comandos

```bat
java -cp out lsdfms.Main generar   --archivos 8 --mb 64
java -cp out lsdfms.Main index     --hilos 8
java -cp out lsdfms.Main buscar    --id 10000000101
java -cp out lsdfms.Main buscar    --pid 100000008
java -cp out lsdfms.Main purgar    --estado CANCEL
java -cp out lsdfms.Main eliminar  --pid 100000008
java -cp out lsdfms.Main pack      --hilos 8
java -cp out lsdfms.Main verificar
java -cp out lsdfms.Main servidor  --clientes 8 --consultas 120
java -cp out lsdfms.Main e2e
java -cp out lsdfms.Main benchmark --hilos 1,2,4,8
java -cp out lsdfms.Main meta      --esquema
```

Todos aceptan `--dir <carpeta>` (por defecto `datos`).

En Linux/macOS: `javac -encoding UTF-8 -d out src/lsdfms/*.java` y los mismos comandos `java`.

---

## Contenido de la carpeta

```text
proyecto-simulador/
├─ README.md                 Este documento
├─ compilar.bat / demo.bat / menu.bat / e2e.bat
├─ docs/
│  └─ INFORME_AVANCE.md      Propuesta, diseño, algoritmos y resultados
├─ resultados/
│  ├─ demo_salida.txt        Salida real de la demo con 1 GB
│  ├─ servidor_e2e.txt       Artefacto de la prueba E2E (PASS/FAIL)
│  └─ benchmark.csv          Tiempos y speedup por cantidad de hilos
└─ src/lsdfms/
   ├─ Main.java              Comandos, menú y demo
   ├─ Formato.java           Formato binario (cabeceras, registro, índice)
   ├─ Registro.java          Los 3 tipos de registro y sus campos
   ├─ Metadata.java          Repositorio de metadata (metadata.cat)
   ├─ Generador.java         Datos del caso real (simula el time sharing)
   ├─ Indexador.java         INDEX(): ordenamiento externo paralelo
   ├─ Indice.java            Búsqueda binaria en disco, O(log n)
   ├─ Compactador.java       PACK(): eliminación física paralela
   ├─ Eliminador.java        Eliminación lógica (puntual y masiva)
   ├─ Verificador.java       Comprueba datos <-> índices
   ├─ ServidorConsultas.java Servidor concurrente de consultas (cola sincronizada)
   ├─ PruebaE2E.java         Prueba extremo a extremo + artefacto PASS/FAIL
   ├─ Benchmark.java         Speedup y eficiencia
   ├─ PoolHilos.java         Hilos trabajadores (paralelismo explícito)
   ├─ ColaSincronizada.java  Cola FIFO con synchronized/wait/notifyAll
   ├─ LectorSecuencial.java  Lectura por bloques sobre RandomAccessFile
   ├─ EscritorBloques.java   Escritura por bloques sobre RandomAccessFile
   ├─ CabeceraArchivo.java   Cabecera de cada Fnnn.dat
   ├─ Ordenamiento.java      Merge sort propio
   ├─ ListaLong.java         Arreglo dinámico + búsqueda binaria
   ├─ Bytes.java             Codificación de enteros y cadenas
   └─ Consola.java           Salida sincronizada con nombre de hilo
```

Las carpetas `out/` (clases compiladas) y `datos/` (archivos generados) se
crean al ejecutar; no hace falta subirlas.

---

## Qué muestra la demo

1. **Generar** — archivos binarios F1…Fn con registros de longitud variable.
2. **INDEX()** — cada línea lleva el nombre del hilo que la hizo (`[index-3]`, `[fusion-5]`).
3. **Metadata** — esquema de registros, archivos e índices.
4. **Acceso directo** — búsqueda por `id` y por `pid` contando las lecturas (≈ log₂ n).
5. **Eliminación lógica** — purga de procesos cancelados: quedan marcados, no borrados.
6. **Benchmark** — INDEX y PACK con 1, 2, 4, 8 hilos; speedup y eficiencia.
7. **PACK()** — eliminación física, recuperación de espacio y reindexación paralela.
8. **Verificación** — cada referencia del índice apunta al registro correcto.
9. **Consultas después de compactar** — mismo registro, nuevo offset.
10. **Servidor de consultas concurrentes** — varios clientes envían búsquedas a
    una cola sincronizada; los hilos servidores responden y las respuestas
    llegan fuera del orden de envío.

La prueba **E2E** (`e2e.bat`) repite un escenario medio-duro sobre archivos
reales (5 × 16 MB, tras PACK): 8 clientes × 120 consultas con ids/pids
existentes e inexistentes, verifica cada respuesta leyendo el registro
apuntado desde el disco y escribe el artefacto `resultados/servidor_e2e.txt`
con el resultado **PASS/FAIL** (código de salida 0 solo si todo pasa).

## Integrantes

- Tejeda Sebastian
- Arroyo Luis
- Dulanto Gianpierre
- Morales Luis
- Bizarro Luis
