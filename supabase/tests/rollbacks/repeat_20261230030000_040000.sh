#!/usr/bin/env bash
# Reversión exacta y repetible de 20261230040000 (puerta: revoke de escrituras de authenticated), de
# 20261230050000 (ui_delete_waiter solo borra inactivos) y de 20261230030000 (RPC de ajustes/personal/plano/importador).
# Emula antes los grants clásicos del remoto sobre authenticated (tablas y privilegios por defecto)
# (y SELECT de tabla de authenticated y anon en tenants) para que la instantánea de la puerta tenga
# algo que devolver. Compara ACL de tabla, por columna y por defecto. Dos ciclos down→up comparando la ACL
# de authenticated con la de antes de la puerta, y las suites settings_write_rpcs y table_groups_grants
# tras cada reaplicación. Al final deja la base como la encontró salvo los grants clásicos emulados,
# que se retiran con la propia puerta.
# Uso (solo BD LOCAL con las migraciones aplicadas; p. ej. tras supabase db reset):
#   bash supabase/tests/rollbacks/repeat_20261230030000_040000.sh "$DB_URL"
set -euo pipefail
DB=${1:?url de la BD local}
case "$DB" in *@127.0.0.1:*|*@localhost:*) ;; *) echo "solo BD local"; exit 2;; esac
cd "$(dirname "$0")/../../.."
P="psql -X -q -d $DB -v ON_ERROR_STOP=1"
UP3=supabase/migrations/20261230030000_ui_settings_write_rpcs.sql
UP4=supabase/migrations/20261230040000_revoke_authenticated_writes.sql
DN3=supabase/rollbacks/20261230030000_ui_settings_write_rpcs.down.sql
DN4=supabase/rollbacks/20261230040000_revoke_authenticated_writes.down.sql
UP5=supabase/migrations/20261230050000_ui_delete_waiter_inactive.sql
DN5=supabase/rollbacks/20261230050000_ui_delete_waiter_inactive.down.sql
q(){ $P -tAc "$1"; }
ok(){ echo "PASS $*"; }
fail(){ echo "FAIL $*"; exit 1; }
acl(){ q "select coalesce(string_agg(x, ',' order by x), '') from (
  select a.grantee::regrole || '/' || c.relname || ':' || a.privilege_type as x from pg_class c, aclexplode(c.relacl) a
   where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p')
     and (a.grantee = 'authenticated'::regrole or (a.grantee = 'anon'::regrole and c.relname = 'tenants'))
  union all
  select a.grantee::regrole || '/' || c.relname || '.' || t.attname || ':' || a.privilege_type
   from pg_class c join pg_attribute t on t.attrelid = c.oid and t.attnum > 0 and not t.attisdropped
   cross join lateral aclexplode(t.attacl) a
   where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p') and a.grantee in ('authenticated'::regrole, 'anon'::regrole)
  union all
  select 'default/' || d.defaclrole::regrole || ':' || a.privilege_type from pg_default_acl d, aclexplode(d.defaclacl) a
   where d.defaclnamespace = 'public'::regnamespace and d.defaclobjtype = 'r' and a.grantee = 'authenticated'::regrole
     and d.defaclrole = current_user::regrole) s"; }
writes(){ q "select coalesce(string_agg(c.relname || ':' || p, ',' order by c.relname, p), '')
  from pg_class c, unnest(array['INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
  where c.relnamespace = 'public'::regnamespace and c.relkind in ('r','p') and has_table_privilege('authenticated', c.oid, p)"; }
suites(){ for t in settings_write_rpcs table_groups_grants; do
  $P -f supabase/tests/$t.sql > /dev/null 2>&1 || fail "$1: suite $t"; done; ok "$1: settings_write_rpcs y table_groups_grants OK"; }
EXPECTED='table_group_members:INSERT,table_groups:DELETE,table_groups:INSERT'
dwdef(){ q "select md5(replace(pg_get_functiondef('public.ui_delete_waiter(uuid)'::regprocedure), chr(13), '')) || ':' || coalesce(proacl::text, '') from pg_proc where oid = 'public.ui_delete_waiter(uuid)'::regprocedure"; }
secrets(){ q "select count(*) from unnest(array['authenticated','anon']) r,
  unnest(array['smtp_pass','stripe_secret_key','gemini_api_key','google_access_token','google_refresh_token']) col
  where has_column_privilege(r, 'public.tenants', col, 'SELECT')"; }

# Partida: base con la puerta aplicada. Se quita la puerta y se emulan los grants clásicos.
$P -f "$DN4" >/dev/null
# ui_delete_waiter de 0300 (sin 0500) y de 0500, para comparar.
NEWDW=$(dwdef); $P -f "$DN5" >/dev/null; OLDDW=$(dwdef); $P -f "$UP5" >/dev/null
[ "$OLDDW" != "$NEWDW" ] && [ "$(dwdef)" = "$NEWDW" ] || fail "0500: la función no cambia o no se reaplica igual"
q "select 1 from pg_proc where oid = 'public.ui_delete_waiter(uuid)'::regprocedure and prosrc like '%waiter_active%'" | grep -q 1 || fail "0500 no aplicada"
ok "0500 aplicada sobre una base con 0300 y 0400; su reversión cambia la función y reaplicarla la deja igual"
q "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO authenticated;
   GRANT SELECT ON public.tenants TO anon;
   ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT INSERT, UPDATE, DELETE ON TABLES TO authenticated" >/dev/null
BEFORE=$(acl)
[ "$(q "select has_table_privilege('authenticated','public.tenants','UPDATE')")" = t ] || fail "emulación sin grants clásicos"
[ "$(secrets)" = 10 ] || fail "emulación: authenticated y anon deberían leer los secretos (SELECT de tabla)"
ok "grants clásicos emulados ($(echo "$BEFORE" | tr ',' '\n' | wc -l) privilegios de authenticated)"
for i in 1 2; do
  $P -f "$UP4" >/dev/null
  [ "$(writes)" = "$EXPECTED" ] || fail "ciclo $i: tras la puerta quedan escrituras: $(writes)"
  [ "$(q "select count(*) from pg_default_acl d, aclexplode(d.defaclacl) a where d.defaclnamespace='public'::regnamespace and d.defaclrole=current_user::regrole and a.grantee='authenticated'::regrole and a.privilege_type in ('INSERT','UPDATE','DELETE')")" = 0 ] || fail "ciclo $i: defaults con escritura"
  ok "ciclo $i: puerta aplicada; solo quedan las escrituras de #35, sin defaults de escritura"
  [ "$(secrets)" = 0 ] || fail "ciclo $i: secretos de tenants legibles tras la puerta"
  [ "$(q "select has_column_privilege('authenticated','public.tenants','smtp_host','SELECT') and not has_table_privilege('anon','public.tenants','SELECT')")" = t ] \
    || fail "ciclo $i: SELECT de tenants tras la puerta"
  ok "ciclo $i: tenants sin secretos para authenticated/anon; authenticated lee las columnas públicas"
  AFTER=$(acl)
  $P -f "$UP4" >/dev/null; [ "$(writes)" = "$EXPECTED" ] && [ "$(acl)" = "$AFTER" ] || fail "ciclo $i: puerta no idempotente"; ok "ciclo $i: puerta idempotente (ACL igual)"
  suites "ciclo $i: con la puerta"
  $P -f "$DN4" >/dev/null
  [ "$(acl)" = "$BEFORE" ] || fail "ciclo $i: la reversión no devuelve la ACL exacta"
  ok "ciclo $i: reversión de la puerta = ACL de antes (exacta)"
  $P -f "$DN4" >/dev/null; [ "$(acl)" = "$BEFORE" ] || fail "ciclo $i: reversión repetida cambia la ACL"; ok "ciclo $i: reversión repetida sin cambios"
  $P -f "$DN5" >/dev/null
  [ "$(dwdef)" = "$OLDDW" ] || fail "ciclo $i: la reversión de 0500 no devuelve la función de 0300 (definición y ACL)"
  $P -f "$DN5" >/dev/null; [ "$(dwdef)" = "$OLDDW" ] || fail "ciclo $i: reversión de 0500 repetida"
  ok "ciclo $i: reversión de 0500 (dos veces) = ui_delete_waiter de 0300 exacta (definición y ACL)"
  $P -f "$DN3" >/dev/null
  $P -f "$DN5" >/dev/null; ok "ciclo $i: reversión de 0500 sin 0300 no falla"
  [ "$(q "select count(*) from pg_proc where proname in ('ui_save_room','ui_delete_room','ui_save_table_type','ui_save_shift','ui_delete_shift','ui_upsert_waiter','ui_delete_waiter','ui_update_tenant_integrations')")" = 0 ] || fail "ciclo $i: RPC tras revertir 0300"
  $P -f "$DN3" >/dev/null; ok "ciclo $i: reversión de 0300 (dos veces) sin RPC"
  $P -f "$UP3" >/dev/null
  [ "$(dwdef)" = "$OLDDW" ] || fail "ciclo $i: 0300 reaplicada da otra ui_delete_waiter"
  $P -f "$UP5" >/dev/null; $P -f "$UP5" >/dev/null
  [ "$(dwdef)" = "$NEWDW" ] || fail "ciclo $i: 0500 reaplicada (dos veces) no da la misma función"
  ok "ciclo $i: 0300 y 0500 reaplicadas (0500 dos veces): misma función y ACL"
done
# Final: puerta aplicada (retira también los grants clásicos emulados).
$P -f "$UP4" >/dev/null
[ "$(writes)" = "$EXPECTED" ] && [ "$(secrets)" = 0 ] || fail "final: $(writes) / secretos $(secrets)"
suites "final"
echo "OK 20261230030000/040000: reversión exacta y repetible"
