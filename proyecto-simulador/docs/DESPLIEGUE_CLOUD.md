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

Las rutas, la interfaz de red y el puerto se configuran por entorno; el código solo trae valores por defecto para uso local (los de la tabla). El servidor lee:

| Variable | Uso | Por defecto |
|---|---|---|
| `AQUADATA_DIR` | carpeta de datos | `datos` |
| `AQUADATA_RESULTADOS` | historial, benchmark, E2E | `resultados` |
| `AQUADATA_HOST` | interfaz de red | `127.0.0.1` |
| `AQUADATA_PORT` | puerto | `8080` |
| `AQUADATA_WEB` | carpeta de la interfaz | `web` |
| `AQUADATA_TOKEN` | token de operaciones, al menos 16 caracteres `[A-Za-z0-9_-]`; obligatorio si `AQUADATA_HOST` no es loopback | — |
| `AQUADATA_HOSTS` | nombres o IP (separados por comas) aceptados en la cabecera `Host` además de loopback; sin él, desde la red solo se reciben 421 | — |
| `AQUADATA_BENCH_DIR` | carpeta donde el benchmark de la API copia el repositorio (subcarpeta `copia-benchmark`); no puede coincidir con los datos, los resultados ni la interfaz | — (mide sobre los datos) |
| `AQUADATA_ENTORNO` | texto del entorno que muestra la interfaz (proveedor, región, tamaño) | `local (AQUADATA_ENTORNO no definido)` |

Plantilla: `deploy/aquadata.env.ejemplo` (el archivo real vive en `/etc/aquadata.env` del servidor, permisos 600, y no se versiona).

## Opción 1: VM con systemd (recomendada para el curso)

Requisitos: una VM Ubuntu/Debian con acceso SSH por clave y sudo, puerto 8080 abierto en el firewall del proveedor.

```bash
cd proyecto-simulador
AQUADATA_ENTORNO="<proveedor>, <region>, <vCPU> vCPU" deploy/desplegar.sh instalar usuario@IP_DE_LA_VM ~/.ssh/clave
```

El script valida `AQUADATA_TOKEN` si se pasa, compila con `--release 17`, instala `openjdk-17-jre-headless`, `curl` y `python3` si falta alguno, crea el usuario de sistema `aquadata`, copia `out/` y `web/` a `/opt/aquadata`, crea `/etc/aquadata.env` con `umask 077` (genera un token aleatorio si no se pasa uno, y se niega a seguir si el token guardado no cumple el formato), escribe `AQUADATA_HOSTS` con el host SSH (o el valor de `AQUADATA_HOSTS`), instala `deploy/aquadata.service`, abre el puerto en `ufw` si está activo y espera a que `/health` responda.

La unidad systemd corre como el usuario `aquadata` con `NoNewPrivileges`, `ProtectSystem=strict` (solo puede escribir en `/var/lib/aquadata` y en `/dev/shm`), `ProtectHome`, `PrivateTmp` y las protecciones de kernel y cgroups.

### Modo compartido

Si la VM ya atiende otros servicios, `AQUADATA_MODO=compartido` hace que AquaData no compita con ellos: escucha solo en 127.0.0.1 (se usa por túnel SSH y no se abre ningún puerto), limita el heap a 384 MB, añade un drop-in de systemd con `MemoryMax=640M`, `CPUQuota=50%`, `Nice=15` e `IOSchedulingClass=idle`, y la evidencia usa datos pequeños (4 × 64 MB por la API, 4 × 16 MB en la E2E, con prioridad baja). El costo es que con pocos núcleos el speedup apenas se nota.

### Análisis de la VM del equipo (16/12/2026, solo lectura)

`dulanto-pos` (DigitalOcean, Ubuntu 24.04): **1 vCPU** a 2,0 GHz, 2 GB de RAM (unos 1,3 GB disponibles) más 2 GB de swap, 43 GB libres de 48 GB, carga 0,02. Ya ejecuta un servicio en el puerto 3000, PostgreSQL 16, PostgREST, Caddy (80/443), fail2ban y respaldos; el firewall solo abre 22, 80 y 443; no tiene Java ni Docker.

Conclusión: con la configuración dedicada, la JVM podría reservar hasta ~1,4 GB y presionar la memoria de PostgreSQL y del servicio principal, y INDEX/PACK ocuparían el único núcleo. Además, con 1 vCPU no se puede mostrar speedup. Para la evidencia de paralelismo en la nube conviene una VM dedicada temporal (por ejemplo 4 vCPU / 8 GB, eliminada al terminar); si se usa esta VM, solo en modo compartido.

## Opción 2: contenedor Docker

```bash
docker build -t aquadata-lsdfms proyecto-simulador
docker run -d --name aquadata -p 8080:8080 -v aquadata:/data -e AQUADATA_TOKEN=<secreto> \
  -e AQUADATA_ENTORNO="<proveedor>, <region>" aquadata-lsdfms
```

La imagen corre con el usuario sin privilegios `aquadata` (dueño solo de `/data`) y declara un `HEALTHCHECK` que consulta `/health` por `/dev/tcp` (la imagen no trae curl). Para entrar con un nombre distinto de `localhost`, añadir `-e AQUADATA_HOSTS=<nombre o IP>`.

Verificado localmente con Docker Desktop (Docker 29.9.2) sobre el commit de estas correcciones: el contenedor corre como `uid=999(aquadata)`, el estado de salud pasa a `healthy`, `/health` responde 200 y un `Host` ajeno recibe 421. La E2E completa dentro del contenedor da PASS (`resultados/contenedor/e2e_aquadata_contenedor.txt`).

## Evidencia de ejecución remota

```bash
EVIDENCIA_CONFIRMADA=si deploy/desplegar.sh evidencia usuario@IP_DE_LA_VM ~/.ssh/clave
```

La evidencia regenera, purga y compacta el repositorio del servidor (al final restaura uno completo). Por eso pide confirmación en una terminal interactiva y, sin terminal, exige `EVIDENCIA_CONFIRMADA=si`.

Genera en `resultados/cloud/`:

- `evidencia_cloud.txt`: hostname, kernel, núcleos, memoria y disco leídos por SSH; región si la VM expone metadata; `/health` y `/api/config` consultados desde la máquina local; secuencia `generar → index → purgar → pack → verificar → benchmark` ejecutada en el servidor por la API con su resultado; benchmark de contraste en disco; repositorio de trabajo regenerado e indexado al final, para que la interfaz no quede con la estación purgada;
- `e2e_aquadata_cloud.txt`: la E2E completa ejecutada en la VM (encabezado con el host y el sistema operativo remotos);
- `historial_cloud.jsonl`: historial de operaciones del servidor;
- `benchmark_cloud.csv`: benchmark lanzado por la API; en modo dedicado corre sobre una copia en `/dev/shm/aquadata-bench` (variable `AQUADATA_BENCH_DIR` que el instalador escribe en `/etc/aquadata.env`), con la columna `almacenamiento` = `tmpfs`;
- `benchmark_cloud_disco.csv`: benchmark por línea de comandos sobre una copia en el disco de la VM del mismo repositorio (después de PACK) que usó el benchmark en tmpfs, como contraste. Las dos corridas parten de los mismos datos, así que el SHA-256 del índice debe coincidir; la diferencia es solo dónde están los archivos. La carpeta y el CSV temporales se crean con `mktemp` y se borran al salir aunque algo falle;
- `sha256.txt`: sumas de verificación de los artefactos (con `nullglob`, así que en modo compartido, sin CSV, ya no aborta).

## Operación, logs y recuperación

- Logs: `journalctl -u aquadata -f` (cada línea de INDEX/PACK lleva el nombre del hilo).
- Persistencia: `/var/lib/aquadata/datos` (datos, índice, metadata) y `/var/lib/aquadata/resultados`.
- Reinicio: `sudo systemctl restart aquadata`. Al arrancar se ejecuta `Recuperador`: si un PACK quedó cortado después del journal, se completa; si fue antes, se borran los temporales y los originales siguen válidos; si `metadata.cat` falta o no coincide, se reconstruye desde las cabeceras.
- Token: `sudo cat /etc/aquadata.env`; la interfaz lo pide la primera vez que se lanza una operación y lo guarda en la sesión del navegador.
- El servicio habla HTTP sin cifrar. Las consultas son de solo lectura, pero el token de operaciones no debería viajar así por internet: para lanzar operaciones desde la interfaz conviene abrirla por un túnel SSH (`ssh -L 8080:127.0.0.1:8080 usuario@IP` y luego `http://127.0.0.1:8080`) o poner un proxy TLS delante. El script de evidencia no envía el token por la red: `deploy/operacion.sh` se instala en la VM y lanza cada operación contra 127.0.0.1. Lee solo `AQUADATA_PORT` y `AQUADATA_TOKEN` de `/etc/aquadata.env` (no lo ejecuta con `source`), valida su formato y pasa la cabecera a curl por su configuración en stdin, no como argumento visible en `ps`; el estado de la operación se lee con un parser JSON real (Python). El token inicial viaja por la entrada estándar de SSH.

## Estado

| Paso | Estado |
|---|---|
| Imagen Docker construida y E2E dentro del contenedor | hecho (PASS) |
| Script de instalación y evidencia | listo; sintaxis y validaciones probadas; `deploy/operacion.sh` probado contra el contenedor (generar, index, purgar, pack, verificar y el rechazo de un PACK sin confirmación) |
| Instalación en la VM cloud y `evidencia` | hecho en Azure (16/12/2026), ver abajo |

## Despliegue realizado: Azure for Students

La VM de DigitalOcean no se usó (ver el análisis anterior). Se creó una VM dedicada desde Azure Cloud Shell:

```bash
az group create -n aquadata -l westus2
az vm create -g aquadata -n aquadata-vm -l westus2 --image Ubuntu2404 --size Standard_B4s_v2 \
  --admin-username azureuser --ssh-key-values "<clave pública de ~/.ssh/aquadata_azure.pub>" --public-ip-sku Standard
az vm open-port -g aquadata -n aquadata-vm --port 8080 --priority 1010
```

La suscripción de estudiante solo admite las regiones westus, westus2, westus3, northcentralus y brazilsouth, con 6 vCPU por región. Las familias DASv5 y DSv5 tienen cuota 0, y B4ms no tenía capacidad en westus2; `Standard_B4s_v2` (familia Bsv2, cuota 10) sí se pudo crear.

```bash
cd proyecto-simulador
AQUADATA_ENTORNO="Azure for Students, westus2, Standard_B4s_v2 (4 vCPU, 16 GB)" \
  deploy/desplegar.sh instalar azureuser@4.155.211.134 ~/.ssh/aquadata_azure
deploy/desplegar.sh evidencia azureuser@4.155.211.134 ~/.ssh/aquadata_azure
```

Resultado en `resultados/cloud/`: operaciones INDEX, purga, PACK, verificación y benchmark completadas en la VM; E2E completa en la VM en PASS; benchmark sobre la copia en tmpfs (INDEX 1,96× con 2 hilos y 1,99× con 4, PACK 2,05× con 4, sobre 2 núcleos físicos) y sobre una copia del mismo repositorio en disco, donde la escritura sincronizada lo deja en 1,0×; ambos con el mismo SHA-256 de índice. `historial_cloud.jsonl` es el historial acumulado del servidor desde la primera instalación, no solo la última corrida. Las sumas de `sha256.txt` verifican. Interfaz pública: `http://4.155.211.134:8080` (capturas `resultados/capturas/06_cloud_inicio_azure.jpg` y `07_cloud_configuracion_azure.jpg`).

Costo y limpieza: la VM consume créditos mientras está encendida. Para pausarla sin perder los datos se usa `az vm deallocate -g aquadata -n aquadata-vm` (y `az vm start` para volver a encenderla; la IP pública Standard se conserva). Después de la entrega se borra todo con `az group delete -n aquadata`.
