#!/usr/bin/env bash
# Monta la carpeta de migraciones ensayada: supabase/migrations de main, sin ramas ni copias.
#   plan A: main 64b2406 (con #30, #35, #37, #42, #43, #49 y #50); MAIN_REF=64b2406.
#   plan B: main con #54, #55, #62, #63 y #77 (20261230050000). Para si falta alguna migración del plan B.
# Uso: [MAIN_REF=<sha>] bash audit/runbook/lab/preparar-release.sh <carpeta-destino> [A|B]
set -euo pipefail
OUT=${1:?}; PLAN_ID=${2:-B}; mkdir -p "$OUT"; rm -f "$OUT"/*.sql
MAIN=${MAIN_REF:-origin/main}
for f in $(git ls-tree --name-only $MAIN supabase/migrations/); do git show "$MAIN:$f" > "$OUT/$(basename $f)"; done
if [ "$PLAN_ID" = B ]; then
  for v in 20261230010000_reservation_commitments 20261230020000_ui_create_reservation_tables \
           20261230030000_ui_settings_write_rpcs 20261230040000_revoke_authenticated_writes \
           20261230050000_ui_delete_waiter_inactive; do
    [ -f "$OUT/$v.sql" ] || { echo "falta $v.sql en $MAIN: el plan B exige #54, #55, #62, #63 y #77 integradas" >&2; exit 3; }
  done
fi
echo "release $PLAN_ID: $(ls "$OUT" | wc -l) migraciones de main $(git rev-parse $MAIN)"
