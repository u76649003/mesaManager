#!/usr/bin/env bash
# QA HTTP de 20261229030000 (service_role) en una pila Supabase local propia.
# Requisitos: pila levantada con `supabase start --workdir <W>` (project_id y puertos
# propios, carpeta de migraciones vacía) y psql/node en PATH. Las claves (anon y
# service_role efímeras de la pila local) y la contraseña viven solo en memoria.
# Uso: SUPA_WORKDIR=<W> bash audit/lab/run-postgrest-service-role.sh > audit/lab/run-postgrest-service-role.log
set -u
W=${SUPA_WORKDIR:?ruta de --workdir de la pila}
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(API_URL|ANON_KEY|SERVICE_ROLE_KEY|DB_URL)=')"
export SUPA_URL=$API_URL ANON_KEY SERVICE_KEY=$SERVICE_ROLE_KEY
export QA_PASS=$(node -e "console.log(require('crypto').randomBytes(12).toString('hex'))")
PSQL="psql -X -q -d $DB_URL -v ON_ERROR_STOP=1"
M=supabase/migrations/20261229030000_service_role_grants.sql
R=supabase/rollbacks/20261229030000_service_role_grants.down.sql
JS=audit/lab/postgrest-service-role.mjs
sr(){ $PSQL -tAc "select string_agg(c.relname||':'||a.privilege_type, ' ' order by 1) from pg_class c, aclexplode(c.relacl) a where c.oid in ('public.tenants'::regclass,'public.reservation_number_seq'::regclass) and a.grantee='service_role'::regrole"; }
step(){ echo; echo "## $*"; }

echo "# Pila: PostgreSQL $($PSQL -tAc "select current_setting('server_version')") · API ${API_URL} · $(date -u +%FT%TZ)"

step "0. Prueba HTTP de #35 sobre la base limpia (01-24 + #30 + 20261229030000; #35 se aplica y revierte dentro)"
SUPA_WORKDIR="$W" bash audit/lab/run-postgrest-table-groups.sh > audit/lab/run-postgrest-table-groups-con-service-role.log 2>&1
echo "  exit $? · $(grep -cE '^PASS' audit/lab/run-postgrest-table-groups-con-service-role.log) PASS · $(grep -cE '^FAIL' audit/lab/run-postgrest-table-groups-con-service-role.log) FAIL · $(grep -E '^(pre|post): ' audit/lab/run-postgrest-table-groups-con-service-role.log | tr '\n' ' ')"
echo "  (salida completa en audit/lab/run-postgrest-table-groups-con-service-role.log)"
echo "  migraciones de public ahora: 01-24 + #30 + #35 + 20261229030000"

step "1. Datos ficticios: owner A (signup real en GoTrue) y restaurante B con reserva con anticipo"
EMAIL_A="qa36-owner-a-$(node -e "console.log(Math.random().toString(36).slice(2,8))")@example.test"
OA=$(node $JS signup "$EMAIL_A") || exit 1
export FX_JSON=$($PSQL -tA <<SQL | tail -1
CREATE TEMP TABLE fx AS SELECT k, gen_random_uuid() AS v FROM unnest(ARRAY['ta','tb','room_b','desk_b','res_b']) k;
DO \$s\$ DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx); BEGIN
  INSERT INTO tenants(id, name, slug) VALUES ((f->>'ta')::uuid, 'Ficticio A', 'qa36-a-' || left(f->>'ta', 8));
  INSERT INTO tenants(id, name, slug, stripe_customer_id) VALUES ((f->>'tb')::uuid, 'Ficticio B', 'qa36-b-' || left(f->>'tb', 8), 'cus_qa36_' || left(f->>'tb', 8));
  INSERT INTO user_profiles(id, tenant_id, role, full_name) VALUES ('$OA', (f->>'ta')::uuid, 'owner', 'Owner A');
  INSERT INTO rooms(id, tenant_id, name) VALUES ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO tables(id, room_id, label) VALUES ((f->>'desk_b')::uuid, (f->>'room_b')::uuid, 'B1');
  INSERT INTO reservations(id, tenant_id, room_id, table_id, guest_name, party_size, date, time, is_prepayment, prepayment_amount, payment_status, payment_method, status)
    VALUES ((f->>'res_b')::uuid, (f->>'tb')::uuid, (f->>'room_b')::uuid, (f->>'desk_b')::uuid, 'Cliente B ficticio', 2, '2030-06-14', '20:00', true, 20, 'pending', 'card', 'pending');
END \$s\$;
SELECT (SELECT jsonb_object_agg(k, v) FROM fx) || jsonb_build_object('cus_b', 'cus_qa36_' || left((SELECT v FROM fx WHERE k='tb')::text, 8), 'owner_a_email', '$EMAIL_A');
SQL
)
echo "  owner A @example.test, restaurantes A y B, reserva de B con anticipo pendiente"

step "2. Sin 20261229030000 (se revierte la aplicada en el paso 0)"; $PSQL -1 -f $R 2>&1 | grep ERROR; sleep 1
echo "  service_role: $(sr)"; node $JS pre
step "3. Aplicar 20261229030000"; $PSQL -1 -f $M 2>&1 | grep ERROR; sleep 1; echo "  service_role: $(sr)"; node $JS post
step "4. Reaplicar (idempotencia)"; $PSQL -1 -f $M 2>&1 | grep ERROR; echo "  service_role: $(sr)"; node $JS post
step "5. Revertir"; $PSQL -1 -f $R 2>&1 | grep ERROR; sleep 1; echo "  service_role: $(sr)"; node $JS pre
step "6. Aplicar de nuevo"; $PSQL -1 -f $M 2>&1 | grep ERROR; sleep 1; echo "  service_role: $(sr)"; node $JS post

step "7. Suites SQL en la misma base Supabase (todas las migraciones aplicadas)"
for t in service_role_grants tenant_isolation table_groups_grants web_form_read service_read table_status ui_settings; do
  out=$($PSQL -f supabase/tests/$t.sql 2>&1); rc=$?
  echo "  $t: exit $rc, PASS=$(grep -c PASS <<<"$out")$(grep -m1 -E 'FAIL|ERROR' <<<"$out" | sed 's/^/ -> /')"; done
echo; echo "FIN"
