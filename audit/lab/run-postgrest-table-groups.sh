#!/usr/bin/env bash
# QA de PR #35 con PostgREST y GoTrue reales en una pila Supabase local propia.
# Requisitos: pila levantada con `supabase start --workdir <W>` (project_id y puertos
# propios, migraciones vacías) y psql/node en PATH. Las claves y la contraseña se
# leen o generan en memoria; no se escriben en ningún fichero.
# Uso: SUPA_WORKDIR=<W> bash audit/lab/run-postgrest-table-groups.sh > audit/lab/run-postgrest-table-groups.log
set -u
W=${SUPA_WORKDIR:?ruta de --workdir de la pila}
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(API_URL|ANON_KEY|DB_URL)=')"
export SUPA_URL=$API_URL ANON_KEY
export QA_PASS=$(node -e "console.log(require('crypto').randomBytes(12).toString('hex'))")
PSQL="psql -X -q -d $DB_URL -v ON_ERROR_STOP=1"
M=supabase/migrations/20261229020000_table_groups_write_grants.sql
R=supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql
JS=audit/lab/postgrest-table-groups.mjs
acl(){ $PSQL -tAc "select string_agg(c.relname||':'||coalesce(c.relacl::text,'-'),' ' order by c.relname) from pg_class c where c.oid in ('public.table_groups'::regclass,'public.table_group_members'::regclass)"; }
step(){ echo; echo "## $*"; }

echo "# Pila: $($PSQL -tAc "select current_setting('server_version')") · API ${API_URL} · $(date -u +%FT%TZ)"
echo "# PostgREST: $(curl -s -o /dev/null -w '%{http_code}' "$API_URL/rest/v1/" -H "apikey: $ANON_KEY") en /rest/v1/ (anon)"
if [ "$($PSQL -tAc "select to_regclass('public.tenants') is not null")" = t ]; then echo "La base no está limpia (public.tenants existe): reiníciala con supabase db reset --workdir"; exit 2; fi

step "0. Migraciones del repo 01-24 + #30 con psql"
for f in $(ls supabase/migrations/*.sql | grep -v 20261229020000); do
  $PSQL -f "$f" >/dev/null 2>&1 || { echo "FALLO $f"; $PSQL -f "$f" 2>&1 | grep ERROR | head -3; exit 1; }; echo "  aplicada $(basename $f)"; done
$PSQL -c "NOTIFY pgrst, 'reload schema'"; sleep 2
echo "  ACL: $(acl)"

step "1. Usuarios reales en GoTrue (signup) y datos ficticios"
IDS=$(node $JS signup) || exit 1
oa=$(node -e "console.log(JSON.parse(process.argv[1])['owner-a@example.test'])" "$IDS")
wa=$(node -e "console.log(JSON.parse(process.argv[1])['waiter-a@example.test'])" "$IDS")
ob=$(node -e "console.log(JSON.parse(process.argv[1])['owner-b@example.test'])" "$IDS")
export FX_JSON=$(PGOPTIONS="-c qa.oa=$oa -c qa.wa=$wa -c qa.ob=$ob" $PSQL -tA -f audit/lab/postgrest-table-groups-seed.sql | tail -1)
echo "  3 usuarios (owner-a, waiter-a, owner-b @example.test), 2 restaurantes, 6 mesas, 3 grupos"

step "2. Antes de #35 (HTTP)"; node $JS pre
step "3. Aplicar #35"; $PSQL -1 -f $M 2>&1 | grep -E "ERROR" ; sleep 1; echo "  ACL: $(acl)"; node $JS post
step "4. Reaplicar #35 (idempotencia)"; $PSQL -1 -f $M 2>&1 | grep -E "ERROR"; echo "  ACL: $(acl)"; node $JS post
step "5. Revertir #35"; $PSQL -1 -f $R 2>&1 | grep -E "ERROR"; sleep 1; echo "  ACL: $(acl)"; node $JS pre
step "6. Aplicar de nuevo"; $PSQL -1 -f $M 2>&1 | grep -E "ERROR"; sleep 1; echo "  ACL: $(acl)"; node $JS post

step "7. Suites SQL en la misma base Supabase (con #35 aplicada)"
for t in table_groups_grants tenant_isolation web_form_read service_read table_status ui_settings; do
  out=$($PSQL -f supabase/tests/$t.sql 2>&1); rc=$?
  echo "  $t: exit $rc, PASS=$(grep -c PASS <<<"$out")$(grep -m1 -E 'FAIL|ERROR' <<<"$out" | sed 's/^/ -> /')"; done
echo; echo "FIN"
