#!/usr/bin/env bash
# Reconstruye en la pila LOCAL de ensayo el esquema del remoto antes de la ventana:
# migraciones de main hasta 20261211000000 (sin 20260831000000) + 00_emular_remoto.sql
# (assigned_tables, grants clásicos amplios, historial de 8 versiones).
# Uso: SUPA_WORKDIR=<workdir de la pila> VENTANA_DB_URL=<url local> bash audit/runbook/lab/emular-remoto.sh [ref]
set -euo pipefail
W=${SUPA_WORKDIR:?}; REF=${1:-origin/main}; HERE=$(cd "$(dirname "$0")" && pwd)
case "${VENTANA_DB_URL:?}" in *@127.0.0.1:*|*@localhost:*) ;; *) echo "solo BD local"; exit 2;; esac
PSQL="psql -X -q -d $VENTANA_DB_URL -v ON_ERROR_STOP=1"
rm -f "$W/supabase/migrations/"*.sql
supabase db reset --workdir "$W" >/dev/null 2>&1
for f in $(git ls-tree --name-only "$REF" supabase/migrations/ | sort); do
  v=$(basename "$f" | cut -d_ -f1); [ "$v" -gt 20261211000000 ] && continue; [ "$v" = 20260831000000 ] && continue
  git show "$REF:$f" | $PSQL >/dev/null
done
$PSQL -f "$HERE/00_emular_remoto.sql" >/dev/null
echo "base remota emulada: $($PSQL -tAc "select count(*) from supabase_migrations.schema_migrations") versiones registradas"
