# P0 #25 · Ensayo local de la ventana de despliegue de Supabase

Tarea `task_59506bc03aca` (dispatch `ctx_c0e40010ad90`). Fecha del ensayo: 2026-12-29.

Todo el ensayo se hizo en local:
- No se tocó el remoto, no se usaron credenciales reales y no se publicó ni se editó ningún issue.
- Se usó una pila Supabase propia, `p025dw` (API 47921, BD 47922). Solo tenía los servicios db, auth, rest, kong y storage.
- No se tocó ninguna otra pila: and006qa, bar y p025v35 siguieron corriendo.
- Las claves efímeras de la pila solo se usaron en memoria.

**Resumen.**
- Las 11 migraciones se aplican sin error en el orden pedido. Las migraciones de #30, #35 y #37 se revierten y reaplican con la huella idéntica.
- La restauración completa desde la copia previa al despliegue reproduce la huella exacta, tanto sin datos como con datos ficticios.
- No hay fallos en las migraciones de #30, #35 ni #37, así que no propongo ningún commit en esas ramas.

**Bloqueantes de la ventana.** Hay tres, y ninguno está en esas migraciones:
- **F1:** falta en el repo la versión remota `20261215121301`, y la CLI se niega a hacer `db push`.
- **F2:** `revoke_tables_write` rompe el editor del plano de la web de main.
- **F3:** la edición de reservas en la web de main falla y deja la reserva sin su grupo.

Hay otro hallazgo de procedimiento (**F4**): la restauración no debe borrar el esquema `public`.

## 1. Entorno y supuestos

| Elemento | Valor |
|---|---|
| PostgreSQL | servidor 17.6 (imagen de la CLI 2.108), cliente `pg_dump`/`pg_restore` 18 |
| Origen de las migraciones | `origin/main` @ `7ffe72e` (incluye #30 y #35); `20261229030000` desde `origin/u76649003/p0-25-grants-service-role` @ `8c9e1c2` (#37) |
| Rol del despliegue | `postgres` (no superusuario, como en el remoto) |

La base remota emulada la monta `audit/lab/deploy-rehearsal/00_emular_remoto.sql`. Parte de las migraciones de main hasta `20261211000000` incluida, sin `20260831000000`, y añade:
- `waiters.assigned_tables`;
- en `tenants`, sin `gemini_api_key`;
- `arwdDxtm` para anon, authenticated y service_role en todas las tablas, y `rwU` en `reservation_number_seq`;
- EXECUTE en todas las funciones;
- las políticas `tenant_insert_unrestricted` y `users_insert_unrestricted`;
- un historial de solo 8 versiones, hasta `20261215121301`.

Supuestos que conviene confirmar en el remoto (solo lectura) antes de la ventana:
1. `waiters.assigned_tables` es `text NOT NULL DEFAULT ''`. Asumí el `DEFAULT ''` porque Android crea camareros sin ese campo, y la prueba W2 pasa con él.
2. El remoto tiene los privilegios por defecto clásicos de Supabase (`ALTER DEFAULT PRIVILEGES` con ALL para los tres roles), tanto de `postgres` como de `supabase_admin`.
3. Si `reservations.custom_message` existe o no en el remoto (ver F3).

Huella de la base emulada (`fp_base`):

```
acl        07b068a8bff439e57929edfbcff150b7 491
policies   44e183d8ed49234161f20693b964a599  28
functions  b3baa704209237b9ed78ed9eb13813fd   7
columns    482c7d2289beb9841b702fb8e8a63090 142
schema_acl 049087764eadb7c841e6124b044bcb15   2
triggers   f36ebb3edd9bfdc0ee64e908ca151a07   7
history    83fb4c45e37aa704e9f2a774004251fb   8
```

La huella la calcula `supabase/tests/security_fingerprint.sql` y añade `schema_acl`, `triggers` e `history` desde `audit/lab/deploy-rehearsal/huella.sql`. Son privilegios efectivos sin grantor, políticas, funciones con su `SECURITY DEFINER`/`search_path`, columnas, filas por tabla, ACL de esquemas, triggers e historial.

## 2. Guion paso a paso

### 2.0 Preparación (antes de abrir la ventana)

```bash
# Carpeta de despliegue tipo supabase/ con las migraciones exactas (main + 20261229030000 de #37)
# y el marcador de 20261215121301 (ver F1)
export DB_URL=...   # conexión directa (no pooler) con el rol postgres; NUNCA en ficheros
psql "$DB_URL" -Atc "select version from supabase_migrations.schema_migrations order by 1"   # deben salir las 8 versiones
psql "$DB_URL" -At -f audit/lab/deploy-rehearsal/huella.sql > fp_remoto_pre.txt              # huella de partida
```

Comprobaciones de entrada:
- el historial tiene exactamente las 8 versiones;
- `tenants` no tiene `gemini_api_key`;
- `waiters.assigned_tables` existe;
- las ACL de `tenants` y `reservation_number_seq` son las descritas.

Copia de seguridad previa, que es el punto de restauración completo:

```bash
pg_dump -d "$DB_URL" -Fc -n public -n app_private -n supabase_migrations -f dump_P1.pgc
psql "$DB_URL" -tA -f audit/lab/deploy-rehearsal/storage_policies_dump.sql > storage_policies_P1.sql
```

Haz también un backup del panel de Supabase (PITR o copia diaria). La copia lógica no incluye `auth`, `storage.objects` ni la configuración del proyecto.

### 2.1 Pasos

Cómo se aplicó cada paso en el ensayo, que es el procedimiento recomendado:

```bash
pg_dump ... -f dump_Pn.pgc                             # punto de restauración del paso
psql "$DB_URL" -v ON_ERROR_STOP=1 -1 -f <migración>    # en una sola transacción
supabase migration repair --status applied <versión> --db-url "$DB_URL" --workdir <carpeta> --yes
psql "$DB_URL" -c "NOTIFY pgrst, 'reload schema'"
# suites aplicables + huella
```

`supabase db push` no sirve para este orden: aplica las pendientes por número de versión, y `20261216010000` debe ir la última. Solo valdría sacando ese fichero de la carpeta hasta el final. Además falla mientras exista F1.

| Paso | Versión / fichero | Comprobación de salida (huella que cambia) | Suites que deben pasar tras el paso |
|---|---|---|---|
| P1 | `migration repair --status applied` de 9 versiones ya presentes en el esquema: 20260710120000, 20260715000000, 20260715100000, 20260715200000, 20260715300000, 20260822000000, 20260822010000, 20260822020000, 20261211000000 | solo `history` (8 → 17) | ninguna (base) |
| P2 | `20260831000000_add_tenant_gemini_api_key` | `columns`, `history` | ninguna |
| P3 | `20261215000000_service_read` | solo `history` (el SELECT ya estaba concedido en remoto) | ninguna completa (faltan funciones de P4) |
| P4 | `20261215010000_reservation_transitions` | `acl`, `functions`, `history` | ninguna completa |
| P5 | `20261216000000_ui_set_table_status` | `acl`, `functions`, `history` | ninguna completa |
| P6 | `20261216100000_web_form_read_grants` | `history` | ninguna completa |
| P7 | `20261217000000_ui_settings` | `acl`, `functions`, `history` | ninguna completa |
| P8 | `20261217010000_ui_tenant_settings_partial` | `functions`, `history` | `ui_settings` |
| P9 | `20261229000000_tenant_isolation_hardening` (#30) | `acl`, `policies`, `functions`, `schema_acl`, `history` | `tenant_isolation` (61 PASS), `ui_settings` |
| P10 | `20261229020000_table_groups_write_grants` (#35) | solo `history` (el remoto ya concede más) | `tenant_isolation`, `ui_settings` |
| P11 | `20261229030000_service_role_grants` (#37) | solo `history` | `tenant_isolation`, `ui_settings` |
| P12 | `20261216010000_revoke_tables_write` (al final) | `acl`, `policies`, `history` | `tenant_isolation`, `table_status`, `ui_settings` |

Notas sobre las suites:
- Antes de P8–P9 las suites fallan por lo esperado: faltan funciones posteriores, o siguen abiertos los huecos que cierra #30 (A1, G8, S15).
- Cuatro suites no pasan nunca en un entorno con los grants amplios del remoto: `table_groups_grants` (G23), `service_role_grants` (S16), `service_read` y `web_form_read`. Comprueban la ACL mínima del repo, por ejemplo que authenticated no tenga UPDATE en `table_groups` o `reservations`. Con los grants del remoto ese UPDATE existe, y por decisión del Líder Técnico se mantiene. No es un fallo de las migraciones (ver F6).
- Esas cuatro suites sí pasan sobre la base limpia del repo, como se comprobó en los QA de #30, #35 y #37.

Huella final tras P12:

```
acl        779762772ea85a01b2188a0903356af2 351
policies   c03c0d9fb4618847bd61e51c60000b64  24
functions  972e61a58ed5456fb092d2371d423bdf  16
columns    6aeb1ab96a58e84798aaf77d748aea8f 143
schema_acl 925a64887f2dc2e8344a6ea5699bcad3   3
triggers   f36ebb3edd9bfdc0ee64e908ca151a07   7
history    e0a4ee72eebcfd7d697a9c2b3d9b8da6  28
```

Comprobaciones de salida de la ventana:
- `supabase migration list` coincide en todas las versiones. La excepción es `20261215121301`, solo remota, hasta resolver F1.
- `tenant_isolation`, `table_status` y `ui_settings` en verde.
- Smoke HTTP: `clientes-main.mjs` da 33/33.
- La huella coincide con la de arriba (`acl` 351, `policies` 24, `functions` 16).

### 2.2 Tiempos medidos

Medidos en local, con latencia de red casi nula. En el remoto, cada `psql` y cada `migration repair` suma su viaje de ida y vuelta. Durante la medición corrían otras tres pilas Docker, lo que explica la variabilidad.

| Paso | Copia previa | Aplicar | Registrar (CLI repair) | Suites |
|---|---|---|---|---|
| P1 | 8,3 s | — | 10,7 s | — |
| P2 | 2,1 s | 0,85 s | 9,2 s | 15,9 s |
| P3 | 5,6 s | 0,77 s | 10,6 s | 13,5 s |
| P4 | 5,0 s | 2,6 s | 23,4 s | 41,3 s |
| P5 | 4,2 s | 2,0 s | 13,7 s | 17,0 s |
| P6 | 5,8 s | 1,4 s | 11,4 s | 8,8 s |
| P7 | 9,5 s | 0,6 s | 16,2 s | 13,4 s |
| P8 | 5,6 s | 1,7 s | 11,4 s | 36,5 s |
| P9 #30 | 17,5 s | 6,8 s | 19,2 s | 117,8 s |
| P10 #35 | 1,5 s | 0,6 s | 7,0 s | 25,4 s |
| P11 #37 | 6,8 s | 1,9 s | 4,1 s | 21,3 s |
| P12 | 8,0 s | 3,1 s | 59,4 s | 67,0 s |
| **Total** | **≈ 80 s** | **≈ 22 s** | **≈ 196 s** | **≈ 378 s** |

Otros tiempos:
- **Base y reconstrucción:** `supabase db reset` de la pila, 75 s; construcción de la base emulada, 99 s.
- **Reversiones:** #30 1,6 s; #35 1,8 s; #37 1,6 s; P12 (laboratorio) 1,1 s. Las reaplicaciones tardaron 0,6–1,6 s.
- **Restauración completa:** 13,7 s sin datos y 17,0 s con datos ficticios.

Estimación de la ventana:
- El SQL de las migraciones tarda unos 22 s; el resto es CLI, copias y comprobaciones.
- La duración real la marcan el registro con la CLI (unos 20 s por llamada; se puede agrupar en un único `repair` al final si todo va bien), las copias por paso y las suites.
- Mi estimación: **15–25 min** con margen para la red y el smoke HTTP, y **< 2 min** de cambios de esquema efectivos.
- Las suites no se ejecutan contra producción tal cual (ver §5), así que en remoto su tiempo se sustituye por el smoke HTTP de unos 30 s.

## 3. Reversión por paso

| Paso | Cómo revertir | Ensayado |
|---|---|---|
| P1 | `supabase migration repair --status reverted <las 9 versiones>` (solo historial) | No; trivial, simétrico al paso |
| P2 | `ALTER TABLE tenants DROP COLUMN gemini_api_key;` + `repair --status reverted 20260831000000`; o restaurar `dump_P2` | No (lectura) |
| P3–P8 | No hay scripts de rollback en el repo. Restaurar `dump_Pn` con el procedimiento de §3.1, o escribir el inverso: DROP de las funciones creadas y REVOKE de los grants añadidos, más `repair --status reverted` | Solo el procedimiento genérico (restauración completa, §3.1) |
| P9 #30 | `supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql` + `repair --status reverted 20261229000000` | **Sí.** Huella `rev = pre` salvo `schema_acl`: queda el esquema `app_private` con la copia archivada, como está documentado (F5). Reaplicar da `= post` |
| P10 #35 | `supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql` + `repair --status reverted` | **Sí.** `rev = pre`, `reapp = post` |
| P11 #37 | `supabase/rollbacks/20261229030000_service_role_grants.down.sql` (rama de #37) + `repair --status reverted` | **Sí.** `rev = pre`, `reapp = post` |
| P12 | `audit/lab/deploy-rehearsal/revert_20261216010000_lab.sql` (recrea `tables_update`/`tables_delete` y concede UPDATE, DELETE a authenticated) + `repair --status reverted` | **Sí.** `rev = pre`, `reapp = post`. No está en `supabase/rollbacks`; reabre la escritura directa de mesas, así que es solo para emergencias |
| Total | Restauración completa desde `dump_P1` (§3.1) | **Sí.** Huella `restored = pre_P1`, también con datos |

Las reversiones de #30 y #35 en ese orden dejan el remoto con los grants amplios originales, que siguen sin el aislamiento por tenant. Revertir #30 reabre G01/G02.

### 3.1 Restauración completa (procedimiento validado)

```bash
# 1) vaciar sin borrar el esquema public: DROP SCHEMA app_private y supabase_migrations;
#    DROP de tablas, vistas, secuencias, funciones y tipos de public (bloque DO en run-ensayo.sh, fase restore);
#    DROP de las políticas de storage.objects
# 2) restaurar con lista filtrada
pg_restore -l dump_P1.pgc | grep -vE 'SCHEMA - public |COMMENT - SCHEMA public|ACL - SCHEMA public|DEFAULT ACL .* supabase_admin$' > restore.list
pg_restore -d "$DB_URL" --exit-on-error -L restore.list dump_P1.pgc
psql "$DB_URL" -f storage_policies_P1.sql
psql "$DB_URL" -c "NOTIFY pgrst, 'reload schema'"
# 3) comparar huella con fp_pre_P1
```

Resultados:
- **Sin datos:** `huella restored = pre_P1` en 13,7 s (`ensayo-restore.log`).
- **Con datos ficticios** (1 tenant, 1 sala, 2 mesas, 1 turno, 2 reservas; `ensayo-restore-datos.log`):
  1. copia `dump_D`;
  2. daño simulado: aplicar #30 sin registrarla, borrar reservas y mesas, consumir la secuencia;
  3. restaurar.

  Resultado: `huella restored = pre_D` (incluye el conteo de filas), los conteos de filas vuelven a sus valores, `app_private` desaparece y `setval(reservation_number_seq, 6)` se restaura. La secuencia marcaba 8 al final porque las suites que se ejecutan tras restaurar consumen valores: las secuencias no son transaccionales.

## 4. Pruebas funcionales con los clientes de main

### 4.1 REST/RPC con JWT reales (ejecutado)

Se ejecutó en el estado final (tras P12), con `audit/lab/deploy-rehearsal/run-clientes.sh` y `clientes-main.mjs`. Log: `clientes-main.log`. Resultado: **33/33 PASS**.

Se crearon tres usuarios con signup real en GoTrue (owner A, camarero A y owner B), con datos ficticios. Las llamadas reproducen `FloorRepository`/`ReservationRepository` de Android y los stores de la web:
- **Login y plano:** login (L1); selects del plano: rooms, tables por sala, table_groups y shifts (F1–F4).
- **Estado de mesa:** `ui_set_table_status` ida y vuelta (F5–F6); el PATCH directo de mesas da **403** (F7, efecto de P12).
- **Grupos de mesas:** web `mergeTables` crea grupo y miembros, con embed (G1–G3); owner B no ve el grupo de A (G4); `splitGroup` (R7).
- **Reservas:** `ui_create_reservation` con mesa y con grupo (R1–R2); lectura por fecha (R3); edición directa como en Android `updateReservationFields` y web `updateReservation` (R4, 200 con los grants del remoto); `ui_transition_reservation` → cancelled (R5); aislamiento entre restaurantes (R6).
- **Ajustes:** `ui_get_settings`, `ui_update_tenant_settings` parcial, `ui_upsert_shift`/`room`/`table_type` y `ui_delete_table_type` (S1–S6); el camarero recibe `403 settings_forbidden` (S7).
- **Camareros:** select, insert sin `assigned_tables` (como Android `createWaiter`), update y desactivar (W1–W4).
- **Accesos cerrados:**
  - anon da 401 en reservas;
  - anon no puede crear tenants (G02 cerrado);
  - un owner no puede unirse a otro restaurante como owner (G01 cerrado).

### 4.2 Web de main en navegador (ejecutado)

`next build` (190 s) y `next start` en `127.0.0.1:47930` contra la pila local, probado con el navegador integrado de Orca en el estado final.

| Flujo | Resultado |
|---|---|
| `/register` | OK. Crea el restaurante "Ficticio Web" con 8 mesas (camino con service_role) |
| `/login` (perfil aislado) | OK. Lleva al dashboard |
| Plano: Unir mesas M1+M2 y reserva 20:30 para 8 sobre el grupo | OK. Grupo con 2 miembros |
| **Editar esa reserva** | **FALLA** (F3) |
| Camareros: alta | OK |
| Ajustes > General: tolerancia 15 min, asistente "Mara" | OK |
| Ajustes: nueva sala "Terraza Ficticia" | OK |
| Formulario público `/payment/[id]` | OK. Importe y datos de Bizum |
| Ajustes abierto directamente por URL | Sin salas hasta pasar por el plano (F7) |
| Editor del plano (mover, borrar o renombrar mesas) tras P12 | Roto por diseño (F2). Lo comprobé leyendo el código: `useFloorStore.ts:300/318/348/399/445/471` hace UPDATE/DELETE directos sobre `tables`, que P12 revoca y que F7 confirma con 403 |

### 4.3 APK (no ejecutado)

No ejecuté la APK:
- No hay `adb` en el PATH.
- Los emuladores que hay pertenecen a otros QA.
- La compilación (llama.cpp) es pesada y podía chocar con ellos.

En su lugar ejecuté las llamadas REST/RPC equivalentes de §4.1 con JWT reales. **Queda marcado como «no ejecutado en APK».**

## 5. Fallos encontrados

| Id | Severidad | Fallo | Dueño | Propuesta |
|---|---|---|---|---|
| F1 | **P1 (bloqueante)** | El remoto tiene `20261215121301` (assigned_tables), que no existe en `supabase/migrations`. Tras reparar P1, `supabase db push --dry-run` falla: "Remote migration versions not found in local migrations directory… repair --status reverted 20261215121301" | Líder Técnico | Añadir al repo `supabase/migrations/20261215121301_add_waiter_assigned_tables.sql` con `ALTER TABLE public.waiters ADD COLUMN IF NOT EXISTS assigned_tables text NOT NULL DEFAULT '';`, confirmando antes el tipo y default reales en el remoto. **No** marcarla como reverted, porque la columna existe y la usa Android |
| F2 | **P1** | P12 (`revoke_tables_write`) rompe el editor del plano de la web de main, que actualiza y borra `tables` directamente. Hoy funciona en producción porque el remoto no tiene P12, así que aplicarla es una regresión | Líder Técnico + web | Decidir antes de la ventana entre dos opciones: (a) aplazar P12 a cuando el editor use RPC; (b) añadir RPC (`ui_update_table`/`ui_delete_table`) y desplegar la web antes de P12. En el ensayo, P12 se aplicó y se revirtió sin problema (`revert_20261216010000_lab.sql`) |
| F3 | **P1** | La edición de reservas en la web de main falla con `Could not find the 'custom_message' column of 'reservations'`. `ReservationModal` envía `custom_message` y el fallback de `useReservationStore` no lo filtra. Además, `splitGroup` se ejecuta antes del update, así que la reserva **pierde su grupo** (`group_id` null, grupo borrado) aunque la edición falle. El modal carga la hora `20:30:00` frente a las opciones `20:30`: la hora aparece vacía y sale "Sin mesas disponibles" | Web (#31/#28); Líder Técnico confirma si el remoto tiene `reservations.custom_message` | No depende de este despliegue: existe hoy en main. Si el remoto tiene la columna, en producción solo quedan la hora y el orden de `splitGroup`. Corregir en la web; no bloquea las migraciones, pero sí el smoke de «editar reserva» |
| F4 | P2 (procedimiento) | La restauración con `DROP SCHEMA public` + `pg_restore` falla con el rol postgres: "permission denied to change default privileges" por las entradas `DEFAULT ACL … supabase_admin`. Y, peor, **borra los privilegios por defecto de supabase_admin sobre public**: 48 entradas en el ensayo, irrecuperables sin superusuario. En el remoto habría que pedírselo a soporte | Yo (procedimiento) / Líder Técnico | Usar solo el procedimiento de §3.1, que no borra el esquema public y filtra la lista. Validado sin datos y con datos |
| F5 | P3 | El rollback de #30 deja el esquema `app_private` con la copia archivada: la huella `schema_acl` difiere de `pre`. Es intencionado y está documentado en #30 | Líder Técnico (aceptado) | Ninguna. Borrar `app_private` a mano solo cuando ya no haga falta la copia |
| F6 | P3 | Las suites `table_groups_grants` (G23), `service_role_grants` (S16), `service_read` y `web_form_read` fallan con los grants amplios del remoto, porque comprueban la ACL mínima del repo | QA (yo) | Añadir a esas suites un modo «grants remotos», o documentarlas como no aplicables a producción. En la ventana usar `tenant_isolation`, `table_status`, `ui_settings` y el smoke HTTP. Ninguna suite debe ejecutarse contra producción: crean datos y consumen secuencias aunque hagan rollback |
| F7 | P3 | Ajustes abierto directamente por URL muestra cero salas (depende de que `useFloorStore` lo cargue el plano) | Web | Cargar las salas en la propia página de Ajustes |
| F8 | P3 | Supuestos sin confirmar: el default de `assigned_tables` y los privilegios por defecto del remoto (§1) | Líder Técnico | Consulta de solo lectura en el remoto antes de la ventana |

**Migraciones de #30, #35 y #37:** no encontré fallos.
- Se aplican en una transacción, se revierten con su rollback (huella `rev = pre`, con la salvedad F5 en #30) y se reaplican con huella `= post`.
- En el remoto, #35 y #37 solo cambian el historial, porque el remoto ya concede más de lo que ellas añaden.
- No propongo commits en sus ramas.

## 6. Ejecutado, leído y no ejecutable

| Elemento | Estado |
|---|---|
| Reconstrucción de la base remota (emulada, §1) | Ejecutado |
| P1 reparación de historial + `migration list` + `db push --dry-run` | Ejecutado (dry-run falla: F1) |
| P2–P12 aplicar, registrar, suites, huella y tiempos | Ejecutado |
| Reversión de #30, #35, #37 y P12 (lab) con reaplicación | Ejecutado |
| Restauración completa desde `dump_P1` (sin datos) y desde `dump_D` (con datos) | Ejecutado |
| Reversión de P1 (repair reverted) y P2 (DROP COLUMN) | Solo lectura (triviales) |
| Reversión específica de P3–P8 | No hay scripts en el repo; cubierta por la restauración desde `dump_Pn` |
| REST/RPC de Android y web con JWT reales | Ejecutado (33/33) |
| Web de main en navegador | Ejecutado (F3 y F7 encontrados) |
| Editor del plano tras P12 | Leído en el código + 403 confirmado por HTTP (F7 de §4.1) |
| APK Android | **No ejecutado** (sin adb ni emulador libre); sustituido por REST/RPC |
| Remoto real | No tocado (fuera de alcance) |

## 7. Ficheros

Todos los ficheros están en `audit/lab/deploy-rehearsal/`.

**Scripts:**
- `run-ensayo.sh`, con las fases `base | forward | restore [id] | snapshot <id>`;
- `00_emular_remoto.sql`;
- `huella.sql`;
- `storage_policies_dump.sql`;
- `revert_20261216010000_lab.sql`;
- `run-clientes.sh` y `clientes-main.mjs`.

**Logs:**
- `ensayo-base.log`;
- `ensayo-forward.log`;
- `ensayo-restore.log`;
- `ensayo-restore-datos.log`;
- `clientes-main.log`.

Uso: `SUPA_WORKDIR=<workdir de la pila> bash audit/lab/deploy-rehearsal/run-ensayo.sh <fase>`, con `pg_dump`/`pg_restore`/`psql` en el PATH. Las claves de la pila se leen de `supabase status` en memoria.
