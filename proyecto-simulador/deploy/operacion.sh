#!/usr/bin/env bash
# Se ejecuta EN la VM (sudo). Lanza una operacion de AquaData contra 127.0.0.1 con el
# token de /etc/aquadata.env y espera su resultado. El cuerpo JSON llega por stdin.
#   echo '{"tipo":"index"}' | sudo /opt/aquadata/deploy/operacion.sh
set -euo pipefail
set -a
# shellcheck disable=SC1091
source /etc/aquadata.env
set +a
BASE="http://127.0.0.1:${AQUADATA_PORT:-8080}"

curl -fsS -X POST "$BASE/api/operaciones" -H 'Content-Type: application/json' \
  -H "X-AquaData-Token: $AQUADATA_TOKEN" --data-binary @- >/dev/null

for _ in $(seq 1 1800); do
  estado="$(curl -fsS "$BASE/api/operacion")"
  if [[ "$estado" == *'"activa":false'* ]]; then
    tipo="$(sed -E 's/.*"detalle":\{"id":"[^"]*","tipo":"([A-Z]+)".*/\1/' <<<"$estado")"
    resultado="$(sed -E 's/.*"tipo":"[A-Z]+","estado":"([A-Z]+)".*/\1/' <<<"$estado")"
    resumen="$(sed -E 's/.*"resumen":("[^"]*"|null).*/\1/' <<<"$estado")"
    echo "  $tipo $resultado $resumen"
    [[ "$resultado" == "COMPLETADO" ]]
    exit
  fi
  sleep 1
done
echo "  la operacion no termino en 30 minutos"
exit 1
