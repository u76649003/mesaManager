#!/usr/bin/env bash
# Ensayo completo de la ventana en una pila LOCAL propia (nunca contra el remoto).
# Uso desde la raíz del repo (Git Bash):
#   SUPA_WORKDIR=<workdir de la pila local> VENTANA_DB_URL=<url local> bash audit/runbook/lab/ensayo-ventana.sh [fase...]
# Fases: grabar (huellas esperadas) · verificar (desde cero, con suites y reversiones) · negativo · restaurar
set -u
command -v psql >/dev/null || export PATH="/c/Program Files/PostgreSQL/18/bin:$PATH"   # cliente PostgreSQL (psql, pg_dump, pg_restore)
W=${SUPA_WORKDIR:?}; : "${VENTANA_DB_URL:?}"; export VENTANA_DB_URL
case "$VENTANA_DB_URL" in *@127.0.0.1:*|*@localhost:*) ;; *) echo "solo BD local"; exit 2;; esac
PLAN_ID=${PLAN_ID:-B}   # A: solo main 64b2406 · B: main + #62/#63 (ver RUNBOOK §1)
RB=audit/runbook; LAB=$RB/lab; R=${ENSAYO_DIR:-$TEMP/p025rb_ensayo/$PLAN_ID}; mkdir -p "$R"; EXP=$RB/huellas-esperadas-$PLAN_ID.txt
REL=$R/release; export SUITES_DIR=$R/suites
PSQL="psql -X -q -d $VENTANA_DB_URL -v ON_ERROR_STOP=1"
# S13 #43 · S14 #49 · S15 #50 · plan A: S16 revoke · plan B: S16 #54 · S17 #55 · S18 #62 · S19 #77 · S20 revoke_tables_write · S21 #63
if [ $PLAN_ID = A ]; then STEPS_REV="S16 S15 S14 S13 S12 S11 S10"; LAST=S16; GATE=S16
else STEPS_REV="S21 S20 S19 S18 S17 S16 S15 S14 S13 S12 S11 S10"; LAST=S21; GATE=S20; fi
ts(){ date -u +%H:%M:%S; }
say(){ echo; echo "######## [$(ts)] $*"; }
V(){ bash $RB/ventana.sh --plan $PLAN_ID --migrations-dir "$REL" "$@"; }
prep(){
  bash $LAB/preparar-release.sh "$REL" $PLAN_ID
  rm -rf "$SUITES_DIR"; mkdir -p "$SUITES_DIR"
  local T=${MAIN_REF:-origin/main}   # suites de main (las mismas que el release)
  for f in $(git ls-tree --name-only $T supabase/tests/ | grep '\.sql$'); do git show "$T:$f" > "$SUITES_DIR/$(basename $f)"; done
  echo "suites: $(ls "$SUITES_DIR" | grep -v security_fingerprint | tr '\n' ' ')"
}
seed(){ # datos ficticios en la base emulada
  $PSQL <<'SQL'
DO $s$ DECLARE ta uuid:='00000000-0000-4000-8000-00000000a001'; r uuid:=gen_random_uuid(); tt uuid:=gen_random_uuid(); t1 uuid:=gen_random_uuid(); t2 uuid:=gen_random_uuid(); BEGIN
INSERT INTO tenants(id,name,slug) VALUES (ta,'Ficticio Ventana','ficticio-ventana');
INSERT INTO rooms(id,tenant_id,name) VALUES (r,ta,'Sala Ficticia');
INSERT INTO table_types(id,tenant_id,name,shape,capacity) VALUES (tt,ta,'Cuadrada 4','square',4);
INSERT INTO tables(id,room_id,label,table_type_id) VALUES (t1,r,'F1',tt),(t2,r,'F2',tt);
INSERT INTO shifts(tenant_id,name,start_time,end_time) VALUES (ta,'Cena','20:00','23:30');
INSERT INTO waiters(tenant_id,name) VALUES (ta,'Camarero Ficticio');
INSERT INTO reservations(tenant_id,table_id,guest_name,party_size,date,time,status) VALUES
  (ta,t1,'Cliente Ficticio 1',2,current_date+1,'21:00','confirmed'),(ta,t2,'Cliente Ficticio 2',4,current_date+2,'20:30','pending');
END $s$;
SQL
  counts
}
defacl(){ $PSQL -tAc "select a.grantee::regrole||':'||a.privilege_type from pg_default_acl d, aclexplode(d.defaclacl) a where d.defaclnamespace='public'::regnamespace and d.defaclrole='postgres'::regrole order by 1"; }
counts(){ echo "datos: $($PSQL -tAc "select (select count(*) from tenants)||' tenants, '||(select count(*) from tables)||' mesas, '||(select count(*) from reservations)||' reservas, '||(select count(*) from waiters)||' camareros'")"; }
for phase in "${@:-grabar verificar restaurar negativo}"; do for p in $phase; do case $p in
grabar)
  say "FASE grabar: huellas esperadas a partir de la base remota emulada"
  prep; bash $LAB/emular-remoto.sh
  V --rehearse --record-expected --include-revoke --run-dir "$R/grabar" | grep -E '== |huella|PARADA|terminada|tiempos'
  [ "${PIPESTATUS[0]}" = 0 ] || { echo "la grabación de huellas ha fallado: se aborta el ensayo"; exit 1; }
  V --check --run-dir "$R/check" | tail -22
  for s in $STEPS_REV; do V --rehearse --record-expected --revert $s --run-dir "$R/grabar" | grep -E '== |huella|PARADA'; [ "${PIPESTATUS[0]}" = 0 ] || { echo "reversión $s fallida: se aborta"; exit 1; }; done
  echo "reversiones cuya huella difiere de la pre del paso:"; for s in $STEPS_REV; do
    diff <(awk -F'|' -v s=$s '$1==s&&$2=="pre"{print $3"|"$4"|"$5}' $EXP) <(awk -F'|' -v s=$s '$1==s&&$2=="rev"{print $3"|"$4"|"$5}' $EXP) >/dev/null && echo "  $s rev = pre" || { echo "  $s rev != pre:"; diff <(awk -F'|' -v s=$s '$1==s&&$2=="pre"{print $3"|"$4"|"$5}' $EXP) <(awk -F'|' -v s=$s '$1==s&&$2=="rev"{print $3"|"$4"|"$5}' $EXP) | sed 's/^/      /'; }; done
  ;;
verificar)
  say "FASE verificar: desde cero, comparando con las huellas esperadas, con suites tras cada paso"
  prep; bash $LAB/emular-remoto.sh; seed
  V --rehearse --include-revoke --after-step-hook "bash $LAB/suites-hook.sh" --run-dir "$R/verificar" | grep -E '== |huella|PARADA|terminada|tiempos|suites tras|hook'
  counts
  say "Reversión de cada paso con script ($STEPS_REV) y reaplicación"
  for s in $STEPS_REV; do V --rehearse --revert $s --run-dir "$R/verificar" | grep -E '== |huella|PARADA'; grep "revert_$s\|REVERTIDO|.*|$s" "$R/verificar/estado.txt" | tail -1; done
  bash $LAB/suites-hook.sh "reversiones $STEPS_REV"
  V --rehearse --include-revoke --run-dir "$R/verificar" | grep -E '== |huella|PARADA|terminada|tiempos|ya aplicado'
  say "Reversión de S01 (registro) solo con la CLI: repair --status reverted de las 9 versiones y vuelta"
  echo "(se demuestra en la fase negativo sobre la base emulada)"
  ;;
negativo)
  say "FASE negativo"
  bash $LAB/emular-remoto.sh
  echo "-- N1: avanzar hasta S10 y forzar un fallo SQL en S11"
  V --rehearse --until S10 --run-dir "$R/negativo" | grep -E '== |PARADA|--until' | tail -3
  V --rehearse --include-revoke --fail-at S11 --run-dir "$R/negativo" > "$R/negativo/n1.out" 2>&1; echo "  código de salida: $?"
  grep -E '== |PARADA|fallo inyectado|ERROR' "$R/negativo/n1.out" | head -8 | sed 's/^/  /'
  echo "  ¿se intentó S12?: $(grep -c '== S12' "$R/negativo/n1.out") · registradas 20261229020000/030000: $($PSQL -tAc "select count(*) from supabase_migrations.schema_migrations where version in ('20261229020000','20261229030000')")"
  echo "-- N2: privilegio añadido a mano (anon INSERT en tenants) antes de seguir: debe parar en la huella pre de S11"
  $PSQL -c "GRANT INSERT ON public.tenants TO anon"
  V --rehearse --include-revoke --run-dir "$R/negativo" > "$R/negativo/n2.out" 2>&1; echo "  código de salida: $?"
  grep -E '== |DISTINTA|PARADA|^ +[<>]' "$R/negativo/n2.out" | head -10 | sed 's/^/  /'
  $PSQL -c "REVOKE INSERT ON public.tenants FROM anon"
  echo "-- N3: puerta de $GATE: sin --include-revoke debe pararse antes de la primera puerta sin cambios"
  V --rehearse --run-dir "$R/negativo" > "$R/negativo/n3.out" 2>&1; echo "  código de salida: $?"
  grep -E '== S(1[5-9]|20)|PUERTA|PARADA|terminada' "$R/negativo/n3.out" | sed 's/^/  /'
  echo "  puertas registradas (20261216010000, 20261230040000): $($PSQL -tAc "select count(*) from supabase_migrations.schema_migrations where version in ('20261216010000','20261230040000')")"
  echo "-- N4: carpeta con la migración excluida de #32, la versión antigua de #21, la de #46 (ventana posterior) y una intrusa: --check debe avisar y rechazar"
  rm -rf "$R/neg_rel"; cp -r "$REL" "$R/neg_rel"
  git show origin/u76649003/p0-25-reservas-solapes:supabase/migrations/20261229010000_ui_create_reservation_overlap.sql > "$R/neg_rel/20261229010000_ui_create_reservation_overlap.sql"
  git show 0d0bf38:supabase/migrations/20261218000000_reservation_commitments.sql > "$R/neg_rel/20261218000000_reservation_commitments.sql"
  git show origin/u76649003/rebase-and006-21:supabase/migrations/20261229040000_reservation_commitments.sql > "$R/neg_rel/20261229040000_reservation_commitments.sql"   # #46: ventana posterior, debe rechazarse
  echo "select 1;" > "$R/neg_rel/20261230000000_intrusa.sql"
  bash $RB/ventana.sh --check --migrations-dir "$R/neg_rel" --run-dir "$R/negativo_check" > "$R/negativo/n4.out" 2>&1; echo "  código de salida: $?"
  grep -E 'EXCLUIDA|RECHAZADA|PARADA' "$R/negativo/n4.out" | sed 's/^/  /'
  echo "-- N5: fichero del plan modificado (hash distinto): --check debe rechazarlo"
  echo "-- cambio" >> "$R/neg_rel/20261229020000_table_groups_write_grants.sql"; rm -f "$R/neg_rel/20261229010000_"* "$R/neg_rel/20261218000000_"* "$R/neg_rel/20261229040000_"* "$R/neg_rel/20261230000000_"*
  bash $RB/ventana.sh --check --migrations-dir "$R/neg_rel" --run-dir "$R/negativo_check" > "$R/negativo/n5.out" 2>&1; echo "  código de salida: $?"
  grep -E 'HASH DISTINTO|PARADA' "$R/negativo/n5.out" | sed 's/^/  /'
  echo "-- N6: reversión de S01 solo con la CLI (repair --status reverted) y vuelta a aplicar"
  bash $LAB/emular-remoto.sh >/dev/null; V --rehearse --until S01 --run-dir "$R/neg_s01" | grep -E 'huella post|PARADA'
  supabase migration repair --status reverted 20260710120000 20260715000000 20260715100000 20260715200000 20260715300000 20260822000000 20260822010000 20260822020000 20261211000000 --db-url "$VENTANA_DB_URL" --workdir "$R/neg_s01/workdir" --yes >/dev/null 2>&1 && echo "  repair reverted OK"
  V --rehearse --fingerprint s01_revertido --run-dir "$R/neg_s01" > /dev/null; diff <(awk -F'|' '$1=="S01"&&$2=="pre"{print $3"|"$4"|"$5}' $EXP) "$R/neg_s01/fp_s01_revertido.txt" >/dev/null && echo "  huella tras revertir S01 = S01 pre" || echo "  huella tras revertir S01 DISTINTA"
  ;;
restaurar)
  say "FASE restaurar: base emulada con datos ficticios -> copia cifrada -> ventana completa -> restauración"
  prep; bash $LAB/emular-remoto.sh >/dev/null; seed
  defacl > "$R/defacl_antes.txt"   # privilegios por defecto de postgres en public (S21 los cambia; la huella no los incluye)
  export ENSAYO_PASS=$(openssl rand -hex 24)   # clave efímera en memoria; nunca en ficheros
  pg_dump -d "$VENTANA_DB_URL" -Fc -n public -n app_private -n supabase_migrations | openssl enc -aes-256-cbc -pbkdf2 -salt -pass env:ENSAYO_PASS -out "$R/copia_ficticia.pgc.enc"
  sha256sum < "$R/copia_ficticia.pgc.enc" | cut -d' ' -f1 > "$R/copia_ficticia.sha256"
  echo "copia ficticia cifrada: sha256 $(cut -c1-12 "$R/copia_ficticia.sha256")… ($(du -k "$R/copia_ficticia.pgc.enc" | cut -f1) KB)"
  VENTANA_COPIA="$R/copia_ficticia.pgc.enc" VENTANA_COPIA_SHA256=$(cat "$R/copia_ficticia.sha256") \
    V --rehearse --include-revoke --run-dir "$R/restaurar_fwd" | grep -E 'copia cifrada|terminada|PARADA'
  counts
  V --rehearse --fingerprint antes_de_restaurar --run-dir "$R/restaurar" > /dev/null
  diff <(awk -F'|' -v L=$LAST '$1==L&&$2=="post"{print $3"|"$4"|"$5}' $EXP) "$R/restaurar/fp_antes_de_restaurar.txt" >/dev/null \
    && echo "punto de partida = huella post de $LAST (estado final de la ventana)" || { echo "el punto de partida no es el estado final: se aborta"; exit 1; }
  [ "$(sha256sum < "$R/copia_ficticia.pgc.enc" | cut -d' ' -f1)" = "$(cat "$R/copia_ficticia.sha256")" ] && echo "hash de la copia cifrada verificado"
  ( umask 077; openssl enc -d -aes-256-cbc -pbkdf2 -pass env:ENSAYO_PASS -in "$R/copia_ficticia.pgc.enc" -out "$R/restaurar/copia.pgc" )
  eval "$(echo "$VENTANA_DB_URL" | sed -E 's#postgresql://([^:]+):([^@]+)@([^:]+):([0-9]+)/(.*)#export PGUSER=\1 PGPASSWORD=\2 PGHOST=\3 PGPORT=\4 PGDATABASE=\5#')"
  t0=$(date +%s); bash $RB/restaurar.sh "$R/restaurar/copia.pgc" "$R/restaurar" | sed 's/^/  /'; echo "restauración total en $(( $(date +%s)-t0 )) s"
  rm -f "$R/restaurar/copia.pgc"; unset PGPASSWORD ENSAYO_PASS
  V --rehearse --fingerprint restaurada --run-dir "$R/restaurar" > /dev/null
  defacl > "$R/defacl_despues.txt"
  diff -q "$R/defacl_antes.txt" "$R/defacl_despues.txt" >/dev/null && echo "privilegios por defecto de postgres en public = antes de la ventana ($(wc -l < "$R/defacl_antes.txt") entradas)" || { echo "privilegios por defecto DISTINTOS tras restaurar:"; diff "$R/defacl_antes.txt" "$R/defacl_despues.txt"; }
  if diff <(awk -F'|' '$1=="S01"&&$2=="pre"{print $3"|"$4"|"$5}' $EXP) "$R/restaurar/fp_restaurada.txt" >/dev/null; then echo "huella restaurada = S01 pre (previa a la ventana)"; else echo "huella restaurada DISTINTA de S01 pre:"; diff <(awk -F'|' '$1=="S01"&&$2=="pre"{print $3"|"$4"|"$5}' $EXP) "$R/restaurar/fp_restaurada.txt"; fi
  counts
  ;;
esac; done; done
