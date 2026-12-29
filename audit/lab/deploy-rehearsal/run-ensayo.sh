#!/usr/bin/env bash
# Ensayo de la ventana de despliegue de Supabase (P0 #25) en una pila local propia.
# Fases:
#   base     reconstruye el esquema remoto (main hasta 20261211000000 sin 20260831000000
#            + 00_emular_remoto.sql)
#   forward  repara el historial y aplica los pasos en el orden pedido, con copia previa,
#            tiempos, suites, huella y ensayos de reversión de #30, #35 y #37
#   restore [id]  restauración completa desde dump_<id> (por defecto P1, previa al paso 1) y comparación de huellas
#   snapshot <id> copia y huella del estado actual
# Uso: SUPA_WORKDIR=<W> bash audit/lab/deploy-rehearsal/run-ensayo.sh <fase>
# Las claves efímeras de la pila se leen en memoria; no se escriben en ficheros.
set -u
PHASE=${1:?fase}
W=${SUPA_WORKDIR:?workdir de la pila}
eval "$(supabase status --workdir "$W" -o env 2>/dev/null | grep -E '^(DB_URL)=')"
DIR=audit/lab/deploy-rehearsal
RUN=${RUN_DIR:-$TEMP/p025dw_run}; mkdir -p "$RUN"
PSQL="psql -X -q -d $DB_URL -v ON_ERROR_STOP=1"
MAIN=origin/main
B37=origin/u76649003/p0-25-grants-service-role
DEPLOY=${DEPLOY_DIR:-$TEMP/p025dw_deploy}   # carpeta tipo «supabase/» con las migraciones a desplegar, para la CLI
now(){ date +%s%3N; }
ms(){ echo "$(( $2 - $1 )) ms"; }
src(){ # src <versión> -> ruta local del fichero de migración en su rama de origen
  local v=$1 ref=$MAIN; [ "$v" = 20261229030000 ] && ref=$B37
  local f=$(git ls-tree --name-only $ref supabase/migrations/ | grep "/${v}_")
  git show "$ref:$f" > "$RUN/$v.sql"; echo "$RUN/$v.sql"; }
fp(){ $PSQL -tA -f $DIR/huella.sql 2>&1 | grep -E '^[a-z_]+\|' > "$RUN/fp_$1.txt"; }
fpdiff(){ if diff -q "$RUN/fp_$1.txt" "$RUN/fp_$2.txt" >/dev/null; then echo "huella $2 = $1"; else echo "huella $2 != $1: $(diff "$RUN/fp_$1.txt" "$RUN/fp_$2.txt" | grep '^>' | cut -d'|' -f1 | tr -d '> ' | tr '\n' ' ')"; fi; }
suites(){ local line=""
  for t in tenant_isolation table_groups_grants service_role_grants service_read table_status web_form_read ui_settings; do
    out=$($PSQL -f supabase/tests/$t.sql 2>&1); rc=$?
    if [ $rc = 0 ]; then line+="$t=OK($(grep -c PASS <<<"$out")) "
    else line+="$t=FALLA[$(grep -m1 -oE '(FAIL [^:]*|ERROR: .{0,70})' <<<"$out" | head -1)] "; fi
  done; echo "  suites: $line"; }
dump(){ # copia de seguridad previa a un paso: datos y esquema de public/app_private/historial + políticas de storage
  local t0=$(now)
  pg_dump -d "$DB_URL" -Fc -n public -n app_private -n supabase_migrations -f "$RUN/dump_$1.pgc" 2>"$RUN/dump_$1.err" || { echo "  pg_dump FALLA"; cat "$RUN/dump_$1.err"; }
  $PSQL -tA -f $DIR/storage_policies_dump.sql > "$RUN/storage_policies_$1.sql"
  echo "  copia previa dump_$1.pgc ($(du -k "$RUN/dump_$1.pgc" | cut -f1) KB) en $(ms $t0 $(now))"; }
repair(){ supabase migration repair --status "$1" "${@:2}" --db-url "$DB_URL" --workdir "$DEPLOY" --yes >"$RUN/repair.out" 2>&1 \
  && echo "  historial: $1 ${*:2}" || { echo "  repair FALLA: $(grep -vi 'new version\|recommend' "$RUN/repair.out" | tail -2 | tr '\n' ' ')"; }; }
step(){ # step <id> <versión> <descripción>
  local id=$1 v=$2; echo; echo "## $id · $v · $3"
  dump "$id"; fp "pre_$id"
  local f=$(src $v); local t0=$(now)
  if $PSQL -1 -f "$f" > "$RUN/apply_$id.out" 2>&1; then echo "  aplicar: OK en $(ms $t0 $(now))"; else echo "  aplicar: FALLA en $(ms $t0 $(now))"; grep -m3 ERROR "$RUN/apply_$id.out"; fi
  grep -E 'NOTICE:.*(omit|PR #21|nada)' "$RUN/apply_$id.out" | sed 's/^/  /' | head -3
  t0=$(now); repair applied $v; echo "  registro en $(ms $t0 $(now))"
  $PSQL -c "NOTIFY pgrst, 'reload schema'"
  t0=$(now); suites; echo "  suites en $(ms $t0 $(now))"
  fp "post_$id"; echo "  $(fpdiff pre_$id post_$id)"; }
revert_check(){ # revert_check <id> <versión> <rollback-ref:path>
  local id=$1 v=$2; echo "  -- ensayo de reversión de $v"
  git show "$3" > "$RUN/down_$v.sql"; local t0=$(now)
  $PSQL -1 -f "$RUN/down_$v.sql" > "$RUN/down_$id.out" 2>&1 && echo "  revertir: OK en $(ms $t0 $(now))" || { echo "  revertir: FALLA"; grep -m3 ERROR "$RUN/down_$id.out"; }
  repair reverted $v; $PSQL -c "NOTIFY pgrst, 'reload schema'"
  fp "rev_$id"; echo "  $(fpdiff pre_$id rev_$id)"; suites
  t0=$(now); $PSQL -1 -f "$RUN/$v.sql" > "$RUN/reapply_$id.out" 2>&1 && echo "  reaplicar: OK en $(ms $t0 $(now))" || echo "  reaplicar: FALLA"
  repair applied $v; $PSQL -c "NOTIFY pgrst, 'reload schema'"
  fp "reapp_$id"; echo "  $(fpdiff post_$id reapp_$id)"; }

prepare_deploy_dir(){ rm -rf "$DEPLOY"; mkdir -p "$DEPLOY/supabase/migrations"
  cp "$W/supabase/config.toml" "$DEPLOY/supabase/"
  for f in $(git ls-tree --name-only $MAIN supabase/migrations/); do git show "$MAIN:$f" > "$DEPLOY/$f"; done
  git show "$B37:supabase/migrations/20261229030000_service_role_grants.sql" > "$DEPLOY/supabase/migrations/20261229030000_service_role_grants.sql"; }

case $PHASE in
base)
  echo "# Fase base · $(date -u +%FT%TZ) · PostgreSQL $($PSQL -tAc "select current_setting('server_version')") · main $(git rev-parse --short $MAIN) · #37 $(git rev-parse --short $B37)"
  t0=$(now)
  for f in $(git ls-tree --name-only $MAIN supabase/migrations/ | sort); do
    v=$(basename "$f" | cut -d_ -f1); [ "$v" -gt 20261211000000 ] && continue; [ "$v" = 20260831000000 ] && continue
    git show "$MAIN:$f" | $PSQL >/dev/null 2>"$RUN/base_$v.err" || { echo "FALLO $f"; cat "$RUN/base_$v.err"; exit 1; }
    echo "  aplicada $(basename $f)"; done
  $PSQL -f $DIR/00_emular_remoto.sql >/dev/null && echo "  emulación remota aplicada (assigned_tables, grants clásicos, historial de 8 versiones)"
  echo "  base construida en $(ms $t0 $(now))"
  prepare_deploy_dir
  fp base; cat "$RUN/fp_base.txt" | sed 's/^/  /'
  echo "  ACL tenants: $($PSQL -tAc "select relacl from pg_class where oid='public.tenants'::regclass")"
  echo "  ACL reservation_number_seq: $($PSQL -tAc "select relacl from pg_class where oid='public.reservation_number_seq'::regclass")"
  echo "  políticas de alta: $($PSQL -tAc "select string_agg(policyname, ', ' order by 1) from pg_policies where policyname like '%unrestricted%' or policyname like '%insert_public%'")"
  echo "  historial: $($PSQL -tAc "select string_agg(version, ' ' order by version) from supabase_migrations.schema_migrations")"
  echo "  supabase migration list (antes de reparar):"; supabase migration list --db-url "$DB_URL" --workdir "$DEPLOY" 2>&1 | grep -E '[0-9]{14}|Local' | sed 's/^/    /'
  echo "  suites en la base remota emulada:"; suites ;;
forward)
  echo "# Fase forward · $(date -u +%FT%TZ)"
  echo; echo "## P1 · reparar el historial"; dump P1; fp pre_P1; t0=$(now)
  repair applied 20260710120000 20260715000000 20260715100000 20260715200000 20260715300000 20260822000000 20260822010000 20260822020000 20261211000000
  echo "  en $(ms $t0 $(now))"; fp post_P1; echo "  $(fpdiff pre_P1 post_P1)"
  echo "  supabase migration list:"; supabase migration list --db-url "$DB_URL" --workdir "$DEPLOY" 2>&1 | grep -E '[0-9]{14}' | awk '{print "    "$0}' | head -40
  echo "  supabase db push --dry-run:"; supabase db push --dry-run --include-all --db-url "$DB_URL" --workdir "$DEPLOY" 2>&1 | grep -viE 'new version|recommend' | head -8 | sed 's/^/    /'
  step P2 20260831000000 "gemini_api_key"
  step P3 20261215000000 "service_read"
  step P4 20261215010000 "reservation_transitions"
  step P5 20261216000000 "ui_set_table_status"
  step P6 20261216100000 "web_form_read_grants"
  step P7 20261217000000 "ui_settings"
  step P8 20261217010000 "ui_tenant_settings_partial"
  step P9 20261229000000 "#30 tenant_isolation_hardening"
  revert_check P9 20261229000000 "$MAIN:supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql"
  step P10 20261229020000 "#35 table_groups_write_grants"
  revert_check P10 20261229020000 "$MAIN:supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql"
  step P11 20261229030000 "#37 service_role_grants"
  revert_check P11 20261229030000 "$B37:supabase/rollbacks/20261229030000_service_role_grants.down.sql"
  step P12 20261216010000 "revoke_tables_write (al final)"
  echo "  -- ensayo de reversión de laboratorio de 20261216010000"
  t0=$(now); $PSQL -1 -f $DIR/revert_20261216010000_lab.sql >/dev/null 2>&1 && echo "  revertir (lab): OK en $(ms $t0 $(now))" || echo "  revertir (lab): FALLA"
  repair reverted 20261216010000; fp rev_P12; echo "  $(fpdiff pre_P12 rev_P12)"
  $PSQL -1 -f "$RUN/20261216010000.sql" >/dev/null 2>&1; repair applied 20261216010000; $PSQL -c "NOTIFY pgrst, 'reload schema'"
  fp reapp_P12; echo "  $(fpdiff post_P12 reapp_P12)"
  echo; echo "## Estado final"; fp final; sed 's/^/  /' "$RUN/fp_final.txt"
  echo "  supabase migration list:"; supabase migration list --db-url "$DB_URL" --workdir "$DEPLOY" 2>&1 | grep -E '[0-9]{14}' | awk '{print "    "$0}' | tail -14 ;;
snapshot)  # snapshot <id>: copia y huella del estado actual (para ensayar restauraciones con datos)
  id=${2:?id}; dump "$id"; fp "pre_$id"; sed 's/^/  /' "$RUN/fp_pre_$id.txt" ;;
restore)
  FROM=${2:-P1}
  # Restauración completa en sitio con el rol postgres (sin superusuario, como en el remoto):
  # NO se borra el esquema public (arrastraría los privilegios por defecto de supabase_admin,
  # que postgres no puede recrear). Se vacía public objeto a objeto, se borran app_private y
  # el historial, y se restaura la copia con una lista filtrada (sin el esquema public ni los
  # privilegios por defecto de supabase_admin). Las políticas de storage se reponen aparte.
  echo "# Fase restore · $(date -u +%FT%TZ) · restauración completa desde dump_$FROM"
  fp before_restore; t0=$(now)
  $PSQL -q <<'SQL' 2>&1 | grep -vE 'NOTICE|DETAIL|DETALLE|drop cascades|^$' | head -5
DROP SCHEMA IF EXISTS app_private CASCADE;
DROP SCHEMA IF EXISTS supabase_migrations CASCADE;
DO $v$ DECLARE o record; BEGIN
  FOR o IN SELECT c.oid::regclass AS n FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p','v','m','f') LOOP
    EXECUTE format('DROP %s IF EXISTS %s CASCADE', CASE (SELECT relkind FROM pg_class WHERE oid=o.n) WHEN 'v' THEN 'VIEW' WHEN 'm' THEN 'MATERIALIZED VIEW' WHEN 'f' THEN 'FOREIGN TABLE' ELSE 'TABLE' END, o.n); END LOOP;
  FOR o IN SELECT c.oid::regclass AS n FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind='S' LOOP
    EXECUTE format('DROP SEQUENCE IF EXISTS %s CASCADE', o.n); END LOOP;
  FOR o IN SELECT p.oid::regprocedure AS n FROM pg_proc p WHERE p.pronamespace='public'::regnamespace AND p.prokind IN ('f','p') LOOP
    EXECUTE format('DROP ROUTINE IF EXISTS %s CASCADE', o.n); END LOOP;
  FOR o IN SELECT t.oid::regtype AS n FROM pg_type t WHERE t.typnamespace='public'::regnamespace AND t.typtype IN ('e','d','c') AND NOT EXISTS (SELECT FROM pg_class c WHERE c.reltype=t.oid) LOOP
    EXECUTE format('DROP TYPE IF EXISTS %s CASCADE', o.n); END LOOP;
END $v$;
SQL
  $PSQL -tAc "select format('DROP POLICY %I ON storage.objects;', policyname) from pg_policies where schemaname='storage'" | $PSQL >/dev/null
  pg_restore -l "$RUN/dump_$FROM.pgc" | grep -vE 'SCHEMA - public |COMMENT - SCHEMA public|ACL - SCHEMA public|DEFAULT ACL .* supabase_admin$' > "$RUN/restore.list"
  echo "  lista filtrada: $(grep -c . "$RUN/restore.list") entradas (excluidas: esquema public y privilegios por defecto de supabase_admin)"
  pg_restore -d "$DB_URL" --exit-on-error -L "$RUN/restore.list" "$RUN/dump_$FROM.pgc" > "$RUN/restore.out" 2>&1 && echo "  pg_restore: OK" || { echo "  pg_restore: FALLA"; grep -m5 -i error "$RUN/restore.out"; }
  $PSQL -f "$RUN/storage_policies_$FROM.sql" >/dev/null 2>&1 && echo "  políticas de storage repuestas"
  $PSQL -c "NOTIFY pgrst, 'reload schema'"
  echo "  restauración en $(ms $t0 $(now))"
  fp restored; echo "  $(fpdiff pre_$FROM restored)"
  diff "$RUN/fp_pre_$FROM.txt" "$RUN/fp_restored.txt" | sed 's/^/  /'
  echo "  suites tras restaurar (deben fallar igual que en la base remota emulada):"; suites ;;
esac
