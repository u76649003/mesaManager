#!/usr/bin/env bash
# Laboratorio de 20261229020000 sobre un PostgreSQL local en loopback (sin Docker).
# Uso: PGPORT=58994 bash audit/lab/run-table-groups-grants.sh > audit/lab/run-table-groups-grants.log
set -u
P="psql -X -h 127.0.0.1 -p ${PGPORT:-58994} -U postgres"
M=supabase/migrations/20261229020000_table_groups_write_grants.sql
R=supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql
PR21=${PR21:-$TEMP/p025_pr21_20261218.sql}
PR32=${PR32:-$TEMP/p025_pr32_20261229010000.sql}

build() { # build <db> <ficheros...>
  local db=$1; shift
  $P -qc "drop database if exists $db" -c "create database $db" >/dev/null 2>&1
  for f in audit/lab/bootstrap.sql audit/lab/bootstrap_supabase_defaults.sql "$@"; do
    $P -d $db -v ON_ERROR_STOP=1 -q -f "$f" >/dev/null 2>&1 || { echo "FALLO al aplicar $f"; return 1; }
  done
}
acl()   { $P -d $1 -tAc "select string_agg(c.relname||':'||coalesce(c.relacl::text,'-'),' ' order by c.relname) from pg_class c where c.oid in ('public.table_groups'::regclass,'public.table_group_members'::regclass)"; }
aclmd5(){ $P -d $1 -tAc "select md5(string_agg(x, ',' order by x)) from (select c.oid::regclass::text||'='||coalesce(c.relacl::text,'-') x from pg_class c where c.relnamespace='public'::regnamespace and c.relkind in ('r','S','v','m')) s"; }
fails() { $P -d $1 -v report=on -f supabase/tests/table_groups_grants.sql 2>&1 | grep -oE "FAIL G[0-9]+" | tr '\n' ' '; echo; }
strict(){ local out; out=$($P -d $1 -v ON_ERROR_STOP=1 -f supabase/tests/$2.sql 2>&1); local rc=$?
          echo "$2: exit $rc, PASS=$(grep -c 'PASS' <<<"$out")$(grep -m1 -E 'FAIL|ERROR' <<<"$out" | sed 's/^/ -> /')"; }
apply() { $P -d $1 -v ON_ERROR_STOP=1 -1 -q -f $2 2>&1 | grep -vE "already exists, skipping" ; }
BASE=$(ls supabase/migrations/*.sql | grep -v 20261229020000)

echo "### [a] Rama: origin/main 01-24 + 20261229000000 (#30). Fecha: $(date -u +%FT%TZ)"
build a $BASE || exit 1
echo "ACL previa: $(acl a)"; PRE=$(aclmd5 a); echo "md5 ACL public previa: $PRE"
echo "1. Antes de la migración (modo informe), FAIL: $(fails a)"
echo "2. Aplicar"; apply a $M; echo "   ACL: $(acl a)"; echo "   md5 ACL public: $(aclmd5 a)"; strict a table_groups_grants
echo "3. Reaplicar"; apply a $M; POST=$(aclmd5 a); echo "   md5 ACL public: $POST"; echo "   instantánea: $($P -d a -tAc "select string_agg(tbl::text||' '||privilege||' had_before='||had_before, '; ') from app_private.group_grants_20261229_snapshot")"
echo "4. Revertir"; apply a $R; echo "   ACL: $(acl a)"; echo "   md5 ACL public: $(aclmd5 a) (previa $PRE, iguales: $([ "$(aclmd5 a)" = "$PRE" ] && echo sí || echo NO))"; echo "   FAIL tras revertir: $(fails a)"
echo "5. Revertir de nuevo (sin instantánea)"; $P -d a -1 -f $R 2>&1 | grep -E "NOTICE|ERROR"
echo "6. Aplicar de nuevo"; apply a $M; echo "   md5 ACL public: $(aclmd5 a) (tras 1.ª aplicación $POST, iguales: $([ "$(aclmd5 a)" = "$POST" ] && echo sí || echo NO))"
echo "7. Suites con la migración aplicada"
for t in table_groups_grants tenant_isolation service_read table_status web_form_read ui_settings; do echo "   $(strict a $t)"; done
echo "   security_fingerprint: $($P -d a -tA -f supabase/tests/security_fingerprint.sql 2>&1 | tr '\n' ' ')"

echo; echo "### [b] Apilada con #32: 01-24 + #30 + 20261229010000 (#32) + 20261229020000"
if [ -f "$PR32" ]; then build b $BASE "$PR32" $M && for t in table_groups_grants tenant_isolation web_form_read table_status; do echo "   $(strict b $t)"; done
  $P -d b -tAc "select 'ui_create_reservation reemplazado por #32: '||(pg_get_functiondef('public.ui_create_reservation(jsonb)'::regprocedure) like '%invalid_duration%')"
  out=$($P -d b -v ON_ERROR_STOP=1 -f "${PR32T:-$TEMP/p025_pr32_reservation_overlap.sql}" 2>&1); echo "   reservation_overlap (#32): exit $?, PASS=$(grep -c PASS <<<"$out")"; fi

echo; echo "### [c] Con #21: 01-24 + #21 (20261218000000) + #30 + 20261229020000"
if [ -f "$PR21" ]; then
  build c $(for f in $BASE; do echo $f; [ "$(basename $f)" = 20261217010000_ui_tenant_settings_partial.sql ] && echo $PR21; done) $M || true
  echo "   $(strict c table_groups_grants)"; echo "   FAIL (modo informe): $(fails c)"
  for t in web_form_read service_read; do echo "   $(strict c $t)"; done
fi

echo; echo "### [d] ACL tipo remoto: GRANT ALL clásico a authenticated antes de la migración"
build d $BASE || exit 1
$P -d d -qc "GRANT SELECT, INSERT, UPDATE, DELETE ON public.table_groups, public.table_group_members TO authenticated"
PRE=$(aclmd5 d); echo "   ACL previa: $(acl d)"
apply d $M; echo "   tras aplicar: $(acl d); md5 iguales: $([ "$(aclmd5 d)" = "$PRE" ] && echo sí || echo NO)"
echo "   instantánea: $($P -d d -tAc "select string_agg(tbl::text||' '||privilege||' had_before='||had_before, '; ') from app_private.group_grants_20261229_snapshot")"
apply d $R; echo "   tras revertir: $(acl d); md5 iguales a la previa: $([ "$(aclmd5 d)" = "$PRE" ] && echo sí || echo NO)"
echo "FIN"
