#!/usr/bin/env bash
# Crea usuarios reales (signup en GoTrue) y datos ficticios, y ejecuta clientes-main.mjs.
# Uso: SUPA_WORKDIR=<W> bash audit/lab/deploy-rehearsal/run-clientes.sh
set -u
W=${SUPA_WORKDIR:?}; DIR=audit/lab/deploy-rehearsal
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(API_URL|ANON_KEY|DB_URL)=')"
export SUPA_URL=$API_URL ANON_KEY
export QA_PASS=${QA_PASS:-$(node -e "console.log(require('crypto').randomBytes(12).toString('hex'))")}
PSQL="psql -X -q -d $DB_URL -v ON_ERROR_STOP=1"
R=$(node -e "console.log(Math.random().toString(36).slice(2,8))")
EA="dw-owner-a-$R@example.test"; EW="dw-waiter-a-$R@example.test"; EB="dw-owner-b-$R@example.test"
OA=$(node $DIR/clientes-main.mjs signup $EA); WA=$(node $DIR/clientes-main.mjs signup $EW); OB=$(node $DIR/clientes-main.mjs signup $EB)
export FX_JSON=$($PSQL -tA <<SQL | tail -1
CREATE TEMP TABLE fx AS SELECT k, gen_random_uuid() AS v FROM unnest(ARRAY['ta','tb','room_a','room_b','tt','t1','t2','t3','t4']) k;
DO \$s\$ DECLARE f jsonb := (SELECT jsonb_object_agg(k, v) FROM fx); BEGIN
  INSERT INTO tenants(id, name, slug) VALUES ((f->>'ta')::uuid, 'Ficticio A', 'dw-a-$R'), ((f->>'tb')::uuid, 'Ficticio B', 'dw-b-$R');
  INSERT INTO user_profiles(id, tenant_id, role, full_name) VALUES ('$OA', (f->>'ta')::uuid, 'owner', 'Owner A'), ('$WA', (f->>'ta')::uuid, 'waiter', 'Camarero A'), ('$OB', (f->>'tb')::uuid, 'owner', 'Owner B');
  INSERT INTO rooms(id, tenant_id, name) VALUES ((f->>'room_a')::uuid, (f->>'ta')::uuid, 'Sala A'), ((f->>'room_b')::uuid, (f->>'tb')::uuid, 'Sala B');
  INSERT INTO table_types(id, tenant_id, name, shape, capacity) VALUES ((f->>'tt')::uuid, (f->>'ta')::uuid, 'Cuadrada 4', 'square', 4);
  INSERT INTO tables(id, room_id, label, table_type_id) SELECT (f->>k)::uuid, (f->>'room_a')::uuid, upper(k), (f->>'tt')::uuid FROM unnest(ARRAY['t1','t2','t3','t4']) k;
  INSERT INTO shifts(tenant_id, name, start_time, end_time) VALUES ((f->>'ta')::uuid, 'Mediodía', '13:00', '16:30');
END \$s\$;
SELECT (SELECT jsonb_object_agg(k, v) FROM fx) || jsonb_build_object('owner_a', '$OA', 'owner_a_email', '$EA', 'waiter_a_email', '$EW', 'owner_b_email', '$EB');
SQL
)
node $DIR/clientes-main.mjs run
