#!/usr/bin/env bash
# Verificación del marcador 20261215121301 (F1 del ensayo) en una pila local propia.
#   A) base remota emulada: db push --dry-run falla sin el marcador y pasa con él;
#      aplicar el marcador no cambia la huella; forward completo y suites.
#   B) base construida desde el repositorio (main + marcador + #37) con supabase db reset:
#      la columna se crea como en el remoto, reaplicar el marcador no cambia la huella, suites.
# Uso: SUPA_WORKDIR=<W> bash audit/lab/deploy-rehearsal/verificar-marcador.sh
set -u
W=${SUPA_WORKDIR:?}; DIR=audit/lab/deploy-rehearsal
export RUN_DIR=${RUN_DIR:-$TEMP/p025mk_run} DEPLOY_DIR=${DEPLOY_DIR:-$TEMP/p025mk_deploy}
MK=origin/u76649003/p0-25-marcador-assigned-tables
MKF=supabase/migrations/20261215121301_add_waiter_assigned_tables.sql
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(DB_URL)=')"
PSQL="psql -X -q -d $DB_URL -v ON_ERROR_STOP=1"; mkdir -p "$RUN_DIR"
fp(){ $PSQL -tA -f $DIR/huella.sql 2>&1 | grep -E '^[a-z_]+\|' > "$RUN_DIR/fp_$1.txt"; }
same(){ diff -q "$RUN_DIR/fp_$1.txt" "$RUN_DIR/fp_$2.txt" >/dev/null && echo "huella $2 = $1" || { echo "huella $2 != $1:"; diff "$RUN_DIR/fp_$1.txt" "$RUN_DIR/fp_$2.txt" | sed 's/^/    /'; }; }
col(){ $PSQL -tAc "select coalesce((select data_type||' '||case is_nullable when 'NO' then 'NOT NULL' else 'NULL' end||' default='||coalesce(column_default,'-') from information_schema.columns where table_schema='public' and table_name='waiters' and column_name='assigned_tables'),'(no existe)')"; }
dry(){ supabase db push --dry-run --include-all --db-url "$DB_URL" --workdir "$DEPLOY_DIR" 2>&1 | grep -viE 'new version|recommend|Using workdir|DRY RUN|Connecting' | sed 's/^/    /' | head -${1:-6}; }
echo "# Verificación del marcador · $(date -u +%FT%TZ) · marcador $(git rev-parse --short $MK) · main $(git rev-parse --short origin/main)"
echo; echo "## A) Base remota emulada"
supabase db reset --workdir "$W" >/dev/null 2>&1 && echo "  pila vacía (db reset sin migraciones)"
SUPA_WORKDIR="$W" bash $DIR/run-ensayo.sh base > "$RUN_DIR/base.log" 2>&1; grep -E 'construida|historial:' "$RUN_DIR/base.log"
echo "  waiters.assigned_tables: $(col)"
supabase migration repair --status applied 20260710120000 20260715000000 20260715100000 20260715200000 20260715300000 20260822000000 20260822010000 20260822020000 20261211000000 --db-url "$DB_URL" --workdir "$DEPLOY_DIR" --yes >/dev/null 2>&1 && echo "  P1 reparación de las 9 versiones: OK"
echo "  A1 db push --dry-run SIN marcador (esperado: falla por 20261215121301):"; dry 6
git show "$MK:$MKF" > "$DEPLOY_DIR/$MKF"
echo "  A2 db push --dry-run CON marcador (esperado: pasa; 20261215121301 no aparece como pendiente):"; dry 20
fp mk_pre; t0=$(date +%s%3N); $PSQL -1 -f "$DEPLOY_DIR/$MKF" 2>&1 | sed 's/^/    /'; echo "  A3 aplicar el marcador con psql: $(( $(date +%s%3N)-t0 )) ms"
fp mk_post; echo "  A3 $(same mk_pre mk_post)"; echo "  waiters.assigned_tables: $(col)"
echo "  A4 forward completo del ensayo (P1–P12) con el marcador en la carpeta de despliegue:"
SUPA_WORKDIR="$W" bash $DIR/run-ensayo.sh forward > "$RUN_DIR/forward.log" 2>&1
grep -E '^## |aplicar: |huella (rev|reapp)|suites: ' "$RUN_DIR/forward.log" | tail -4 | cut -c1-400 | sed 's/^/  /'
grep -A8 'db push --dry-run' "$RUN_DIR/forward.log" | grep -vE 'Using workdir|DRY RUN|Connecting' | sed 's/^/  /'
grep -c 'aplicar: OK' "$RUN_DIR/forward.log" | sed 's/^/    pasos aplicados OK: /'; grep -E 'FALLA' "$RUN_DIR/forward.log" | grep -v suites | sed 's/^/    /'
sed -n '/## Estado final/,$p' "$RUN_DIR/forward.log" | sed 's/^/  /'
cp "$RUN_DIR/fp_final.txt" "$RUN_DIR/fp_final_A.txt"
echo "  A5 huella final frente a la del ensayo sin marcador (fp_final del informe):"
printf '%s\n' 'acl|779762772ea85a01b2188a0903356af2|351' 'policies|c03c0d9fb4618847bd61e51c60000b64|24' 'functions|972e61a58ed5456fb092d2371d423bdf|16' 'columns|6aeb1ab96a58e84798aaf77d748aea8f|143' 'rows|0417494a7e578249baa184161dac238b|0' 'schema_acl|925a64887f2dc2e8344a6ea5699bcad3|3' 'triggers|f36ebb3edd9bfdc0ee64e908ca151a07|7' 'history|e0a4ee72eebcfd7d697a9c2b3d9b8da6|28' > "$RUN_DIR/fp_ensayo_final.txt"
echo "  $(same ensayo_final final_A)"
echo "  A6 supabase migration list tras el forward:"; supabase migration list --db-url "$DB_URL" --workdir "$DEPLOY_DIR" 2>&1 | grep -E '20261215' | sed 's/^/    /'
echo; echo "## B) Base construida desde el repositorio (main + marcador + #37) con supabase db reset"
rm -f "$W/supabase/migrations/"*.sql; cp "$DEPLOY_DIR/supabase/migrations/"*.sql "$W/supabase/migrations/"
echo "  migraciones: $(ls "$W/supabase/migrations" | wc -l) (marcador: $(ls "$W/supabase/migrations" | grep -c 20261215121301))"
t0=$(date +%s); supabase db reset --workdir "$W" > "$RUN_DIR/reset_repo.out" 2>&1 && echo "  db reset: OK en $(( $(date +%s)-t0 )) s" || { echo "  db reset: FALLA"; grep -iE 'error' "$RUN_DIR/reset_repo.out" | head -5; }
grep -E '20261215121301|assigned_tables' "$RUN_DIR/reset_repo.out" | sed 's/^/    /'
echo "  waiters.assigned_tables: $(col)"
echo "  historial: $($PSQL -tAc "select count(*)||' versiones, marcador='||count(*) filter (where version='20261215121301') from supabase_migrations.schema_migrations")"
$PSQL -c "insert into tenants(id,name,slug) values ('00000000-0000-4000-8000-0000000000aa','Ficticio Marcador','dw-mk')" && $PSQL -c "insert into waiters(tenant_id,name) values ('00000000-0000-4000-8000-0000000000aa','Camarero sin assigned_tables')" 2>&1 | sed 's/^/    /' && echo "  B1 alta de camarero sin assigned_tables (como Android): $($PSQL -tAc "select quote_literal(assigned_tables) from waiters where name='Camarero sin assigned_tables'")"
fp repo_pre; $PSQL -1 -f "$W/supabase/migrations/20261215121301_add_waiter_assigned_tables.sql" 2>&1 | sed 's/^/    /'; fp repo_post; echo "  B2 reaplicar el marcador: $(same repo_pre repo_post)"
git show "$MK:supabase/rollbacks/20261215121301_add_waiter_assigned_tables.down.sql" > "$RUN_DIR/marcador.down.sql"; $PSQL -1 -f "$RUN_DIR/marcador.down.sql" 2>&1 | sed 's/^/    /'; fp repo_down; echo "  B3 reversión (no-op): $(same repo_pre repo_down); waiters.assigned_tables: $(col)"
$PSQL -c "delete from waiters where tenant_id='00000000-0000-4000-8000-0000000000aa'; delete from tenants where id='00000000-0000-4000-8000-0000000000aa'"
echo "  B4 suites sobre la base del repositorio:"
line=""; for t in tenant_isolation table_groups_grants service_role_grants service_read table_status web_form_read ui_settings; do
  if out=$($PSQL -f supabase/tests/$t.sql 2>&1); then line+="$t=OK($(grep -c PASS <<<"$out")) "
  else line+="$t=FALLA[$(grep -m1 -oE '(FAIL [^:]*|ERROR: .{0,70})' <<<"$out" | head -1)] "; fi; done; echo "    suites: $line"
rm -f "$W/supabase/migrations/"*.sql
