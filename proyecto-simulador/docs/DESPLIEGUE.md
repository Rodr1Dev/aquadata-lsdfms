# Ejecución local y preparación de despliegue remoto

## 1. Requisitos

- **JDK 17 o superior** (`javac -version`, `java -version`). El proyecto se compiló y verificó con OpenJDK 17.0.16.
- **Sin librerías externas**: el motor, la API HTTP (`com.sun.net.httpserver` del JDK), la cola sincronizada, el pool de hilos, el parser JSON de solicitudes y la interfaz web no usan dependencias de terceros.
- Navegador moderno para la interfaz web (Chrome/Edge/Firefox).
- Opcional para la prueba E2E de interfaz: **Node 22+** (usa `fetch` y `WebSocket` globales) y Chrome/Edge.

## 2. Compilación y ejecución local

Desde `proyecto-simulador/`:

```bat
compilar.bat
```

Equivalente manual (Windows o Linux/macOS):

```bat
mkdir out
javac -encoding UTF-8 -d out src\lsdfms\*.java
```

### 2.1 Interfaz web + API HTTP

```bat
web.bat
```

o directamente:

```bat
java -cp out lsdfms.Main servidor-web --dir datos --resultados resultados --web web --puerto 8080 --host 127.0.0.1
```

Abrir `http://127.0.0.1:8080`. La raíz `/` sirve `web/index.html`; la API está bajo `/api/...` y el chequeo de salud en `/health`.

Opciones de `servidor-web`:

| Opción | Defecto | Descripción |
|---|---|---|
| `--dir` | `datos` | Carpeta del repositorio LSDFMS (`Fnnn.dat`, `metadata.cat`, índices). |
| `--resultados` | `resultados` | Carpeta de artefactos (`historial.jsonl`, `benchmark.csv`, `e2e_aquadata.txt`, capturas). |
| `--web` | `web` | Carpeta de la interfaz estática. |
| `--puerto` | `8080` | Puerto HTTP. |
| `--host` | `127.0.0.1` | Interfaz de escucha (usar `0.0.0.0` solo detrás de firewall/proxy). |

### 2.2 Línea de comandos

```bat
java -cp out lsdfms.Main generar   --dir datos --archivos 5 --mb 64 --hilos 8
java -cp out lsdfms.Main index     --dir datos --hilos 8
java -cp out lsdfms.Main buscar    --dir datos --parametro 2 --limite 5
java -cp out lsdfms.Main buscar    --dir datos --fecha --desde 2025-03-01 --hasta 2025-03-31 --limite 5
java -cp out lsdfms.Main purgar    --dir datos --parametro 7 --hilos 8
java -cp out lsdfms.Main pack      --dir datos --hilos 8
java -cp out lsdfms.Main verificar --dir datos --hilos 8
java -cp out lsdfms.Main benchmark --dir datos --hilos 1,2,4,8 --repeticiones 2
java -cp out lsdfms.Main meta      --dir datos --esquema
```

### 2.3 Pruebas E2E

```bat
rem E2E de motor + recuperacion + servidor concurrente (artefacto resultados\e2e_aquadata.txt)
java -cp out lsdfms.Main e2e --dir datos_e2e --archivos 5 --mb 16 --clientes 8 --consultas 120 --hilos 8 --salida resultados\e2e_aquadata.txt

rem E2E de interfaz web real con Chrome headless (artefacto resultados\e2e_web.txt y ui_e2e_*.png)
node herramientas\e2e_web.mjs
```

## 3. Configuración y datos

- No hay rutas absolutas ni IP fijas en el código: todo se configura con `--dir`, `--resultados`, `--web`, `--host` y `--puerto`.
- La semilla y el tamaño son parametrizables: `generar --archivos N --mb M --semilla S [--hilos H]`.
- `generar` **reemplaza** el repositorio de la carpeta `--dir` (borra `.dat`, `.idx`, `.tmp`, journal y `metadata.cat`). Requiere confirmación explícita en la API (`"confirmar": true`).
- Los artefactos y el historial se escriben en `--resultados`:
  - `historial.jsonl`: una línea JSON por operación (CLI o web).
  - `benchmark.csv`: tiempos, speedup y eficiencia por cantidad de hilos.
  - `e2e_aquadata.txt`, `e2e_web.txt`: artefactos PASS/FAIL de pruebas E2E.
  - `ui_e2e_*.png`, `capturas/*.png`: capturas de la interfaz.
  - `legacy_v1/`: evidencia histórica de la línea base v1 (time-sharing), conservada como referencia.

## 4. Recuperación ante fallos

| Situación | Qué hacer |
|---|---|
| Fallo antes del punto de confirmación de `PACK` (quedan `Fnnn.dat.tmp`) | `java -cp out lsdfms.Main recuperar --dir datos` (o botón **Recuperar** en la UI). Los originales y los índices anteriores siguen válidos; se eliminan los temporales. |
| Fallo a mitad del commit de `PACK` (`pack.journal` presente) | `recuperar` lee el journal, completa los reemplazos pendientes con los `.tmp` validados (roll-forward), borra índices obsoletos, actualiza el catálogo y reconstruye los 5 índices. |
| `metadata.cat` ausente o corrupto | `Metadata.leerORecuperar` / `recuperar` lo reconstruye desde las cabeceras físicas de `Fnnn.dat`. |
| Índice obsoleto tras un `PACK` interrumpido | Las consultas lo rechazan con error 409 ("índice obsoleto") porque la generación no coincide; ejecutar `INDEX` o `recuperar`. |
| Corte durante `INDEX` | `INDEX` es idempotente: se puede volver a ejecutar; `recuperar` limpia `tmp_runs` huérfanos. |

Para simular fallos en laboratorio: `pack --fallo pre` y `pack --fallo mid`; luego ejecutar `recuperar`.

## 5. Preparación de despliegue remoto / cloud

### 5.1 Estado real de esta entrega

- **No se ejecutó un despliegue en un proveedor cloud** en este entorno: no hay credenciales de nube ni una topología confirmada por el profesor. No se afirma que una ejecución local equivalga a cloud.
- Se prepararon los artefactos para **Opción A (un servidor virtual con paralelismo multihilo explícito)**: `Dockerfile`, `deploy/docker-compose.yml`, `deploy/aquadata.service` y `deploy/aquadata.env.example`.
- El daemon de Docker local no estaba iniciado al preparar esta documentación, por lo que el `docker build` no pudo verificarse aquí; la aplicación sí fue verificada ejecutándose localmente con JDK 17 y sirviendo la API/UI en `127.0.0.1` (ver `resultados/e2e_web.txt`).

### 5.2 Opción A — un servidor virtual (recomendada para cerrar el alcance)

1. Crear una VM Linux (por ejemplo Ubuntu 22.04/24.04) con JDK 17 y el puerto 8080 permitido solo al grupo de seguridad/VPN del curso.
2. Copiar el repositorio o construir la imagen:
   ```bash
   docker build -t aquadata-lsdfms:2.0 .
   docker run -d --name aquadata -p 8080:8080 \
     -v aquadata_datos:/app/datos -v aquadata_resultados:/app/resultados \
     aquadata-lsdfms:2.0
   ```
   Alternativa sin Docker: instalar OpenJDK 17, copiar `proyecto-simulador/` a `/opt/aquadata`, crear usuario `aquadata`, copiar `deploy/aquadata.env.example` a `/etc/aquadata/aquadata.env`, instalar `deploy/aquadata.service` en `/etc/systemd/system/` y ejecutar `systemctl enable --now aquadata`.
3. Verificar remoto:
   ```bash
   curl http://<IP-DEL-SERVIDOR>:8080/health
   curl http://<IP-DEL-SERVIDOR>:8080/api/estado
   ```
4. Desde la interfaz web remota: generar/INDEX/purgar/PACK/verificar, y guardar capturas/artefactos. El paralelismo se produce dentro del servidor (hilos `index-*`, `fusion-*`, `pack-*`); el host remoto debe tener SSD para que el paralelismo de E/S no degrade el tiempo.
5. Persistencia: montar `--dir` y `--resultados` en volúmenes/disco persistente; no usar el sistema de archivos efímero del contenedor.
6. Seguridad: la aplicación no implementa autenticación; para la entrega académica se recomienda exponerla solo en red privada/VPN o detrás de un proxy inverso con TLS y autenticación básica. No publicar el puerto a Internet abierto.
7. Logs: la salida estándar del proceso (systemd `journalctl -u aquadata` o `docker logs aquadata`) y los archivos de `--resultados` (`historial.jsonl`, artefactos).
8. Recuperación: ante reinicio/caída, ejecutar la operación **Recuperar** desde la UI o `java -cp out lsdfms.Main recuperar --dir <datos> --hilos N`.

### 5.3 Opción B — varios nodos (no implementada; decisión pendiente)

La especificación (`SPECS.md` §11) distingue un servidor con hilos locales de una topología multi-nodo. Este proyecto no implementa comunicación distribuida entre nodos ni consenso; hacerlo sin confirmación del profesor añadiría complejidad no exigida. Si el profesor exige Opción B, se requiere definir protocolo de coordinación, particionamiento de archivos/índices por nodo, tolerancia a fallos de nodo y almacenamiento compartido; queda registrado como decisión bloqueante en `ROADMAP.md`.
