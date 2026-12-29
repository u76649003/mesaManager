#!/usr/bin/env bash
# Laboratorio SQL de 20261229030000 en un PostgreSQL local en loopback (sin Docker).
# Uso: PGPORT=58995 bash audit/lab/run-service-role-grants.sh > audit/lab/run-service-role-grants.log
set -u
P="psql -X -h 127.0.0.1 -p ${PGPORT:-58995} -U postgres"
M=supabase/migrations/20261229030000_service_role_grants.sql
R=supabase/rollbacks/20261229030000_service_role_grants.down.sql
build(){ local db=$1; shift; $P -qc "drop database if exists $db" -c "create database $db" >/dev/null 2>&1
  for f in audit/lab/bootstrap.sql audit/lab/bootstrap_supabase_defaults.sql "$@"; do
    $P -d $db -v ON_ERROR_STOP=1 -q -f "$f" >/dev/null 2>&1 || { echo "FALLO $f"; return 1; }; done; }
# Huella de ACL de tablas, secuencias y privilegios por defecto de public, por rol.
fp(){ $P -d $1 -tAc "select md5(string_agg(x, ',' order by x)) from (
  select c.oid::regclass::text||'='||coalesce(c.relacl::text,'-') x from pg_class c where c.relnamespace='public'::regnamespace and c.relkind in ('r','p','S','v','m')
  union all select 'default:'||d.defaclrole::regrole||':'||d.defaclobjtype::text||'='||d.defaclacl::text from pg_default_acl d where d.defaclnamespace='public'::regnamespace) s"; }
fprole(){ $P -d $1 -tAc "select md5(string_agg(x, ',' order by x)) from (
  select c.oid::regclass::text||':'||a.privilege_type x from pg_class c, aclexplode(c.relacl) a
  where c.relnamespace='public'::regnamespace and a.grantee='$2'::regrole
  union all select 'default:'||d.defaclobjtype::text||':'||a.privilege_type from pg_default_acl d, aclexplode(d.defaclacl) a
  where d.defaclnamespace='public'::regnamespace and a.grantee='$2'::regrole) s"; }
fails(){ $P -d $1 -v report=on -f supabase/tests/service_role_grants.sql 2>&1 | grep -oE "FAIL S[0-9]+" | tr '\n' ' '; echo; }
strict(){ local out; out=$($P -d $1 -v ON_ERROR_STOP=1 -f supabase/tests/$2.sql 2>&1); local rc=$?
  echo "$2: exit $rc, PASS=$(grep -c PASS <<<"$out")$(grep -m1 -E 'FAIL|ERROR' <<<"$out" | sed 's/^/ -> /')"; }
apply(){ $P -d $1 -v ON_ERROR_STOP=1 -1 -q -f $2 2>&1 | grep -E "ERROR|nada que revertir"; }
BASE=$(ls supabase/migrations/*.sql | grep -v 20261229030000)

echo "### [a] 01-24 + #30 + #35, sin 20261229030000 · $(date -u +%FT%TZ)"
build a $BASE || exit 1
PRE=$(fp a); A0=$(fprole a anon); U0=$(fprole a authenticated)
echo "huella ACL public previa: $PRE · anon $A0 · authenticated $U0"
echo "1. Antes (modo informe), FAIL: $(fails a)"
echo "2. Aplicar"; apply a $M; POST=$(fp a); echo "   huella: $POST"; echo "   $(strict a service_role_grants)"
echo "   anon igual: $([ "$(fprole a anon)" = "$A0" ] && echo sí || echo NO) · authenticated igual: $([ "$(fprole a authenticated)" = "$U0" ] && echo sí || echo NO)"
echo "   service_role en reservation_number_seq: $($P -d a -tAc "select string_agg(a.privilege_type, ',' order by 1) from pg_class c, aclexplode(c.relacl) a where c.oid='public.reservation_number_seq'::regclass and a.grantee='service_role'::regrole")"
echo "   service_role en tenants: $($P -d a -tAc "select string_agg(a.privilege_type, ',' order by 1) from pg_class c, aclexplode(c.relacl) a where c.oid='public.tenants'::regclass and a.grantee='service_role'::regrole")"
echo "3. Reaplicar"; apply a $M; echo "   huella igual: $([ "$(fp a)" = "$POST" ] && echo sí || echo NO)"
echo "4. Revertir"; apply a $R; echo "   huella igual a la previa: $([ "$(fp a)" = "$PRE" ] && echo sí || echo NO)"; echo "   FAIL tras revertir: $(fails a)"
echo "5. Revertir otra vez"; apply a $R
echo "6. Aplicar de nuevo"; apply a $M; echo "   huella igual a la 1.ª aplicación: $([ "$(fp a)" = "$POST" ] && echo sí || echo NO)"
echo "7. Suites"
for t in service_role_grants tenant_isolation table_groups_grants web_form_read service_read table_status ui_settings; do echo "   $(strict a $t)"; done

echo; echo "### [b] ACL tipo remoto: GRANT ALL clásico a service_role antes de la migración"
build b $BASE || exit 1
$P -d b -qc "GRANT ALL ON ALL TABLES IN SCHEMA public TO service_role" -c "GRANT ALL ON ALL SEQUENCES IN SCHEMA public TO service_role" \
   -c "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON TABLES TO service_role" -c "ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT ALL ON SEQUENCES TO service_role"
PRE=$(fp b); apply b $M; echo "   tras aplicar, huella igual: $([ "$(fp b)" = "$PRE" ] && echo sí || echo NO)"
echo "   instantánea had_before=false: $($P -d b -tAc "select count(*) from app_private.service_role_grants_20261229_snapshot where not had_before")"
apply b $R; echo "   tras revertir, huella igual: $([ "$(fp b)" = "$PRE" ] && echo sí || echo NO)"
echo "   $(strict b service_role_grants)"
echo "FIN"
