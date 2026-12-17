#!/usr/bin/env bash
# Se ejecuta EN la VM (sudo). Lanza una operacion de AquaData contra 127.0.0.1 con el
# token de /etc/aquadata.env y espera su resultado. El cuerpo JSON llega por stdin.
#   echo '{"tipo":"index"}' | sudo /opt/aquadata/deploy/operacion.sh
set -euo pipefail

# Solo se leen las dos claves necesarias; el archivo no se ejecuta con source.
leer_clave() { sed -n "s/^$1=//p" /etc/aquadata.env | tail -1; }
PUERTO="$(leer_clave AQUADATA_PORT)"
TOKEN="$(leer_clave AQUADATA_TOKEN)"
PUERTO="${PUERTO:-8080}"
if [[ ! "$PUERTO" =~ ^[0-9]+$ ]] || [[ ! "$TOKEN" =~ ^[A-Za-z0-9_-]{16,}$ ]]; then
  echo "  /etc/aquadata.env: AQUADATA_PORT o AQUADATA_TOKEN con formato invalido"
  exit 1
fi
BASE="http://127.0.0.1:$PUERTO"

CUERPO="$(mktemp)"
trap 'rm -f "$CUERPO"' EXIT
cat > "$CUERPO"
# El token va en la configuracion que curl lee de stdin, no en sus argumentos (visibles en ps).
printf 'header = "X-AquaData-Token: %s"\n' "$TOKEN" \
  | curl -fsS -K - -X POST "$BASE/api/operaciones" -H 'Content-Type: application/json' \
      --data-binary "@$CUERPO" >/dev/null

for _ in $(seq 1 1800); do
  estado="$(curl -fsS "$BASE/api/operacion")"
  linea="$(python3 -c '
import json, sys
e = json.load(sys.stdin)
d = e.get("detalle") or {}
print("activa" if e.get("activa") else "%s %s %s" % (d.get("tipo"), d.get("estado"), json.dumps(d.get("resumen"), ensure_ascii=False)))
' <<<"$estado")"
  if [[ "$linea" != "activa" ]]; then
    echo "  $linea"
    [[ "$linea" == *" COMPLETADO "* ]]
    exit
  fi
  sleep 1
done
echo "  la operacion no termino en 30 minutos"
exit 1
