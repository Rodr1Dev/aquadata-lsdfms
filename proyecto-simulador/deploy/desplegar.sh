#!/usr/bin/env bash
# Despliegue de AquaData LSDFMS en un servidor virtual Linux (Ubuntu/Debian) por SSH,
# y recoleccion de evidencia de ejecucion remota.
#
#   deploy/desplegar.sh instalar  usuario@host [clave_ssh]
#   deploy/desplegar.sh evidencia usuario@host [clave_ssh]
#
# Variables opcionales:
#   AQUADATA_TOKEN    token de operaciones (si falta, se genera uno en el servidor la primera vez)
#   AQUADATA_ENTORNO  texto que la interfaz muestra como entorno (p. ej. "DigitalOcean, NYC3, 2 vCPU")
#   AQUADATA_PORT     puerto publico (8080 por defecto)
#   E2E_ARCHIVOS / E2E_MB   tamano de la E2E remota (5 x 64 MB por defecto)
#
# Se ejecuta desde la carpeta proyecto-simulador (Git Bash en Windows, o Linux/macOS).
set -euo pipefail

ACCION="${1:-}"
DESTINO="${2:-}"
CLAVE="${3:-}"
PUERTO="${AQUADATA_PORT:-8080}"
if [[ -z "$ACCION" || -z "$DESTINO" ]]; then
  sed -n '4,13p' "$0"
  exit 1
fi
cd "$(dirname "$0")/.."

SSH_OPTS=(-o StrictHostKeyChecking=accept-new -o ConnectTimeout=15)
if [[ -n "$CLAVE" ]]; then SSH_OPTS+=(-i "$CLAVE"); fi
HOST="${DESTINO#*@}"
remoto() { ssh "${SSH_OPTS[@]}" "$DESTINO" "$@"; }

instalar() {
  echo "== Compilando localmente (Java 17) =="
  rm -rf out && mkdir out
  javac --release 17 -encoding UTF-8 -d out src/lsdfms/*.java

  echo "== Preparando el servidor $HOST =="
  remoto 'sudo bash -s' <<'EOF'
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive
if ! command -v java >/dev/null || ! java -version 2>&1 | grep -q '"17'; then
  apt-get update -q
  apt-get install -y -q openjdk-17-jre-headless curl
fi
id aquadata >/dev/null 2>&1 || useradd --system --home /opt/aquadata --shell /usr/sbin/nologin aquadata
mkdir -p /opt/aquadata /var/lib/aquadata/datos /var/lib/aquadata/resultados
chown -R aquadata:aquadata /var/lib/aquadata
EOF

  echo "== Copiando la aplicacion =="
  tar czf - out web deploy/aquadata.service | remoto 'sudo tar xzf - -C /opt/aquadata && sudo chown -R root:root /opt/aquadata'

  echo "== Configurando el servicio =="
  remoto "sudo AQUADATA_TOKEN='${AQUADATA_TOKEN:-}' AQUADATA_ENTORNO='${AQUADATA_ENTORNO:-VM cloud}' PUERTO='$PUERTO' bash -s" <<'EOF'
set -euo pipefail
if [[ ! -f /etc/aquadata.env ]]; then
  TOKEN="${AQUADATA_TOKEN:-$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')}"
  cat > /etc/aquadata.env <<ENV
AQUADATA_DIR=/var/lib/aquadata/datos
AQUADATA_RESULTADOS=/var/lib/aquadata/resultados
AQUADATA_HOST=0.0.0.0
AQUADATA_PORT=$PUERTO
AQUADATA_ENTORNO=$AQUADATA_ENTORNO
AQUADATA_TOKEN=$TOKEN
ENV
  chmod 600 /etc/aquadata.env
  echo "Token de operaciones generado y guardado en /etc/aquadata.env (sudo cat /etc/aquadata.env)"
fi
cp /opt/aquadata/deploy/aquadata.service /etc/systemd/system/aquadata.service
systemctl daemon-reload
systemctl enable aquadata >/dev/null
systemctl restart aquadata
if command -v ufw >/dev/null && ufw status | grep -q "Status: active"; then ufw allow "$PUERTO/tcp" >/dev/null; fi
for i in $(seq 1 30); do
  if curl -fsS "http://127.0.0.1:$PUERTO/health" >/dev/null 2>&1; then echo "Servicio activo"; exit 0; fi
  sleep 1
done
journalctl -u aquadata -n 40 --no-pager
exit 1
EOF
  echo "Interfaz: http://$HOST:$PUERTO"
}

esperar_operacion() {
  local estado
  for _ in $(seq 1 1200); do
    estado="$(curl -fsS "http://$HOST:$PUERTO/api/operacion")"
    if [[ "$estado" == *'"activa":false'* ]]; then
      echo "$estado" | sed -E 's/.*"tipo":"([A-Z]+)","estado":"([A-Z]+)".*"resumen":("[^"]*"|null).*/  \1 \2 \3/'
      [[ "$estado" == *'"estado":"COMPLETADO"'* ]] && return 0 || return 1
    fi
    sleep 1
  done
  return 1
}

operacion() {
  local token="$1" cuerpo="$2"
  curl -fsS -X POST "http://$HOST:$PUERTO/api/operaciones" -H 'Content-Type: application/json' \
    -H "X-AquaData-Token: $token" -d "$cuerpo" >/dev/null
  esperar_operacion
}

evidencia() {
  local salida="resultados/cloud"
  mkdir -p "$salida"
  local informe="$salida/evidencia_cloud.txt"
  local token
  token="${AQUADATA_TOKEN:-$(remoto "sudo sed -n 's/^AQUADATA_TOKEN=//p' /etc/aquadata.env")}"
  {
    echo "AquaData LSDFMS - evidencia de ejecucion remota"
    echo "Fecha local : $(date '+%Y-%m-%d %H:%M:%S %z')"
    echo "Destino     : $DESTINO (puerto $PUERTO)"
    echo
    echo "== Servidor (datos leidos por SSH) =="
    remoto 'hostname; uname -srm; echo "nucleos: $(nproc)"; free -m | sed -n 1,2p; df -h /var/lib/aquadata | tail -1; java -version 2>&1 | head -1; systemctl is-active aquadata'
    echo "proveedor/region (metadata de la VM, si el proveedor la expone):"
    remoto 'curl -fsS -m 2 http://169.254.169.254/metadata/v1/region 2>/dev/null && echo || echo "  no disponible"'
    echo
    echo "== Salud del servicio vista desde esta maquina =="
    curl -fsS "http://$HOST:$PUERTO/health"; echo
    curl -fsS "http://$HOST:$PUERTO/api/config" | sed -E 's/.*"entorno":(\{[^}]*\}).*/entorno: \1/'
    echo
    echo "== Operaciones INDEX y PACK ejecutadas en el servidor por la API =="
    operacion "$token" '{"tipo":"generar","archivos":8,"mb":64,"confirmar":true}'
    operacion "$token" '{"tipo":"index"}'
    operacion "$token" '{"tipo":"purgar","criterio":"estacion","valor":103,"confirmar":true}'
    operacion "$token" '{"tipo":"pack","confirmar":true}'
    operacion "$token" '{"tipo":"verificar","paso":500}'
    curl -fsS "http://$HOST:$PUERTO/api/estado" | sed -E 's/.*"repositorio":(\{[^}]*\}).*/repositorio: \1/'
    echo
  } | tee "$informe"

  echo "== E2E completa en el servidor =="
  remoto "cd /opt/aquadata && sudo -u aquadata java -cp out lsdfms.Main e2e --dir /var/lib/aquadata/datos_e2e \
    --archivos ${E2E_ARCHIVOS:-5} --mb ${E2E_MB:-64} --salida /var/lib/aquadata/resultados/e2e_aquadata.txt > /dev/null; \
    echo \"codigo de salida: \$?\"" | tee -a "$informe"
  remoto 'sudo cat /var/lib/aquadata/resultados/e2e_aquadata.txt' > "$salida/e2e_aquadata_cloud.txt"
  remoto 'sudo cat /var/lib/aquadata/resultados/historial.jsonl' > "$salida/historial_cloud.jsonl"
  grep -E '^RESULTADO' "$salida/e2e_aquadata_cloud.txt" | tee -a "$informe"
  sha256sum "$salida"/*.txt "$salida"/*.jsonl | tee "$salida/sha256.txt"
}

case "$ACCION" in
  instalar) instalar ;;
  evidencia) evidencia ;;
  *) echo "Accion desconocida: $ACCION (use instalar o evidencia)"; exit 1 ;;
esac
