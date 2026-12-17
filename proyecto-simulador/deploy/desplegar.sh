#!/usr/bin/env bash
# Despliegue de AquaData LSDFMS en un servidor virtual Linux (Ubuntu/Debian) por SSH,
# y recoleccion de evidencia de ejecucion remota.
#
#   deploy/desplegar.sh instalar  usuario@host [clave_ssh]
#   deploy/desplegar.sh evidencia usuario@host [clave_ssh]
#
# Variables opcionales:
#   AQUADATA_TOKEN    token de operaciones, 16+ caracteres [A-Za-z0-9_-] (si falta, se genera
#                     uno en el servidor la primera vez)
#   AQUADATA_HOSTS    nombres o IP con que se accede a la interfaz (por defecto, el host SSH)
#   EVIDENCIA_CONFIRMADA=si  evita la pregunta antes de la evidencia, que regenera el repositorio
#   AQUADATA_ENTORNO  texto que la interfaz muestra como entorno (p. ej. "DigitalOcean, NYC3, 2 vCPU")
#   AQUADATA_PORT     puerto publico (8080 por defecto)
#   E2E_ARCHIVOS / E2E_MB   tamano de la E2E remota (5 x 64 MB por defecto)
#   AQUADATA_MODO     dedicado (por defecto) o compartido. En compartido, para una VM que
#                     ya atiende otros servicios: escucha solo en 127.0.0.1 (acceso por tunel
#                     SSH), no abre puertos, heap de 384 MB, MemoryMax=640M, CPUQuota=50 %,
#                     prioridad baja de CPU y disco, y datos de evidencia pequenos.
#
# Se ejecuta desde la carpeta proyecto-simulador (Git Bash en Windows, o Linux/macOS).
# El token nunca va en la linea de comandos ni por HTTP: viaja por la entrada estandar
# de SSH y las operaciones de evidencia se lanzan desde la propia VM contra 127.0.0.1.
set -euo pipefail

ACCION="${1:-}"
DESTINO="${2:-}"
CLAVE="${3:-}"
PUERTO="${AQUADATA_PORT:-8080}"
ENTORNO="${AQUADATA_ENTORNO:-VM cloud}"
MODO="${AQUADATA_MODO:-dedicado}"
if [[ "$MODO" != "dedicado" && "$MODO" != "compartido" ]]; then
  echo "AQUADATA_MODO debe ser dedicado o compartido"
  exit 1
fi
if [[ -z "$ACCION" || -z "$DESTINO" ]]; then
  sed -n '4,17p' "$0"
  exit 1
fi
PROHIBIDOS='["\\$`]'
if [[ ! "$PUERTO" =~ ^[0-9]+$ ]] || [[ "$ENTORNO" =~ $PROHIBIDOS ]] || [[ "$ENTORNO" == *$'\n'* ]]; then
  echo "AQUADATA_PORT debe ser numerico; AQUADATA_ENTORNO no admite comillas, barras invertidas, \$, \` ni saltos de linea"
  exit 1
fi
if [[ -n "${AQUADATA_TOKEN:-}" && ! "$AQUADATA_TOKEN" =~ ^[A-Za-z0-9_-]{16,}$ ]]; then
  echo "AQUADATA_TOKEN debe tener al menos 16 caracteres [A-Za-z0-9_-]"
  exit 1
fi
cd "$(dirname "$0")/.."

SSH_OPTS=(-o StrictHostKeyChecking=accept-new -o ConnectTimeout=15)
if [[ -n "$CLAVE" ]]; then SSH_OPTS+=(-i "$CLAVE"); fi
HOST="${DESTINO#*@}"
HOSTS="${AQUADATA_HOSTS:-$HOST}"
if [[ ! "$HOSTS" =~ ^[A-Za-z0-9.:,_-]+$ ]]; then
  echo "AQUADATA_HOSTS solo admite nombres o IP separados por comas"
  exit 1
fi
remoto() { ssh "${SSH_OPTS[@]}" "$DESTINO" "$@"; }

instalar() {
  echo "== Compilando localmente (Java 17) =="
  rm -rf out && mkdir out
  javac --release 17 -encoding UTF-8 -d out src/lsdfms/*.java

  echo "== Preparando el servidor $HOST =="
  remoto 'sudo bash -s' <<'EOF'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
if ! command -v java >/dev/null || ! java -version 2>&1 | grep -q '"17' || ! command -v curl >/dev/null \
    || ! command -v python3 >/dev/null; then
  apt-get update -q
  apt-get install -y -q openjdk-17-jre-headless curl python3
fi
id aquadata >/dev/null 2>&1 || useradd --system --home /opt/aquadata --shell /usr/sbin/nologin aquadata
mkdir -p /opt/aquadata /var/lib/aquadata/datos /var/lib/aquadata/resultados
chown -R aquadata:aquadata /var/lib/aquadata
EOF

  echo "== Copiando la aplicacion =="
  tar czf - out web deploy/aquadata.service deploy/operacion.sh \
    | remoto 'sudo tar xzf - -C /opt/aquadata && sudo chown -R root:root /opt/aquadata && sudo chmod 755 /opt/aquadata/deploy/operacion.sh'

  echo "== Configurando el servicio =="
  {
    printf 'TOKEN_DADO=%q\nENTORNO=%q\nPUERTO=%q\nMODO=%q\nHOSTS=%q\n' "${AQUADATA_TOKEN:-}" "$ENTORNO" "$PUERTO" \
      "$MODO" "$HOSTS"
    cat <<'EOF'
set -euo pipefail
# El archivo se regenera en cada instalacion para que la direccion de escucha siempre
# corresponda al modo pedido; solo se conserva el token existente.
TOKEN_ACTUAL="$(sed -n 's/^AQUADATA_TOKEN=//p' /etc/aquadata.env 2>/dev/null || true)"
TOKEN="${TOKEN_DADO:-${TOKEN_ACTUAL:-$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')}}"
# El archivo lo leen systemd y operacion.sh: un token con otros caracteres podria romperlo.
if [[ ! "$TOKEN" =~ ^[A-Za-z0-9_-]{16,}$ ]]; then
  echo "El token de /etc/aquadata.env no cumple [A-Za-z0-9_-]{16,}; defina AQUADATA_TOKEN y reinstale"
  exit 1
fi
if [[ "$MODO" == "compartido" ]]; then ESCUCHA=127.0.0.1; OPCIONES="-Xmx384m"; BENCH=""; else ESCUCHA=0.0.0.0; OPCIONES="-XX:MaxRAMPercentage=70"; BENCH=/dev/shm/aquadata-bench; fi
(
  umask 077
  printf 'AQUADATA_DIR=/var/lib/aquadata/datos\nAQUADATA_RESULTADOS=/var/lib/aquadata/resultados\n' > /etc/aquadata.env.nuevo
  printf 'AQUADATA_HOST=%s\nAQUADATA_PORT=%s\nAQUADATA_ENTORNO="%s"\nAQUADATA_TOKEN=%s\nAQUADATA_JAVA_OPTS=%s\n' \
    "$ESCUCHA" "$PUERTO" "$ENTORNO" "$TOKEN" "$OPCIONES" >> /etc/aquadata.env.nuevo
  # En modo dedicado el benchmark de la API corre sobre una copia en memoria (tmpfs).
  if [[ -n "$BENCH" ]]; then printf 'AQUADATA_BENCH_DIR=%s\n' "$BENCH" >> /etc/aquadata.env.nuevo; fi
  # Nombres aceptados en la cabecera Host (el servidor rechaza los demas: defensa contra DNS rebinding).
  if [[ "$ESCUCHA" != "127.0.0.1" ]]; then printf 'AQUADATA_HOSTS=%s\n' "$HOSTS" >> /etc/aquadata.env.nuevo; fi
  mv /etc/aquadata.env.nuevo /etc/aquadata.env
)
[[ -z "$TOKEN_ACTUAL" ]] && echo "Token de operaciones guardado en /etc/aquadata.env (sudo cat /etc/aquadata.env)"
cp /opt/aquadata/deploy/aquadata.service /etc/systemd/system/aquadata.service
mkdir -p /etc/systemd/system/aquadata.service.d
if [[ "$MODO" == "compartido" ]]; then
  # Los servicios que ya corren en la VM tienen prioridad sobre AquaData.
  printf '[Service]\nMemoryMax=640M\nCPUQuota=50%%\nNice=15\nIOSchedulingClass=idle\n' \
    > /etc/systemd/system/aquadata.service.d/limites.conf
else
  rm -f /etc/systemd/system/aquadata.service.d/limites.conf
fi
systemctl daemon-reload
systemctl enable aquadata >/dev/null
systemctl restart aquadata
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then
  if [[ "$MODO" == "dedicado" ]]; then
    ufw allow "$PUERTO/tcp" >/dev/null
  else
    ufw delete allow "$PUERTO/tcp" >/dev/null 2>&1 || true
  fi
fi
for _ in $(seq 1 30); do
  if curl -fsS "http://127.0.0.1:$PUERTO/health" >/dev/null 2>&1; then
    # Java publica 0.0.0.0 como "*" (todas las interfaces, IPv4 e IPv6).
    if [[ "$ESCUCHA" == "0.0.0.0" ]]; then PATRON="(\*|0\.0\.0\.0|\[::\]):$PUERTO"; else PATRON="127\.0\.0\.1:$PUERTO"; fi
    if ! ss -ltn "sport = :$PUERTO" | grep -Eq "$PATRON"; then
      echo "El servicio no escucha en $ESCUCHA:$PUERTO como pide el modo $MODO; se detiene"
      ss -ltn "sport = :$PUERTO"
      systemctl stop aquadata
      exit 1
    fi
    echo "Servicio activo en $ESCUCHA:$PUERTO (modo $MODO)"
    exit 0
  fi
  sleep 1
done
journalctl -u aquadata -n 40 --no-pager
exit 1
EOF
  } | remoto 'sudo bash -s'
  if [[ "$MODO" == "compartido" ]]; then
    echo "Interfaz por tunel: ssh -L $PUERTO:127.0.0.1:$PUERTO $DESTINO  y abrir http://127.0.0.1:$PUERTO"
  else
    echo "Interfaz: http://$HOST:$PUERTO"
  fi
}

# Lectura del servicio: desde esta maquina en modo dedicado; dentro de la VM en modo compartido.
leer() {
  if [[ "$MODO" == "compartido" ]]; then
    remoto "curl -fsS http://127.0.0.1:$PUERTO$1"
  else
    curl -fsS "http://$HOST:$PUERTO$1"
  fi
}

operacion() {
  printf '%s\n' "$1" | remoto 'sudo /opt/aquadata/deploy/operacion.sh'
}

evidencia() {
  # Las operaciones de evidencia regeneran, purgan y compactan el repositorio del servidor.
  if [[ "${EVIDENCIA_CONFIRMADA:-}" != "si" ]]; then
    if [[ ! -t 0 ]]; then
      echo "La evidencia reemplaza el repositorio de $HOST; defina EVIDENCIA_CONFIRMADA=si para continuar"
      exit 1
    fi
    read -r -p "La evidencia reemplaza el repositorio de $HOST (se restaura uno nuevo al final). Continuar? [s/N] " r
    [[ "$r" == "s" || "$r" == "S" ]] || exit 1
  fi
  local salida="resultados/cloud"
  mkdir -p "$salida"
  local informe="$salida/evidencia_cloud.txt"
  {
    echo "AquaData LSDFMS - evidencia de ejecucion remota"
    echo "Fecha local : $(date '+%Y-%m-%d %H:%M:%S %z')"
    echo "Destino     : $DESTINO (puerto $PUERTO)"
    echo
    echo "== Servidor (datos leidos por SSH) =="
    remoto 'hostname; uname -srm; echo "nucleos: $(nproc)"; free -m | sed -n 1,2p; df -h /var/lib/aquadata | tail -1; java -version 2>&1 | head -1; systemctl is-active aquadata'
    echo "proveedor/region (metadata de la VM, si el proveedor la expone):"
    # DigitalOcean y Azure publican la region en su servicio de metadata.
    remoto 'curl -fsS -m 2 http://169.254.169.254/metadata/v1/region 2>/dev/null && echo \
      || curl -fsS -m 2 -H Metadata:true "http://169.254.169.254/metadata/instance/compute?api-version=2021-02-01" 2>/dev/null \
        | grep -o "\"\(location\|vmSize\|storageAccountType\)\":\"[^\"]*\"" | sort -u \
      || echo "  no disponible"'
    echo
    echo "== Servicio (modo $MODO; lecturas publicas sin token) =="
    leer /health; echo
    leer /api/config | sed -E 's/.*"entorno":(\{[^}]*\}).*/entorno: \1/'
    echo
    echo "== Operaciones ejecutadas en el servidor =="
    if [[ "$MODO" == "compartido" ]]; then
      operacion '{"tipo":"generar","archivos":4,"mb":64,"confirmar":true}'
    else
      operacion '{"tipo":"generar","archivos":8,"mb":64,"confirmar":true}'
    fi
    operacion '{"tipo":"index"}'
    operacion '{"tipo":"purgar","criterio":"estacion","valor":103,"confirmar":true}'
    operacion '{"tipo":"pack","confirmar":true}'
    operacion '{"tipo":"verificar","paso":500}'
    if [[ "$MODO" == "dedicado" ]]; then
      echo "Benchmark en el servidor (1 hilo vs N, mismo repositorio):"
      operacion "{\"tipo\":\"benchmark\",\"hilos\":\"1,2,$(remoto nproc)\",\"repeticiones\":3,\"confirmar\":true}"
    fi
    leer /api/estado | sed -E 's/.*"repositorio":(\{[^}]*\}).*/repositorio: \1/'
    echo
  } | tee "$informe"

  echo "== E2E completa en el servidor ==" | tee -a "$informe"
  local java_opts="" archivos="${E2E_ARCHIVOS:-5}" mb="${E2E_MB:-64}" hilos
  hilos="$(remoto nproc)"
  if [[ "$MODO" == "compartido" ]]; then
    java_opts="-Xmx384m"
    hilos=2
    archivos="${E2E_ARCHIVOS:-4}"
    mb="${E2E_MB:-16}"
  fi
  remoto "cd /opt/aquadata && sudo -u aquadata nice -n 15 ionice -c3 java $java_opts -cp out lsdfms.Main e2e --dir /var/lib/aquadata/datos_e2e \
    --archivos $archivos --mb $mb --hilos $hilos --salida /var/lib/aquadata/resultados/e2e_aquadata.txt > /dev/null; \
    echo \"codigo de salida: \$?\"" | tee -a "$informe"
  remoto 'sudo cat /var/lib/aquadata/resultados/e2e_aquadata.txt' > "$salida/e2e_aquadata_cloud.txt"
  remoto 'sudo cat /var/lib/aquadata/resultados/historial.jsonl' > "$salida/historial_cloud.jsonl"
  remoto 'sudo cat /var/lib/aquadata/resultados/benchmark.csv 2>/dev/null' > "$salida/benchmark_cloud.csv" || rm -f "$salida/benchmark_cloud.csv"
  if [[ "$MODO" == "dedicado" ]]; then
    # El benchmark de la API ya corrio sobre una copia en tmpfs. Como contraste se mide lo mismo
    # en el disco administrado de la VM, donde la escritura sincronizada limita el speedup.
    echo "== Benchmark con los datos en el disco de la VM (contraste) ==" | tee -a "$informe"
    # Mismo dataset que el benchmark en tmpfs: copia del repositorio despues de PACK (la copia solo lee).
    remoto 'set -euo pipefail
      cd /opt/aquadata
      D="$(sudo -u aquadata mktemp -d /var/lib/aquadata/bench_disco.XXXXXX)"
      CSV="$(sudo -u aquadata mktemp /var/lib/aquadata/bench_disco.XXXXXX.csv)"
      trap "sudo rm -rf \"$D\" \"$CSV\"" EXIT
      sudo -u aquadata cp /var/lib/aquadata/datos/F*.dat /var/lib/aquadata/datos/metadata.cat "$D"/
      sudo -u aquadata java -cp out lsdfms.Main benchmark --dir "$D" --hilos "1,2,$(nproc)" --repeticiones 3 \
        --csv "$CSV" | grep -E "HILOS|^  [0-9]+ +\||Equivalencia"
      cat "$CSV"' > "$salida/benchmark_cloud_disco.log"
    grep -v '^hilos,\|^[0-9]*,' "$salida/benchmark_cloud_disco.log" | tee -a "$informe"
    grep '^hilos,\|^[0-9]*,' "$salida/benchmark_cloud_disco.log" > "$salida/benchmark_cloud_disco.csv"
    rm -f "$salida/benchmark_cloud_disco.log"
  fi
  # La evidencia deja la estacion 103 purgada; se restaura un repositorio completo para la interfaz.
  echo "== Repositorio de trabajo restaurado ==" | tee -a "$informe"
  if [[ "$MODO" == "compartido" ]]; then
    operacion '{"tipo":"generar","archivos":4,"mb":64,"confirmar":true}' | tee -a "$informe"
  else
    operacion '{"tipo":"generar","archivos":8,"mb":64,"confirmar":true}' | tee -a "$informe"
  fi
  operacion '{"tipo":"index"}' | tee -a "$informe"
  grep -E '^RESULTADO' "$salida/e2e_aquadata_cloud.txt" | tee -a "$informe"
  rm -f "$salida/sha256.txt"
  # En modo compartido no hay benchmark: sin nullglob, ./*.csv sin coincidencias aborta el script.
  (
    cd "$salida"
    shopt -s nullglob
    sha256sum e2e_aquadata_cloud.txt evidencia_cloud.txt historial_cloud.jsonl ./*.csv
  ) | tee "$salida/sha256.txt"
}

case "$ACCION" in
  instalar) instalar ;;
  evidencia) evidencia ;;
  *) echo "Accion desconocida: $ACCION (use instalar o evidencia)"; exit 1 ;;
esac
