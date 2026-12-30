#!/usr/bin/env bash
# Prueba de la issue 58: la reversión de 20261230010000 (y la de 20261230020000 encima) se puede repetir.
# Ciclos down→up dos veces con rollback_archive ya creado, la down de 0100 dos veces seguidas, y las suites
# commitments y create_reservation_tables tras cada reaplicación.
# Uso (solo BD LOCAL con las migraciones aplicadas; p. ej. tras supabase db reset):
#   bash supabase/tests/rollbacks/repeat_20261230010000.sh "$DB_URL"
set -euo pipefail
DB=${1:?url de la BD local}
case "$DB" in *@127.0.0.1:*|*@localhost:*) ;; *) echo "solo BD local"; exit 2;; esac
cd "$(dirname "$0")/../../.."
P="psql -X -q -d $DB -v ON_ERROR_STOP=1"
UP1=supabase/migrations/20261230010000_reservation_commitments.sql
UP2=supabase/migrations/20261230020000_ui_create_reservation_tables.sql
DN1=supabase/rollbacks/20261230010000_reservation_commitments.down.sql
DN2=supabase/rollbacks/20261230020000_ui_create_reservation_tables.down.sql
q(){ $P -tAc "$1"; }
ok(){ echo "PASS $*"; }
fail(){ echo "FAIL $*"; exit 1; }
suites(){ for t in commitments create_reservation_tables; do
  $P -f supabase/tests/$t.sql > /dev/null 2>&1 || fail "$1: suite $t"; done; ok "$1: commitments y create_reservation_tables OK"; }
# Reserva ficticia con asignación, para comprobar que cada archivo la guarda.
q "DO \$f\$ DECLARE t uuid:='00000000-0000-4000-8000-0000000058a1'; r uuid:=gen_random_uuid(); ty uuid:=gen_random_uuid(); d uuid:=gen_random_uuid(); BEGIN
  INSERT INTO tenants(id,name,slug) VALUES (t,'Issue 58','issue-58') ON CONFLICT DO NOTHING;
  INSERT INTO rooms(id,tenant_id,name) VALUES (r,t,'S');
  INSERT INTO table_types(id,tenant_id,name,shape,capacity) VALUES (ty,t,'T','square',4);
  INSERT INTO tables(id,room_id,label,table_type_id) VALUES (d,r,'58',ty);
  INSERT INTO reservations(tenant_id,room_id,table_id,guest_name,party_size,date,time) VALUES (t,r,d,'Cliente 58',2,current_date+30,'21:00');
END \$f\$" >/dev/null
[ "$(q "select count(*) from reservations where guest_name='Cliente 58' and cardinality(assigned_tables)=1")" = 1 ] || fail "fixture sin asignación"
arch(){ q "select count(*) from pg_tables where schemaname='rollback_archive' and tablename ~ ('^' || '${1}' || '_[0-9]{8}_[0-9]{6}_[0-9]{6}$')"; }
for i in 1 2; do
  a0=$(arch alloc); r0=$(arch requests)
  $P -f "$DN2" >/dev/null; $P -f "$DN1" >/dev/null
  [ "$(q "select count(*) from information_schema.columns where table_schema='public' and table_name='reservations' and column_name='assigned_tables'")" = 0 ] || fail "ciclo $i: assigned_tables sigue"
  [ "$(q "select count(*) from pg_namespace where nspname='reservation_internal'")" = 0 ] || fail "ciclo $i: reservation_internal sigue"
  [ "$(arch alloc)" = $((a0+1)) ] && [ "$(arch requests)" = $((r0+1)) ] || fail "ciclo $i: archivos nuevos"
  t=$(q "select tablename from pg_tables where schemaname='rollback_archive' and tablename ~ '^alloc_[0-9]{8}_[0-9]{6}_[0-9]{6}$' order by tablename desc limit 1")
  [ "$(q "select count(*) from rollback_archive.$t a join reservations r using(id) where r.guest_name='Cliente 58' and cardinality(a.assigned_tables)=1")" = 1 ] || fail "ciclo $i: la asignación no está archivada"
  ok "ciclo $i: down 0200+0100 con rollback_archive $( [ $i = 1 ] && echo 'nuevo' || echo 'ya existente'); archivo $t"
  if [ $i = 2 ]; then $P -f "$DN1" >/dev/null || fail "down 0100 dos veces seguidas"; ok "down 0100 repetida sin cambios"; fi
  $P -f "$UP1" >/dev/null; $P -f "$UP2" >/dev/null
  suites "ciclo $i: reaplicadas 0100+0200"
done
[ "$(q "select has_schema_privilege('authenticated','rollback_archive','USAGE')")" = f ] || fail "authenticated con USAGE en rollback_archive"
ok "rollback_archive sin USAGE para authenticated"
q "DELETE FROM reservations WHERE guest_name='Cliente 58'; DELETE FROM tables WHERE label='58' AND room_id IN (SELECT id FROM rooms WHERE tenant_id='00000000-0000-4000-8000-0000000058a1'); DELETE FROM table_types WHERE tenant_id='00000000-0000-4000-8000-0000000058a1'; DELETE FROM rooms WHERE tenant_id='00000000-0000-4000-8000-0000000058a1'; DELETE FROM tenants WHERE id='00000000-0000-4000-8000-0000000058a1'" >/dev/null
echo "OK issue 58: reversión repetible"
