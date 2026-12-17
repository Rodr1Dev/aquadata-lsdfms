#!/usr/bin/env bash
# Prueba de escala: genera un repositorio grande y ejecuta el ciclo completo sobre el.
#   deploy/escala.sh <carpeta> <archivos> <mb_por_archivo> [salida]
# Se ejecuta desde proyecto-simulador con las clases ya compiladas en out/. La carpeta se borra al final.
set -euo pipefail
DIR="$1"
ARCHIVOS="$2"
MB="$3"
SALIDA="${4:-resultados/escala.txt}"
J=(java -Dsun.stdout.encoding=UTF-8 -Dsun.stderr.encoding=UTF-8 -cp out lsdfms.Main)

paso() {
  local nombre="$1"
  shift
  local t0=$SECONDS
  echo "== $nombre =="
  "$@" 2>&1 | grep -vE '^\s+\[(gen|index|purga|pack|verif|indice)-?[a-z0-9-]*\]' || return 1
  echo "   ($((SECONDS - t0)) s)"
}

{
  echo "AquaData LSDFMS - prueba de escala"
  echo "Fecha   : $(date '+%Y-%m-%d %H:%M:%S %z')"
  echo "Equipo  : $(uname -sm), $(java -version 2>&1 | head -1)"
  echo "Escenario: $ARCHIVOS archivos x $MB MB, carpeta $DIR"
  echo
  paso "GENERAR" "${J[@]}" generar --dir "$DIR" --archivos "$ARCHIVOS" --mb "$MB"
  paso "INDEX" "${J[@]}" index --dir "$DIR"
  paso "META" "${J[@]}" meta --dir "$DIR"
  paso "BUSCAR por id" "${J[@]}" buscar --dir "$DIR" --id 100000000013
  paso "BUSCAR por estacion" "${J[@]}" buscar --dir "$DIR" --campo estacion --clave 107 --max 2
  paso "VERIFICAR" "${J[@]}" verificar --dir "$DIR" --paso 20000
  paso "PURGAR estacion 103 (con reindexacion)" "${J[@]}" purgar --dir "$DIR" --estacion 103
  paso "VERIFICAR antes de PACK" "${J[@]}" verificar --dir "$DIR" --paso 20000
  paso "PACK (con reindexacion)" "${J[@]}" pack --dir "$DIR"
  paso "VERIFICAR despues de PACK" "${J[@]}" verificar --dir "$DIR" --paso 20000
  echo "RESULTADO: COMPLETADO"
} | tee "$SALIDA"
rm -rf "$DIR"
