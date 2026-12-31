#!/usr/bin/env bash
# =============================================================================
# Ventana de despliegue de Supabase · P0 #25 (mesaManager)
# Guion único, idempotente y reanudable. Ver audit/runbook/RUNBOOK.md.
#
# Modos:
#   --check                 solo lectura local: herramientas, plan, ficheros y hashes. No conecta a ninguna BD.
#   --rehearse              ensayo contra una BD LOCAL (VENTANA_DB_URL en el entorno; solo 127.0.0.1/localhost).
#   --execute-remote        ventana real contra el proyecto enlazado (ssxurxarttjmgrvlpcfe). Exige
#                           VENTANA_CONFIRMAR_REMOTO=ssxurxarttjmgrvlpcfe y confirmación interactiva.
#   --revert <paso>         revierte un paso con su script de reversión (mismo destino y confirmaciones del modo).
#   --fingerprint <etiqueta> solo calcula y muestra la huella del destino (lectura; mismas confirmaciones del modo).
# Opciones:
#   --migrations-dir <dir>  carpeta con las migraciones (por defecto supabase/migrations del repositorio)
#   --plan A|B              B (por defecto): main (S16 #54, S17 #55, S18 #62, S19 #77; S20 y S21 puertas).
#                           A (contingencia): solo main 64b2406 (S16 puerta revoke). Ver RUNBOOK §1.
#   --expected <fichero>    huellas esperadas (por defecto audit/runbook/huellas-esperadas-<plan>.txt)
#   --run-dir <dir>         registro y estado (por defecto $TEMP/ventana-p025; SIEMPRE fuera del repositorio)
#   --until <paso>          parar (con éxito) tras ese paso
#   --include-revoke        habilita los pasos con puerta (plan A: S16 revoke_tables_write; plan B: S20 revoke_tables_write y
#                           S21 revoke de escrituras de authenticated); cada uno pide su confirmación. Con --until S20 se para entre ambos
#   --record-expected       (solo --rehearse) escribe las huellas observadas en --expected en lugar de compararlas
#   --fail-at <paso>        (solo --rehearse) inyecta un fallo SQL en ese paso para el ensayo negativo
#   --after-step-hook <cmd> (solo --rehearse) ejecuta "<cmd> <paso>" tras cada paso correcto (p. ej. suites SQL)
#
# Windows: ejecutar desde Git Bash en la raíz del repositorio:
#   bash audit/runbook/ventana.sh --check
# Requisitos: bash, coreutils (sha256sum, md5sum), awk, Supabase CLI (2.108 ensayada), Docker en marcha
# (la CLI usa contenedores para pg_dump). Sin credenciales en ficheros: la CLI ya está autenticada.
# =============================================================================
set -u -o pipefail
export LC_ALL=C

PROJECT_REF=ssxurxarttjmgrvlpcfe
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$(cd "$HERE/../.." && pwd)
MODE=""; MIGDIR="$REPO/supabase/migrations"; EXPECTED=""; PLAN_ID=B
RUN_DIR="${TEMP:-/tmp}/ventana-p025"; UNTIL=""; INCLUDE_REVOKE=0; RECORD=0; FAIL_AT=""; REVERT_STEP=""; FP_TAG=""; HOOK=""
SCHEMAS="public,app_private,reservation_internal"

# Versiones registradas en el remoto antes de la ventana (8) y versiones presentes en el esquema sin registrar (9).
BASE_VERSIONS="20260630000000 20260630000001 20260630000002 20260701000001 20260708000000 20260708120000 20260710100000 20261215121301"
REPAIR_VERSIONS="20260710120000 20260715000000 20260715100000 20260715200000 20260715300000 20260822000000 20260822010000 20260822020000 20261211000000"

# Plan: id|tipo|versión|fichero|sha256 (sin \r)|reversión (ruta relativa al repo o -)|descripción
#   tipo: repair (registrar sin ejecutar) · marker (comprobar registro) · apply · gated (apply con puerta)
PLAN_COMMON=$(cat <<'EOF'
S01|repair|-|-|-|-|Reparar el registro: 9 versiones presentes sin registrar
S02|marker|20261215121301|20261215121301_add_waiter_assigned_tables.sql|@20261215121301|-|Marcador #42 (ya registrado en remoto; solo se comprueba)
S03|apply|20260831000000|20260831000000_add_tenant_gemini_api_key.sql|@20260831000000|-|tenants.gemini_api_key
S04|apply|20261215000000|20261215000000_service_read.sql|@20261215000000|-|service_read
S05|apply|20261215010000|20261215010000_reservation_transitions.sql|@20261215010000|-|reservation_transitions
S06|apply|20261216000000|20261216000000_ui_set_table_status.sql|@20261216000000|-|ui_set_table_status
S07|apply|20261216100000|20261216100000_web_form_read_grants.sql|@20261216100000|-|web_form_read_grants
S08|apply|20261217000000|20261217000000_ui_settings.sql|@20261217000000|-|ui_settings
S09|apply|20261217010000|20261217010000_ui_tenant_settings_partial.sql|@20261217010000|-|ui_settings parcial
S10|apply|20261229000000|20261229000000_tenant_isolation_hardening.sql|@20261229000000|supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql|#30 aislamiento de restaurantes
S11|apply|20261229020000|20261229020000_table_groups_write_grants.sql|@20261229020000|supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql|#35 grants de unir mesas
S12|apply|20261229030000|20261229030000_service_role_grants.sql|@20261229030000|supabase/rollbacks/20261229030000_service_role_grants.down.sql|#37 service_role
S13|apply|20261229100000|20261229100000_ui_floor_editor_rpcs.sql|@20261229100000|supabase/rollbacks/20261229100000_ui_floor_editor_rpcs.down.sql|#43 RPC del editor del plano
S14|apply|20261229120000|20261229120000_ui_update_reservation.sql|@20261229120000|supabase/rollbacks/20261229120000_ui_update_reservation.down.sql|#49 ui_update_reservation (editar reservas por RPC)
S15|apply|20261229130000|20261229130000_ui_delete_reservation.sql|@20261229130000|supabase/rollbacks/20261229130000_ui_delete_reservation.down.sql|#50 ui_delete_reservation (borrar reservas por RPC)
EOF
)
# Plan A (contingencia): la puerta va justo después de #50.
PLAN_TAIL_A=$(cat <<'EOF'
S16|gated|20261216010000|20261216010000_revoke_tables_write.sql|@20261216010000|audit/runbook/rollbacks/20261216010000_revoke_tables_write.down.sql|revoke_tables_write (SOLO con la web nueva desplegada)
EOF
)
# Plan B: main (#54 y #55 integradas), después las RPC de ajustes/personal/plano/importador (#62) y dos puertas:
# revoke_tables_write (S20) y la retirada de las escrituras directas clásicas de authenticated (S21, #63).
# S19 (#77, versión 20261230050000) va antes de las puertas: no retira nada.
PLAN_TAIL_B=$(cat <<'EOF'
S16|apply|20261230010000|20261230010000_reservation_commitments.sql|@20261230010000|supabase/rollbacks/20261230010000_reservation_commitments.down.sql|#54 (sustituye a #46/#21/#32) asignaciones físicas, claves idempotentes, ui_update_reservation ampliada
S17|apply|20261230020000|20261230020000_ui_create_reservation_tables.sql|@20261230020000|supabase/rollbacks/20261230020000_ui_create_reservation_tables.down.sql|#55 (sustituye a #51) ui_create_reservation: restaurante de sala/mesas/grupo y table_ids
S18|apply|20261230030000|20261230030000_ui_settings_write_rpcs.sql|@20261230030000|supabase/rollbacks/20261230030000_ui_settings_write_rpcs.down.sql|#62 RPC de ajustes, personal, plano e importador (no retira nada)
S19|apply|20261230050000|20261230050000_ui_delete_waiter_inactive.sql|@20261230050000|supabase/rollbacks/20261230050000_ui_delete_waiter_inactive.down.sql|#77 ui_delete_waiter solo borra personal inactivo (no retira nada)
S20|gated|20261216010000|20261216010000_revoke_tables_write.sql|@20261216010000|audit/runbook/rollbacks/20261216010000_revoke_tables_write.down.sql|revoke_tables_write (SOLO con la web nueva desplegada)
S21|gated|20261230040000|20261230040000_revoke_authenticated_writes.sql|@20261230040000|supabase/rollbacks/20261230040000_revoke_authenticated_writes.down.sql|#63 revoke de escrituras directas de authenticated (SOLO con la web y el Android de #62 desplegados)
EOF
)
# #19 no añade migraciones: no tiene paso.
# Excluidas explícitamente: si aparecen en la carpeta se IGNORAN con aviso y nunca se copian ni se aplican.
EXCLUDED=$(cat <<'EOF'
20261229010000_ui_create_reservation_overlap.sql|#32 cerrada sin integrar; la sustituye #54
20261216000000_reservation_checkout.sql|#14 colisiona con 20261216000000_ui_set_table_status (renombrado propuesto: 20261230000000)
20261218000000_reservation_commitments.sql|versión antigua de #21; #54 la renombra a 20261230010000
20261229040000_reservation_commitments.sql|versión de #46 (cerrada); #54 la renombra a 20261230010000
20261229050000_ui_create_reservation_tables.sql|versión de #51 (cerrada); #55 la renombra a 20261230020000
EOF
)
# Hashes sha256 (contenido sin \r) de los ficheros ensayados. Si un fichero cambia, hay que reensayar.
HASHES=$(cat <<'EOF'
20261215121301|f571f031decd10707d0b4166704064b0c34cc323734937a7b4e0cb80bee755b1
20260831000000|a664585d6839eb429a3c18729eb128e8adee6d99219d2e0adbdd2807758ffa81
20261215000000|7aa6999b2011da94d11e942034d0f16f2d7ab9866103622a4c2a9dd80c38665d
20261215010000|6277b7083dbd72ebb052056345292c6981769f7bee2a5591894f698d64d1c5aa
20261216000000|b2c81620ea5cd54b235382fe99106a2e65e245c44e341184390a2d799eab90c0
20261216100000|e386d7178ff94440fffef8f149f90b9455bbc584e70cb86a00270da0a184140a
20261217000000|342d944de3e1f8aa25edaf42ee1beb15d851578796f04e87c8c8caafe7f539d3
20261217010000|5f120a2d0363b5ea17cef1177eef99eddd4e892c5d2d93f0ad6002ddc2420939
20261229000000|76a11fba3ff332cdcfa747ca41ffe514755ee88f761cbef3c044ab1b1ba8871c
20261229020000|21d0db6103f4968b77ce58b7166c6220de2633d554973471597df9c26f5ef85b
20261229030000|08807351a6bc83740d70388a0553d409423cdf71b82a0d6a409e7c38febe60e6
20261229100000|4194fa9bfcc10c380bb770ad9efa35ceb11838496702e4ed047c3a53f94ce029
20261229120000|0d86493d85c3ead61a2cb82f6d14a4e2873c19bb8133afe2b23e945980462bbe
20261229130000|9d4b81f918ef8d776bbcb8c1876e015791d60e7109bc4bae1f4c5eb91dce7d90
20261230010000|45246a0a75dc39265af5f6899a6a4cb23f7fd43c12c31e8e464afe2aec128937
20261230020000|f2c7feee11666786e8029effb3924396a3ecde06a4270204669d34668608bb4d
20261216010000|8ce61f6bbe83b8b51085d38caa3cdda7a385debd06a10011714caadfa7f1adc8
20261230030000|e26c0268c3aaa2477fe8ec095d40c7c5e26e585b6cd7e6d747b67cfb12860990
20261230040000|a9328b303f6baeef357caceda67a09c70fa674442942bd5a37ec26cec4d16575
20261230050000|83e789a7adee579c768aa3c53c40814ebd81cc999658063ef4c2762b73eb94fd
EOF
)

# ----------------------------------------------------------------------------- utilidades
ts(){ date -u +%Y-%m-%dT%H:%M:%SZ; }
now_ms(){ date +%s%3N; }
sanitize(){ sed -E -e 's#postgres(ql)?://[^[:space:]"]+#<url-oculta>#g' -e 's#eyJ[A-Za-z0-9_-]{10,}(\.[A-Za-z0-9_-]+)*#<jwt-oculto>#g' -e 's#sb_(secret|publishable)_[A-Za-z0-9_-]+#<clave-oculta>#g' -e 's#(PGPASSWORD|password)=[^[:space:]]+#\1=<oculto>#Ig'; }
log(){ local m; m="[$(ts)] $*"; echo "$m"; echo "$m" >> "$LOG"; }   # mensajes propios: nunca llevan URL ni claves; la salida de la CLI pasa por sanitize
die(){ log "PARADA: $*"; log "No se reintenta ni se avanza. Consultar RUNBOOK.md, sección «Si el guion para»."; echo "PARADA|$(ts)|$CUR_STEP|$*" >> "$STATE"; exit 3; }
usage(){ sed -n '2,35p' "$0"; exit 2; }
plan_field(){ awk -F'|' -v id="$1" -v f="$2" '$1==id{print $f}' <<<"$PLAN"; }
hash_of(){ awk -F'|' -v v="$1" '$1==v{print $2}' <<<"$HASHES"; }
file_hash(){ tr -d '\r' < "$1" | sha256sum | cut -d' ' -f1; }
steps(){ awk -F'|' '{print $1}' <<<"$PLAN"; }

while [ $# -gt 0 ]; do case $1 in
  --check) MODE=check;; --rehearse) MODE=rehearse;; --execute-remote) MODE=remote;;
  --revert) REVERT_STEP=${2:?}; shift;; --fingerprint) FP_TAG=${2:?}; shift;; --after-step-hook) HOOK=${2:?}; shift;;
  --plan) PLAN_ID=${2:?}; shift;;
  --migrations-dir) MIGDIR=$(cd "${2:?}" && pwd); shift;; --expected) EXPECTED=${2:?}; shift;;
  --run-dir) RUN_DIR=${2:?}; shift;; --until) UNTIL=${2:?}; shift;;
  --include-revoke) INCLUDE_REVOKE=1;; --record-expected) RECORD=1;; --fail-at) FAIL_AT=${2:?}; shift;;
  -h|--help) usage;; *) echo "Opción desconocida: $1"; usage;; esac; shift; done
[ -n "$MODE" ] || usage
case $PLAN_ID in A) PLAN="$PLAN_COMMON"$'\n'"$PLAN_TAIL_A";; B) PLAN="$PLAN_COMMON"$'\n'"$PLAN_TAIL_B";; *) echo "--plan A|B"; exit 2;; esac
[ -n "$EXPECTED" ] || EXPECTED="$HERE/huellas-esperadas-$PLAN_ID.txt"
case "$(cd "$RUN_DIR" 2>/dev/null && pwd || echo "$RUN_DIR")" in "$REPO"*) echo "El directorio de trabajo debe estar FUERA del repositorio"; exit 2;; esac
mkdir -p "$RUN_DIR"; LOG="$RUN_DIR/ventana.log"; STATE="$RUN_DIR/estado.txt"; CUR_STEP="-"
[ "$MODE" != rehearse ] && { [ $RECORD = 1 ] || [ -n "$FAIL_AT" ] || [ -n "$HOOK" ]; } && { echo "--record-expected y --fail-at solo valen en --rehearse"; exit 2; }

# ----------------------------------------------------------------------------- comprobaciones locales (paso 0)
check_local(){
  log "== Paso 0 · comprobaciones locales · modo $MODE · plan $PLAN_ID"
  log "repositorio: $(git -C "$REPO" rev-parse --abbrev-ref HEAD 2>/dev/null) @ $(git -C "$REPO" rev-parse --short HEAD 2>/dev/null) · migraciones: $MIGDIR"
  log "directorio de trabajo (fuera del repo): $RUN_DIR"
  command -v supabase >/dev/null || die "falta la CLI de Supabase"
  log "Supabase CLI $(supabase --version 2>/dev/null | head -1) (ensayada: 2.108.0)"
  docker version --format '{{.Server.Version}}' >/dev/null 2>&1 && log "Docker $(docker version --format '{{.Server.Version}}' 2>/dev/null)" || die "Docker no responde (la CLI lo necesita para pg_dump)"
  for t in sha256sum md5sum awk sed; do command -v $t >/dev/null || die "falta $t"; done
  local bad=0 f v h
  # Ficheros del plan: presentes y con el hash ensayado
  for s in $(steps); do
    f=$(plan_field $s 4); [ "$f" = - ] && continue; v=$(plan_field $s 3)
    if [ ! -f "$MIGDIR/$f" ]; then log "  $s FALTA $f"; bad=1; continue; fi
    h=$(file_hash "$MIGDIR/$f")
    if [ "$h" = "$(hash_of $v)" ]; then log "  $s ok $f (sha256 ${h:0:12})"; else log "  $s HASH DISTINTO $f (${h:0:12} frente a $(hash_of $v | cut -c1-12)): reensayar antes de la ventana"; bad=1; fi
    r=$(plan_field $s 6); [ "$r" != - ] && [ ! -f "$REPO/$r" ] && { log "  $s falta la reversión $r"; bad=1; }
  done
  # Excluidas e intrusas
  local known="$(awk -F'|' '$4!="-"{print $4}' <<<"$PLAN")"
  for p in "$MIGDIR"/*.sql; do f=$(basename "$p"); v=${f%%_*}
    if grep -qx "$f" <<<"$known"; then continue; fi
    if why=$(awk -F'|' -v f="$f" '$1==f{print $2}' <<<"$EXCLUDED") && [ -n "$why" ]; then log "  EXCLUIDA (se ignora, no se copia): $f · $why"; continue; fi
    if grep -qw "$v" <<<"$BASE_VERSIONS $REPAIR_VERSIONS"; then continue; fi
    log "  RECHAZADA: $f no está en el plan ni en la lista de excluidas"; bad=1
  done
  for v in $BASE_VERSIONS $REPAIR_VERSIONS; do ls "$MIGDIR"/${v}_*.sql >/dev/null 2>&1 || { log "  falta el fichero de la versión ya registrada $v"; bad=1; }; done
  [ -f "$EXPECTED" ] && log "huellas esperadas: $EXPECTED ($(grep -c . "$EXPECTED") líneas)" || { [ $RECORD = 1 ] || { log "  faltan las huellas esperadas $EXPECTED"; bad=1; }; }
  if [ -n "${VENTANA_COPIA:-}" ]; then
    [ -f "$VENTANA_COPIA" ] || die "no existe la copia indicada en VENTANA_COPIA"
    [ -n "${VENTANA_COPIA_SHA256:-}" ] || die "falta VENTANA_COPIA_SHA256 (hash de la copia cifrada que da el Líder Técnico)"
    h=$(sha256sum < "$VENTANA_COPIA" | cut -d' ' -f1)   # se calcula el hash del fichero cifrado; no se descifra
    [ "$h" = "$VENTANA_COPIA_SHA256" ] && log "copia cifrada presente y con el hash esperado (${h:0:12}); no se descifra" || die "el hash de la copia cifrada no coincide"
  elif [ "$MODE" = remote ]; then die "en remoto hay que indicar VENTANA_COPIA y VENTANA_COPIA_SHA256 (copia cifrada previa)"; fi
  [ $bad = 0 ] || die "comprobaciones locales con errores"
  log "Plan:"; while IFS='|' read -r s t v f _ r d; do log "  $s [$t] ${v/-/      -      } $d"; done <<<"$PLAN"
}

# ----------------------------------------------------------------------------- destino
TARGET=(); WORK=""
setup_target(){
  WORK="$RUN_DIR/workdir"; mkdir -p "$WORK/supabase/migrations"
  if [ "$MODE" = rehearse ]; then
    [ -n "${VENTANA_DB_URL:-}" ] || die "falta VENTANA_DB_URL en el entorno (BD local de ensayo)"
    case "$VENTANA_DB_URL" in *@127.0.0.1:*|*@localhost:*) ;; *) die "--rehearse solo admite BD locales (127.0.0.1/localhost)";; esac
    TARGET=(--db-url "$VENTANA_DB_URL")
    # La CLI trata la URL como local (sin TLS) solo si coincide con [db].port del config.toml.
    local port; port=$(sed -E 's#.*@[^:/]+:([0-9]+)/.*#\1#' <<<"$VENTANA_DB_URL")
    printf 'project_id = "ventana-ensayo"\n[db]\nport = %s\n' "$port" > "$WORK/supabase/config.toml"
  else
    [ "${VENTANA_CONFIRMAR_REMOTO:-}" = "$PROJECT_REF" ] || die "falta VENTANA_CONFIRMAR_REMOTO=$PROJECT_REF"
    [ -t 0 ] || die "--execute-remote exige una terminal interactiva"
    echo "Vas a ejecutar la ventana contra el proyecto $PROJECT_REF. Escribe el project_ref para continuar:"; read -r a
    [ "$a" = "$PROJECT_REF" ] || die "confirmación (project_ref) incorrecta"
    echo "Escribe EJECUTAR VENTANA para confirmar:"; read -r a; [ "$a" = "EJECUTAR VENTANA" ] || die "confirmación incorrecta"
    log "confirmación interactiva recibida para $PROJECT_REF"
    printf 'project_id = "ventana-remoto"\n' > "$WORK/supabase/config.toml"
    if [ ! -f "$WORK/supabase/.temp/project-ref" ] || [ "$(cat "$WORK/supabase/.temp/project-ref")" != "$PROJECT_REF" ]; then
      log "supabase link --project-ref $PROJECT_REF (directorio temporal fuera del repo; la contraseña, si se pide, solo se teclea)"
      supabase link --project-ref "$PROJECT_REF" --workdir "$WORK" 2>&1 | sanitize | tee -a "$LOG" >/dev/null || die "supabase link falló"
    fi
    [ "$(cat "$WORK/supabase/.temp/project-ref" 2>/dev/null)" = "$PROJECT_REF" ] || die "el directorio temporal no está enlazado a $PROJECT_REF"
    TARGET=(--linked)
  fi
}

# ----------------------------------------------------------------------------- huella
registered(){ supabase migration list "${TARGET[@]}" --workdir "$WORK" 2>/dev/null | awk -F'|' 'NF>=3{gsub(/ /,"",$2); if ($2 ~ /^[0-9]{14}$/) print $2}' | sort; }
fingerprint(){ # fingerprint <etiqueta> -> $RUN_DIR/fp_<etiqueta>.txt (cat|md5|n)
  local tag=$1 d="$RUN_DIR/dump_$1.sql" out="$RUN_DIR/fp_$1.txt"
  supabase db dump "${TARGET[@]}" --workdir "$WORK" -s "$SCHEMAS" -f "$d" > "$RUN_DIR/dump.out" 2>&1 || { sanitize < "$RUN_DIR/dump.out" | tail -3 | tee -a "$LOG"; die "no se pudo volcar el esquema para la huella"; }
  awk -f "$HERE/huella-dump.awk" "$d" > "$RUN_DIR/fp_$1.stmts"
  { for c in acl policies functions secdef columns triggers schemas; do
      awk -F'\t' -v c=$c '$1==c{print $2}' "$RUN_DIR/fp_$1.stmts" | sort > "$RUN_DIR/fp.tmp"
      echo "$c|$(md5sum < "$RUN_DIR/fp.tmp" | cut -c1-32)|$(grep -c . "$RUN_DIR/fp.tmp")"; done
    registered > "$RUN_DIR/fp.tmp"; echo "history|$(md5sum < "$RUN_DIR/fp.tmp" | cut -c1-32)|$(grep -c . "$RUN_DIR/fp.tmp")"; } > "$out"
  rm -f "$RUN_DIR/fp.tmp"
}
expect_fp(){ # expect_fp <paso> <pre|post|rev> <etiqueta> [fase alternativa aceptada]
  local s=$1 ph=$2 tag=$3 alt=${4:-}
  if [ $RECORD = 1 ]; then sed "s/^/$s|$ph|/" "$RUN_DIR/fp_$tag.txt" >> "$REC_OUT"; log "  huella $ph registrada: $(cut -d'|' -f1,3 "$RUN_DIR/fp_$tag.txt" | tr '\n' ' ')"; return 0; fi
  awk -F'|' -v s=$s -v p=$ph '$1==s && $2==p{print $3"|"$4"|"$5}' "$EXPECTED" > "$RUN_DIR/exp.tmp"
  [ -s "$RUN_DIR/exp.tmp" ] || die "no hay huella esperada para $s/$ph"
  if diff -q "$RUN_DIR/exp.tmp" "$RUN_DIR/fp_$tag.txt" >/dev/null; then log "  huella $ph = esperada ($(cut -d'|' -f1,3 "$RUN_DIR/fp_$tag.txt" | tr '\n' ' '))"
  elif [ -n "$alt" ] && awk -F'|' -v s=$s -v p=$alt '$1==s && $2==p{print $3"|"$4"|"$5}' "$EXPECTED" | diff -q - "$RUN_DIR/fp_$tag.txt" >/dev/null 2>&1 \
       && grep -q "^$s|$alt|" "$EXPECTED"; then
    log "  huella $ph = «$alt» ensayada de $s (estado tras revertir el paso): se acepta como punto de partida"
  else log "  huella $ph DISTINTA de la esperada:"; diff "$RUN_DIR/exp.tmp" "$RUN_DIR/fp_$tag.txt" | sanitize | sed 's/^/      /' | tee -a "$LOG" >/dev/null
    die "la huella $ph de $s no coincide (dump en $RUN_DIR/dump_$tag.sql)"; fi
}

# ----------------------------------------------------------------------------- acciones
stage_workdir(){ # migraciones = registradas + (opcional) una nueva; nunca excluidas
  local v f
  rm -f "$WORK/supabase/migrations/"*.sql
  for v in $(registered) "$@"; do
    f=$(ls "$MIGDIR"/${v}_*.sql 2>/dev/null | while read -r p; do b=$(basename "$p"); awk -F'|' -v f="$b" '$1==f{x=1} END{exit x}' <<<"$EXCLUDED" && echo "$p"; done | head -1)
    [ -n "$f" ] || die "no hay fichero (no excluido) para la versión $v"
    cp "$f" "$WORK/supabase/migrations/"
  done
}
push_one(){ # push_one <paso> <versión> <fichero>
  local s=$1 v=$2 f=$3
  [ "$(file_hash "$MIGDIR/$f")" = "$(hash_of $v)" ] || die "el hash de $f no es el ensayado"
  stage_workdir "$v"
  if [ "$s" = "$FAIL_AT" ]; then printf '\n-- FALLO INYECTADO (ensayo negativo)\nSELECT 1/0;\n' >> "$WORK/supabase/migrations/$f"; log "  (ensayo negativo: fallo inyectado en $f)"; fi
  supabase db push "${TARGET[@]}" --workdir "$WORK" --include-all --yes > "$RUN_DIR/push_$s.out" 2>&1; rc=$?
  sanitize < "$RUN_DIR/push_$s.out" | grep -vE 'new version|recommend|^$' | sed 's/^/      /' | tee -a "$LOG" >/dev/null
  [ $rc = 0 ] || die "db push de $f falló (rc=$rc)"
  [ "$(grep -c '^Applying migration' "$RUN_DIR/push_$s.out")" = 1 ] && grep -q "Applying migration $f" "$RUN_DIR/push_$s.out" || die "db push no aplicó exactamente $f"
}
run_step(){
  local s=$1 t v f t0 d
  t=$(plan_field $s 2); v=$(plan_field $s 3); f=$(plan_field $s 4); d=$(plan_field $s 7); CUR_STEP=$s
  log "== $s · $d"
  t0=$(now_ms); fingerprint "${s}_pre"; local tfp=$(( $(now_ms)-t0 ))
  expect_fp $s pre "${s}_pre" rev
  if [ "$t" = gated ]; then
    [ $INCLUDE_REVOKE = 1 ] || { log "  PUERTA: $s no se ejecuta sin --include-revoke (solo con la web nueva desplegada). Fin sin cambios."; echo "PUERTA|$(ts)|$s" >> "$STATE"; exit 0; }
    if [ "$MODE" = remote ]; then
      [ "${VENTANA_CONFIRMAR_REVOKE:-}" = si ] || die "falta VENTANA_CONFIRMAR_REVOKE=si para $s"
      local phrase question
      if [ "$v" = 20261230040000 ]; then
        question="¿La web Y la app Android de #62 están desplegadas y verificadas (ajustes, personal, plano e importador)?"; phrase="REVOCAR ESCRITURAS DIRECTAS"
      else
        question="¿La web nueva (#43) está desplegada y verificada en producción?"; phrase="REVOCAR ESCRITURA DE MESAS"
      fi
      echo "$question Escribe $phrase:"; read -r a
      [ "$a" = "$phrase" ] || die "confirmación de la puerta incorrecta"
    fi
    log "  puerta abierta para $s"
  fi
  t0=$(now_ms)
  case $t in
    repair) stage_workdir $REPAIR_VERSIONS   # la CLI exige los ficheros locales de las versiones a registrar
            supabase migration repair --status applied $REPAIR_VERSIONS "${TARGET[@]}" --workdir "$WORK" --yes > "$RUN_DIR/repair.out" 2>&1 || { sanitize < "$RUN_DIR/repair.out" | tail -3 | tee -a "$LOG"; die "repair falló"; }
            [ "$s" = "$FAIL_AT" ] && die "fallo inyectado (ensayo negativo) en $s";;
    marker) registered | grep -qx "$v" || die "el marcador $v no está registrado en el destino"
            [ "$(file_hash "$MIGDIR/$f")" = "$(hash_of $v)" ] || die "el hash del marcador no es el ensayado";;
    apply|gated) push_one $s $v $f;;
  esac
  local tap=$(( $(now_ms)-t0 ))
  t0=$(now_ms); fingerprint "${s}_post"; tfp=$(( tfp + $(now_ms)-t0 ))
  expect_fp $s post "${s}_post"
  log "  tiempos: acción ${tap} ms · huellas ${tfp} ms"
  echo "HECHO|$(ts)|$s|${tap}ms" >> "$STATE"
  if [ -n "$HOOK" ]; then t0=$(now_ms); $HOOK "$s" 2>&1 | sanitize | sed 's/^/      /' | tee -a "$LOG" >/dev/null; log "  hook tras $s en $(( $(now_ms)-t0 )) ms"; fi
}

revert_step(){
  local s=$1 v r f stamp
  v=$(plan_field $s 3); r=$(plan_field $s 6); CUR_STEP="revert-$s"
  [ -n "$v" ] || die "paso desconocido $s"
  [ "$r" != - ] || die "$s no tiene script de reversión: restaurar desde la copia (RUNBOOK.md)"
  registered | grep -qx "$v" || die "$s ($v) no está aplicado en el destino"
  log "== Revertir $s con $r"
  fingerprint "rev_${s}_pre"
  # La CLI solo ejecuta SQL como migración: la reversión se aplica como migración temporal y luego se
  # desregistran la temporal y la versión revertida.
  stamp="20991231$(date -u +%H%M%S)"   # versión temporal, nunca colisiona con migraciones reales
  stage_workdir; f="${stamp}_revert_${s}.sql"; cp "$REPO/$r" "$WORK/supabase/migrations/$f"
  supabase db push "${TARGET[@]}" --workdir "$WORK" --include-all --yes > "$RUN_DIR/revert_$s.out" 2>&1 || { sanitize < "$RUN_DIR/revert_$s.out" | tail -5 | tee -a "$LOG"; die "la reversión de $s falló"; }
  supabase migration repair --status reverted "$stamp" "$v" "${TARGET[@]}" --workdir "$WORK" --yes > "$RUN_DIR/repair.out" 2>&1 || die "no se pudo desregistrar $stamp/$v"
  fingerprint "rev_${s}_post"
  # Huella esperada tras revertir: la «rev» ensayada si existe (p. ej. #30 deja app_private), si no la «pre» del paso.
  if [ $RECORD = 1 ]; then expect_fp $s rev "rev_${s}_post"
  elif grep -q "^$s|rev|" "$EXPECTED"; then expect_fp $s rev "rev_${s}_post"
  else expect_fp $s pre "rev_${s}_post"; fi
  echo "REVERTIDO|$(ts)|$s" >> "$STATE"
}

# ----------------------------------------------------------------------------- principal
log "#### ventana.sh · modo $MODE · $(ts)"
check_local
[ "$MODE" = check ] && { log "Comprobación terminada sin conectar a ninguna base de datos."; exit 0; }
setup_target
REC_OUT="$EXPECTED.new"; [ $RECORD = 1 ] && rm -f "$EXPECTED.new"
if [ -n "$FP_TAG" ]; then fingerprint "$FP_TAG"; sanitize < "$RUN_DIR/fp_$FP_TAG.txt" | tee -a "$LOG"; exit 0; fi
if [ -n "$REVERT_STEP" ]; then
  if [ $RECORD = 1 ]; then REC_OUT="$EXPECTED"; grep -v "^$REVERT_STEP|rev|" "$EXPECTED" > "$EXPECTED.tmp"; mv "$EXPECTED.tmp" "$EXPECTED"; fi
  revert_step "$REVERT_STEP"; exit 0; fi
step_done(){ # step_done <paso> <versiones registradas>
  local t v; t=$(plan_field $1 2); v=$(plan_field $1 3)
  if [ "$t" = repair ]; then [ -z "$(comm -13 <(echo "$2") <(tr ' ' '\n' <<<"$REPAIR_VERSIONS" | sort))" ]
  else grep -qx "$v" <<<"$2"; fi; }
TT=$(now_ms); REG=$(registered); LAST=""; RAN=0
for s in $(steps); do
  if step_done "$s" "$REG"; then
    [ $RECORD = 1 ] && [ "$(plan_field $s 2)" != marker ] && die "--record-expected exige una base sin el paso $s aplicado"
    [ $RECORD = 1 ] && { run_step "$s"; REG=$(registered); LAST=$s; continue; }
    log "== $s ya aplicado (registrado): se omite; su resultado se valida con la huella pre del siguiente paso pendiente"
    LAST=$s
  else
    run_step "$s"; REG=$(registered); LAST=$s; RAN=1
  fi
  [ "$s" = "$UNTIL" ] && { log "Parada solicitada tras $s (--until)."; break; }
done
if [ $RAN = 0 ] && [ -n "$LAST" ] && [ $RECORD = 0 ]; then
  CUR_STEP=$LAST; log "== Nada pendiente: se comprueba el estado actual frente a la huella post de $LAST"
  fingerprint final; expect_fp $LAST post final
fi
log "Ventana terminada en $(( ($(now_ms)-TT)/1000 )) s."
[ $RECORD = 1 ] && { mv "$EXPECTED.new" "$EXPECTED"; log "huellas esperadas escritas en $EXPECTED"; }
exit 0
