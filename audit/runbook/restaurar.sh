#!/usr/bin/env bash
# =============================================================================
# Restauración completa desde una copia pg_dump en formato custom (-Fc) de los esquemas de la app
# (public, app_private, reservation_internal, supabase_migrations). Ver RUNBOOK.md §7.
#
# REGLAS OBLIGATORIAS (F4 del ensayo):
#   - NUNCA DROP SCHEMA public (ni pg_restore --clean sobre él): borraría los default privileges de
#     supabase_admin, que el rol postgres no puede recrear.
#   - pg_restore SOLO con la lista filtrada (sin el esquema public, su ACL/comentario, ni DEFAULT ACL de supabase_admin).
#   - Foto de los default privileges de supabase_admin antes y después; si difieren, PARAR y escalar.
#
# Conexión: variables estándar de libpq SIN contraseña en ficheros (PGHOST, PGPORT, PGUSER, PGDATABASE,
# PGSSLMODE). La contraseña la pide psql/pg_restore de forma interactiva (o, SOLO en el ensayo local,
# PGPASSWORD en la sesión). Uso:
#   bash audit/runbook/restaurar.sh <copia-descifrada.pgc> <directorio-de-trabajo-fuera-del-repo>
# =============================================================================
set -u -o pipefail
DUMP=${1:?copia .pgc descifrada}; WD=${2:?directorio de trabajo}; mkdir -p "$WD"
ts(){ date -u +%Y-%m-%dT%H:%M:%SZ; }
log(){ echo "[$(ts)] $*" | tee -a "$WD/restaurar.log"; }
die(){ log "PARADA: $*"; exit 3; }
PSQL="psql -X -q -v ON_ERROR_STOP=1"
DEFACL="select d.defaclobjtype::text||'|'||a.grantee::regrole::text||'|'||a.privilege_type from pg_default_acl d, aclexplode(d.defaclacl) a where d.defaclrole='supabase_admin'::regrole and d.defaclnamespace='public'::regnamespace order by 1"
log "== Restauración desde $(basename "$DUMP") ($(sha256sum < "$DUMP" | cut -c1-12)) · destino ${PGHOST:-?}:${PGPORT:-5432}"
pg_restore -l "$DUMP" > "$WD/lista_completa.txt" || die "la copia no es un pg_dump custom legible"
# 0) foto de los default privileges de supabase_admin
$PSQL -tAc "$DEFACL" > "$WD/defacl_supabase_admin_pre.txt" || die "no se pudo leer pg_default_acl"
log "default privileges de supabase_admin en public (antes): $(grep -c . "$WD/defacl_supabase_admin_pre.txt") entradas"
t0=$(date +%s%3N)
# 1) vaciar SIN borrar el esquema public
$PSQL <<'SQL' 2>&1 | grep -vE 'NOTICE|DETAIL|drop cascades|^$' | head -5
DROP SCHEMA IF EXISTS app_private CASCADE;
DROP SCHEMA IF EXISTS reservation_internal CASCADE;
DROP SCHEMA IF EXISTS rollback_archive CASCADE;
DROP SCHEMA IF EXISTS supabase_migrations CASCADE;
DO $v$ DECLARE o record; BEGIN
  FOR o IN SELECT c.oid::regclass AS n, c.relkind FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind IN ('r','p','v','m','f') LOOP
    EXECUTE format('DROP %s IF EXISTS %s CASCADE', CASE o.relkind WHEN 'v' THEN 'VIEW' WHEN 'm' THEN 'MATERIALIZED VIEW' WHEN 'f' THEN 'FOREIGN TABLE' ELSE 'TABLE' END, o.n); END LOOP;
  FOR o IN SELECT c.oid::regclass AS n FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind='S' LOOP
    EXECUTE format('DROP SEQUENCE IF EXISTS %s CASCADE', o.n); END LOOP;
  FOR o IN SELECT p.oid::regprocedure AS n FROM pg_proc p WHERE p.pronamespace='public'::regnamespace AND p.prokind IN ('f','p') LOOP
    EXECUTE format('DROP ROUTINE IF EXISTS %s CASCADE', o.n); END LOOP;
  FOR o IN SELECT t.oid::regtype AS n FROM pg_type t WHERE t.typnamespace='public'::regnamespace AND t.typtype IN ('e','d','c') AND NOT EXISTS (SELECT FROM pg_class c WHERE c.reltype=t.oid) LOOP
    EXECUTE format('DROP TYPE IF EXISTS %s CASCADE', o.n); END LOOP;
END $v$;
SQL
# 2) lista filtrada y pg_restore
grep -vE 'SCHEMA - public |COMMENT - SCHEMA public|ACL - SCHEMA public|DEFAULT ACL .* supabase_admin$' "$WD/lista_completa.txt" > "$WD/lista_filtrada.txt"
log "lista filtrada: $(grep -vc '^;' "$WD/lista_filtrada.txt") entradas de $(grep -vc '^;' "$WD/lista_completa.txt")"
pg_restore --exit-on-error -L "$WD/lista_filtrada.txt" -d "${PGDATABASE:-postgres}" "$DUMP" > "$WD/pg_restore.out" 2>&1 || { grep -m5 -i error "$WD/pg_restore.out" | tee -a "$WD/restaurar.log"; die "pg_restore falló"; }
$PSQL -c "NOTIFY pgrst, 'reload schema'" >/dev/null
log "pg_restore OK en $(( $(date +%s%3N)-t0 )) ms"
# 3) comprobación obligatoria de los default privileges de supabase_admin
$PSQL -tAc "$DEFACL" > "$WD/defacl_supabase_admin_post.txt"
if [ -s "$WD/defacl_supabase_admin_pre.txt" ] && diff -q "$WD/defacl_supabase_admin_pre.txt" "$WD/defacl_supabase_admin_post.txt" >/dev/null; then
  log "default privileges de supabase_admin: intactos ($(grep -c . "$WD/defacl_supabase_admin_post.txt") entradas)"
else die "los default privileges de supabase_admin han cambiado o están vacíos: escalar al Líder Técnico"; fi
log "Siguiente paso: comparar la huella (ventana.sh --fingerprint restaurada) con la huella previa a la ventana (S01 pre)."
