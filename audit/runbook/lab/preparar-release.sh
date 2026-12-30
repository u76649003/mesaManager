#!/usr/bin/env bash
# Monta la carpeta de migraciones ensayada (lo que debe haber en supabase/migrations de main el día de la ventana).
#   plan A: main 64b2406 (con #30, #35, #37, #42, #43, #49 y #50).
#   plan B: lo anterior + #54 (20261230010000) + #55 (20261230020000), tomadas de sus ramas si aún no están en main.
# Uso: bash audit/runbook/lab/preparar-release.sh <carpeta-destino> [A|B]
set -euo pipefail
OUT=${1:?}; PLAN_ID=${2:-B}; mkdir -p "$OUT"; rm -f "$OUT"/*.sql
MAIN=${MAIN_REF:-origin/main}
R54=${R54_REF:-origin/u76649003/and006-b-commitments}
R55=${R55_REF:-origin/u76649003/and006-b-mesas-tenant}
for f in $(git ls-tree --name-only $MAIN supabase/migrations/); do git show "$MAIN:$f" > "$OUT/$(basename $f)"; done
take(){ [ -f "$OUT/$2" ] || git show "$1:supabase/migrations/$2" > "$OUT/$2"; }
if [ "$PLAN_ID" = B ]; then
  take $R54 20261230010000_reservation_commitments.sql
  take $R55 20261230020000_ui_create_reservation_tables.sql
  echo "release B: $(ls "$OUT" | wc -l) migraciones (main $(git rev-parse --short $MAIN), #54 $(git rev-parse --short $R54), #55 $(git rev-parse --short $R55))"
else
  echo "release A: $(ls "$OUT" | wc -l) migraciones (main $(git rev-parse --short $MAIN))"
fi
