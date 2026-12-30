#!/usr/bin/env bash
# suites-rama.sh <git-ref> [migración-extra-ref:ruta ...]
# Construye una base limpia con las migraciones de <git-ref> (supabase db reset en la pila
# local SUPA_WORKDIR) y ejecuta todas las suites supabase/tests/*.sql de esa misma ref.
set -u
REF=${1:?ref}; shift; W=${SUPA_WORKDIR:?}
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(DB_URL)=')"
T=$(mktemp -d); rm -f "$W/supabase/migrations/"*.sql
for f in $(git ls-tree --name-only "$REF" supabase/migrations/); do git show "$REF:$f" > "$W/$f"; done
for x in "$@"; do git show "$x" > "$W/supabase/migrations/$(basename "${x#*:}")"; done
echo "# $REF ($(git rev-parse --short "$REF")) · $(ls "$W/supabase/migrations" | wc -l) migraciones · última $(ls "$W/supabase/migrations" | tail -1)"
t0=$(date +%s); if supabase db reset --workdir "$W" > "$T/reset.out" 2>&1; then echo "  db reset OK en $(( $(date +%s)-t0 )) s"; else echo "  db reset FALLA"; grep -iE 'error|failed' "$T/reset.out" | head -5; exit 1; fi
for f in $(git ls-tree --name-only "$REF" supabase/tests/ | grep -v security_fingerprint); do
  git show "$REF:$f" > "$T/t.sql"; n=$(basename $f .sql)
  if out=$(psql -X -q -d "$DB_URL" -v ON_ERROR_STOP=1 -f "$T/t.sql" 2>&1); then echo "  $n: OK ($(grep -c 'PASS' <<<"$out") PASS)"
  else echo "  $n: FALLA · $(grep -m1 -oE '(FAIL [^\n]{0,90}|ERROR: .{0,110})' <<<"$out" | head -1)"; fi
done
rm -rf "$T"; rm -f "$W/supabase/migrations/"*.sql
