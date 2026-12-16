# Despliegue cloud de AquaData LSDFMS

## Topología adoptada

Según las indicaciones del profesor ("se puede asumir un solo servidor"; "los procesos deben estar en la nube / servidor remoto"; "cada índice un hilo"; "paralelismo funcional y a nivel de datos"), AquaData se despliega en **un servidor virtual cloud** (opción A de `SPECS.md`):

```text
 navegador / curl ──HTTP──►  VM cloud (Linux, N vCPU)
                              └─ JVM AquaData (servicio systemd o contenedor)
                                   ├─ hilos http-1..8        atienden la API (paralelismo implícito)
                                   ├─ hilo operacion-*       coordina INDEX / PACK / purga
                                   │    ├─ index-1..N        fase 1: tramos de datos en paralelo
                                   │    ├─ indice-id … indice-cuenca   fase 2: un hilo por índice
                                   │    └─ pack-1..N         PACK: un hilo por archivo
                                   └─ disco de la VM: F001..Fn.dat, indice.idx, metadata.cat
```

Todo el cómputo paralelo ocurre dentro de la VM. No es un clúster multinodo: los hilos comparten memoria y disco de una sola máquina, y así se describe en la interfaz (`/api/config`, campo `topologia`). Pasar a varios nodos requeriría repartir archivos por nodo y un protocolo de tareas en red, y queda fuera del alcance confirmado.

## Configuración por entorno

No hay rutas, IPs ni puertos fijos en el código. El servidor lee:

| Variable | Uso | Por defecto |
|---|---|---|
| `AQUADATA_DIR` | carpeta de datos | `datos` |
| `AQUADATA_RESULTADOS` | historial, benchmark, E2E | `resultados` |
| `AQUADATA_HOST` | interfaz de red | `127.0.0.1` |
| `AQUADATA_PORT` | puerto | `8080` |
| `AQUADATA_WEB` | carpeta de la interfaz | `web` |
| `AQUADATA_TOKEN` | token de operaciones; obligatorio si `AQUADATA_HOST` no es loopback | — |
| `AQUADATA_ENTORNO` | texto del entorno que muestra la interfaz (proveedor, región, tamaño) | `local (AQUADATA_ENTORNO no definido)` |

Plantilla: `deploy/aquadata.env.ejemplo` (el archivo real vive en `/etc/aquadata.env` del servidor, permisos 600, y no se versiona).

## Opción 1: VM con systemd (recomendada para el curso)

Requisitos: una VM Ubuntu/Debian con acceso SSH por clave y sudo, puerto 8080 abierto en el firewall del proveedor.

```bash
cd proyecto-simulador
AQUADATA_ENTORNO="<proveedor>, <region>, <vCPU> vCPU" deploy/desplegar.sh instalar usuario@IP_DE_LA_VM ~/.ssh/clave
```

El script compila con `--release 17`, instala `openjdk-17-jre-headless` si falta, crea el usuario de sistema `aquadata`, copia `out/` y `web/` a `/opt/aquadata`, crea `/etc/aquadata.env` (genera un token aleatorio si no se pasa `AQUADATA_TOKEN`), instala `deploy/aquadata.service`, abre el puerto en `ufw` si está activo y espera a que `/health` responda.

## Opción 2: contenedor Docker

```bash
docker build -t aquadata-lsdfms proyecto-simulador
docker run -d --name aquadata -p 8080:8080 -v aquadata:/data -e AQUADATA_TOKEN=<secreto> \
  -e AQUADATA_ENTORNO="<proveedor>, <region>" aquadata-lsdfms
```

Verificado localmente (Docker Desktop, Linux 6.18 en WSL2): sin token el contenedor se niega a arrancar; con token `/health` responde, un POST sin token devuelve 401, `generar` + `index` completan, y la E2E completa dentro del contenedor da PASS (`resultados/contenedor/e2e_aquadata_contenedor.txt`).

## Evidencia de ejecución remota

```bash
deploy/desplegar.sh evidencia usuario@IP_DE_LA_VM ~/.ssh/clave
```

Genera en `resultados/cloud/`:

- `evidencia_cloud.txt`: hostname, kernel, núcleos, memoria y disco leídos por SSH; región si la VM expone metadata; `/health` y `/api/config` consultados desde la máquina local; secuencia `generar → index → purgar → pack → verificar` ejecutada en el servidor por la API con su resultado; estado final del repositorio;
- `e2e_aquadata_cloud.txt`: la E2E completa ejecutada en la VM (encabezado con el host y el sistema operativo remotos);
- `historial_cloud.jsonl`: historial de operaciones del servidor;
- `sha256.txt`: sumas de verificación de los artefactos.

## Operación, logs y recuperación

- Logs: `journalctl -u aquadata -f` (cada línea de INDEX/PACK lleva el nombre del hilo).
- Persistencia: `/var/lib/aquadata/datos` (datos, índice, metadata) y `/var/lib/aquadata/resultados`.
- Reinicio: `sudo systemctl restart aquadata`. Al arrancar se ejecuta `Recuperador`: si un PACK quedó cortado después del journal, se completa; si fue antes, se borran los temporales y los originales siguen válidos; si `metadata.cat` falta o no coincide, se reconstruye desde las cabeceras.
- Token: `sudo cat /etc/aquadata.env`; la interfaz lo pide la primera vez que se lanza una operación y lo guarda en la sesión del navegador.
- El servicio habla HTTP sin cifrar. Las consultas son de solo lectura, pero el token de operaciones no debería viajar así por internet: para lanzar operaciones desde la interfaz conviene abrirla por un túnel SSH (`ssh -L 8080:127.0.0.1:8080 usuario@IP` y luego `http://127.0.0.1:8080`) o poner un proxy TLS delante. El script de evidencia ya no envía el token por la red: `deploy/operacion.sh` se instala en la VM y lanza cada operación contra 127.0.0.1 leyendo el token de `/etc/aquadata.env`; el token inicial viaja por la entrada estándar de SSH y el archivo se crea con `umask 077`.

## Estado

| Paso | Estado |
|---|---|
| Imagen Docker construida y E2E dentro del contenedor | hecho (PASS) |
| Script de instalación y evidencia | listo; sintaxis y validaciones probadas; `deploy/operacion.sh` probado contra el contenedor (generar, index, purgar, pack, verificar y el rechazo de un PACK sin confirmación) |
| Instalación en la VM cloud y `evidencia` | pendiente de autorización del equipo para usar el servidor |
