#!/usr/bin/env bash
# Hook de ensayo: ejecuta las suites SQL de la release contra la BD local tras un paso.
# Uso (lo llama ventana.sh --after-step-hook): bash audit/runbook/lab/suites-hook.sh <paso>
# Requiere VENTANA_DB_URL (local) y SUITES_DIR (carpeta con los .sql de supabase/tests de la release).
set -u
line=""
for f in "${SUITES_DIR:?}"/*.sql; do n=$(basename "$f" .sql); [ "$n" = security_fingerprint ] && continue
  if out=$(psql -X -q -d "$VENTANA_DB_URL" -v ON_ERROR_STOP=1 -f "$f" 2>&1); then line+="$n=OK($(grep -c PASS <<<"$out")) "
  else line+="$n=FALLA[$(grep -m1 -oE '(FAIL [^:]{0,60}|ERROR: .{0,60})' <<<"$out" | head -1)] "; fi
done
echo "suites tras $1: $line"
