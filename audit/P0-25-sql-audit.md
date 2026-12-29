# MesaManager · P0 #25 · Auditoría SQL independiente (solo lectura)

Fecha: 29-12-2026 · Autor: Desarrollador Sénior (worker Orca `task_19c7c522b7be`) · Sin commits, sin PR, sin comentarios en GitHub y sin ninguna conexión a bases de datos remotas.

## 0. Referencias exactas

| Ref | SHA | Nota |
|---|---|---|
| `origin/main` | `985de88af10944db6f18c1b86efa5f0b698d0b6a` | Contiene las migraciones 01–24 (`supabase/migrations`). |
| `main` local | `03760425f60787eb1e96721ee0da941b1ec512bb` | **Está desactualizado** (solo llega a la 17). `git diff main...<rama>` contra el `main` local hace creer que las migraciones 18–24 son de cada PR. Toda la comparación se ha hecho contra `origin/main`. |
| PR #19 `fix/and006-capacidad-ajustes` | `b3c97fb4aba896c1b54cab370eeaf332e15575c7` | Base `main`. SQL: solo `supabase/tests/service_read.sql` (+7). **No trae migraciones.** |
| PR #21 `fix/and006-reservas-r4c` | `0d0bf38857c38a9b1b6771e009e05694520db7bb` | **Base PR #19 (apilada).** SQL: `20261218000000_reservation_commitments.sql` (627 líneas), `tests/commitments.sql`, ajustes en `service_read.sql` y `table_status.sql`. |
| PR #14 `u76649003/and-004-checkout-guard` (fuera del encargo, pero relevante) | `d566a77cfabc9518777b7a037c18f572fad1e4c1` | Trae `20261216000000_reservation_checkout.sql`: **misma versión** que `20261216000000_ui_set_table_status.sql` de main. |
| PR #20, PR #22 | — | Sin ficheros SQL. |

Fuentes reutilizadas sin rehacerlas:
- Ficha Orca 31 («Conciliar migraciones y permisos de reservas en una copia aislada»), informe `AND-006-conciliacion.md`.
- Ficha Orca 33 («Verificar esquema remoto y corregir aislamiento en copia local»), informes `README.md` y `R4.md`. Incluyen el inventario estructural del remoto, ya cotejado y sin datos de negocio.
- Issue #25 (P0 · aislar restaurantes y conciliar permisos y migraciones) e issue #28 (P1 · reservas y sincronización Android-web). Ninguno de los dos tiene comentarios.
- No hay informes de las fichas 31 y 33 publicados en GitHub. Solo existen como adjuntos de Orca.

## 1. Resumen ejecutivo

1. **Lo que hay en el repositorio no es lo que hay en producción.** Las migraciones solo conceden `SELECT` a `authenticated` (18 y 22) y `EXECUTE` sobre algunas RPC. El inventario remoto de la ficha 33, en cambio, muestra `SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER` para `anon` y `authenticated` en las 11 tablas, además de `EXECUTE` por defecto para los dos roles. Con esos permisos, las políticas heredadas de 01–02 dan lugar a **cinco fallos P0** que he reproducido en una copia local que imita esos permisos:
   - cualquier usuario nuevo se da de alta como `owner` de **otro restaurante** (`users_insert_unrestricted WITH CHECK (true)`) y lee sus secretos;
   - un camarero se asciende a `owner` (`users_update_restricted` sin `WITH CHECK` sobre `role`);
   - `anon` puede vaciar tablas con `TRUNCATE`, al que RLS no se aplica;
   - `anon` crea tenants;
   - `ui_create_reservation` sigue siendo ejecutable por `anon`, porque 17 y 19 solo revocan de `PUBLIC`.
2. **Hoy los clientes web dependen de esos permisos amplios.** La cancelación desde la alerta (`src/app/page.tsx:318`), «Confirmar pago recibido» (`dashboard/reservations/page.tsx:936`, `ReservationList.tsx:559`), la petición de pago (`actions/emails.ts:335`), la edición genérica (`useReservationStore.ts:264`), Ajustes web (salas, tipos de mesa y turnos), Equipo y el nombre del asistente escriben **directamente** en las tablas. Cerrar los permisos sin migrar antes estos flujos los rompe. Dejarlos abiertos permite que cualquier miembro del personal marque `payment_status='paid'` o cambie `room_id` a una sala ajena (reproducido).
3. **PR #21 corrige bien el aislamiento de las referencias y el doble uso de mesas físicas.** `guard_booking` rechaza salas y mesas ajenas y convierte grupo y mesa en mesas físicas. La idempotencia `request_id` funciona: un reintento devuelve el mismo número y un cambio de datos devuelve `key_reused`. Pero:
   - (a) no revoca `anon` ni ningún permiso directo;
   - (b) sigue aceptando del cliente `status` y `payment_status` al crear (reproducido `seated` + `paid`);
   - (c) introduce una regresión: **una mesa sin `table_type` es imposible de reservar, y borrar un tipo de mesa desde Ajustes bloquea la edición de las reservas futuras con `capacity`** (reproducido);
   - (d) no es reejecutable y el backfill no valida dobles reservas previas.
4. **Orden de migraciones.** 01, 02, 05, 19, 20, 23 y la de PR #21 fallan si se reejecutan. 0001, 06, 08, 11 y 12 se pueden reejecutar «sin error», pero **reabren políticas permisivas o reescriben la numeración**. PR #14 colisiona por versión (`20261216000000`) con main, y además añade otro trigger `BEFORE` en `reservations`. Falta en el repositorio la versión remota `20261215121301 add_waiter_assigned_tables` (solo metadato).
5. **La copia y la reversión son viables y las he ensayado en local.** `pg_dump -Fc` y `pg_restore` dan huellas idénticas (recuentos, secuencia, políticas, ACL de funciones y tablas). La inversa de `20261218000000`, que he escrito y probado, devuelve exactamente las huellas previas (políticas, cuerpos y ACL de funciones, columnas y triggers), conserva la reserva creada después y archiva las asignaciones y las claves de idempotencia.

**Veredicto: no desplegar nada al remoto.** Antes de PR #21 hace falta una migración de endurecimiento de permisos y políticas (todavía no existe en ninguna rama), y antes de esa migración hay que pasar los flujos web directos a RPC.

## 2. Matriz de brechas

Severidad: P0 = aislamiento entre restaurantes, escalada o pérdida de datos; P1 = integridad de reservas o pagos, o regresión funcional; P2 = robustez y deuda.
Cobertura: «Sí» = la corrige una rama o PR activo; «Parcial»; «No».
Evidencia «LAB» = reproducido por mí en local (sección 5). «LEC» = solo lectura de código. «INV» = según el inventario remoto de la ficha 33, sin verificarlo yo.

| ID | Área | Descripción | Evidencia (archivo:línea @ ref) | Sev. | Origen | ¿Cubierta por desarrollo activo? |
|---|---|---|---|---|---|---|
| G01 | RLS | `users_insert_unrestricted WITH CHECK (true)`: un usuario autenticado sin perfil se inserta en `user_profiles` con el `tenant_id` de otro restaurante y `role='owner'`, y desde ese momento lee y escribe ese restaurante (secretos incluidos). | `20260630000002_fix_rls_bootstrap.sql:35-36` @985de88 · LAB (variante remota: `c1_ve_secretos_A=1`) · INV (INSERT concedido) | **P0** | main / #25 | **No** (ni #19 ni #21 tocan políticas) |
| G02 | RLS | `tenant_insert_unrestricted WITH CHECK (true)` y concesión a `anon`: alta anónima de tenants. | `20260630000002…:21-22`; `0001…:2-3` · LAB `anon_insert_tenant_ok` · INV | **P0** | main / #25 | No |
| G03 | RLS | `users_update_restricted` solo comprueba el tenant: un camarero se cambia `role` a `owner` y también puede cambiar `is_active` o el rol de otros. | `20260630000002…:43-44` · LAB `a2_role=owner` · INV | **P0** | main / #25 | No |
| G04 | Esquema/permisos | `TRUNCATE` (y `REFERENCES`/`TRIGGER`) concedidos a `anon`/`authenticated` en las 11 tablas. RLS no limita `TRUNCATE`. La 21 solo revoca `UPDATE, DELETE` en `tables`. | INV (ficha 33) · LAB `anon_truncate_ok` · `20261216010000_revoke_tables_write.sql:7` | **P0** | remoto vs repo / #25 | No |
| G05 | Permisos/RPC | `ui_create_reservation` y `assistant_execute_reservation` siguen ejecutables por `anon`: 17/14/19 hacen `REVOKE … FROM PUBLIC`, que no retira la concesión directa a `anon` heredada de los privilegios por defecto, y `CREATE OR REPLACE` en PR #21 conserva la ACL. | `20261211000000…:100`, `20261215010000…:172`, `20260822010000…:234` @985de88; `20261218000000…:538-545` @0d0bf38 · LAB (`anon_exec_ui_create=t` antes y después de PR #21) · ficha 31 | **P0** | main / #21 | **No**: PR #21 no lo corrige |
| G06 | RPC/aislamiento | `ui_create_reservation` en main no valida que `room_id/table_id/group_id/shift_id/waiter_id` pertenezcan al tenant (es SECURITY DEFINER y las FK son simples). | `20261215010000…:132-166` · LAB `cross_room=bbbb…` · ficha 31 | **P0** | main | **Sí, #21** (`guard_booking` `invalid_room`/`capacity`, `validate_staff_refs`). LAB `invalid_room`. |
| G07 | RLS | UPDATE directo de `reservations` permitido a cualquier miembro del personal del tenant (política `reservations_update` sin `WITH CHECK` de columnas) con grants remotos: `payment_status='paid'`, `room_id` ajeno, etc. | `20260630000000_init.sql:221` · LAB `direct_update=paid / room B` (main) y `direct_update_pr21=paid` (PR #21) | **P0** | main / #25 / #21 | **Parcial**: PR #21 bloquea cambios de asignación (`immutable_allocation`), pero no los de pago ni los demás campos |
| G08 | RLS | Inactivos: `current_tenant_id()` no filtra por `is_active`, así que todas las políticas de lectura y escritura siguen valiendo para personal desactivado. El asistente acepta inactivos (`NOT IN` con `NULL`). | `init.sql:198-201`; `20260822010000…:142` · LAB `inactive_reads_rooms=1`, `inactive_assistant=confirmed` (main) | P1 | main / #25 | **Parcial**: PR #21 cierra las RPC de reserva (`execute_request` exige activo, `:505-507`), no las políticas |
| G09 | RLS/secretos | `tenants` con `smtp_pass`, `stripe_secret_key`, `google_*_token` y `gemini_api_key`, legibles por cualquier miembro del personal (camarero) con el grant remoto de `SELECT`. | `init.sql` + `20260715000000…`, `20260715100000…`, `20260831000000…` · LAB `a2_lee_stripe_secret=t` | P1 | main / #25 | No (23 añade `ui_get_settings` seguro, pero no retira el SELECT directo) |
| G10 | RLS | `groups_all` y `group_members_insert` solo comprueban el grupo: se puede añadir a un grupo propio una mesa de otro tenant. `tables_insert` sigue abierto. | `init.sql:223-226` | P1 | main | **Sí, #21** (`guard_membership` `invalid_member`, `:123-124`) |
| G11 | Storage | Políticas `Auth upload/update room-backgrounds` sin rol ni tenant: cualquiera con la clave anon sube o sobrescribe objetos del bucket. | `20260701000001_storage_room_backgrounds.sql:19,28` | P2 | main | No |
| G12 | RPC/pagos | El alta acepta `status` y `payment_status` enviados por el cliente (`seated`, `completed`, `paid`). | `20261215010000…:154,161` @985de88; `20261218000000…:375,382` @0d0bf38 · LAB `client_status=seated/paid` en las dos | P1 | main / #21 / #28 | **No** (`ui_edit_reservation` sí lo impide; el alta no) |
| G13 | Sync/web | La web depende de escrituras directas que el repositorio nunca concede: cancelar desde alerta `src/app/page.tsx:318`, confirmar pago `dashboard/reservations/page.tsx:936`, `ReservationList.tsx:559`, petición de pago `actions/emails.ts:335`, edición genérica `stores/useReservationStore.ts:264-291`, nombre del asistente `lib/assistant/reservations.ts:41` (main) `:63` (#21), Ajustes `dashboard/settings/page.tsx:50-120`, Equipo `dashboard/staff/page.tsx:124,153`, Android `WaiterRepository.kt:18-44`. Contra una base construida desde el repositorio fallan (`permission denied`, LAB). Contra el remoto solo funcionan gracias a G04/G07. | LAB (variante repo: `permission denied for table reservations`) · LEC | P1 | main / #21 | **Parcial**: #21 pasa las transiciones de estado a `ui_transition_reservation` y la edición a `ui_edit_reservation`; siguen directos cancelar desde alerta, pago, Ajustes web y Equipo |
| G14 | Migración | No reejecutables (fallan en la segunda pasada): 01 (`fk_current_reservation`), 02 (políticas), 05 (`waiters_all`), 19 y 20 (`CREATE FUNCTION`), 23 (`ui_get_settings`), PR #21 (`ADD COLUMN assigned_tables`). | LAB (reejecución en `BEGIN…ROLLBACK`) | P2 | main / #21 | No |
| G15 | Migración | Reejecutables «sin error» pero dañinas: 0001 vuelve a crear `tenant_insert_public` y `users_insert_public`; 06, 08 y 11 sustituyen el numerador por secuencia por la versión MAX; 12 vuelve a hacer `setval` desde `RIGHT(…,6)` (puede retroceder la secuencia). `scripts/setup.sql` y `scripts/fix_trigger.sql` también reescriben el numerador a MAX por tenant, y `setup.sql` contiene además un email personal en claro. | LAB (reejecución) · LEC `scripts/setup.sql:1-16` | P1 | main | No |
| G16 | Migración/esquema | La versión remota `20261215121301 add_waiter_assigned_tables` no existe en el repositorio (`waiters.assigned_tables text NOT NULL`, formato opaco). `supabase db push` vería un historial divergente. | Fichas 31 y 33 · INV | P1 | remoto / #25 | No |
| G17 | Migración | PR #14 usa la versión `20261216000000`, ya ocupada en main por `ui_set_table_status`: colisión en `supabase_migrations.schema_migrations` (se omitiría o fallaría). Además añade `guard_reservation_checkout` (BEFORE INSERT/UPDATE/DELETE) junto al `guard_booking` de #21, y la interacción con `ui_edit_reservation` (pone `payment_status='pending'`) no está probada. | `gh pr view 14`; `20261216000000_reservation_checkout.sql:30-75` @d566a77 | **P1** (P0 si se fusiona tal cual) | #14 vs main/#21 | No |
| G18 | Migración/datos | Backfill de PR #21: `assigned_tables` se calcula con la composición **actual** de los grupos, no con la histórica. `assigned_capacity` queda `NULL` si alguna mesa no tiene tipo, y cualquier edición posterior de esas reservas falla con `capacity`. No hay comprobación previa de solapamientos ya existentes, que pasarían a bloquear ediciones con `table_conflict`. | `20261218000000…:6-15, 78-79` @0d0bf38 | P1 | #21 | No |
| G19 | Esquema/regresión | Con PR #21, una mesa sin `table_type` (columna nullable, `ON DELETE SET NULL`) no se puede reservar, y `ui_delete_table_type` deja las reservas futuras de esas mesas sin poder editarse. | `20261218000000…:67-79`; `20261217000000_ui_settings.sql:218-235` · LAB `untyped_table → capacity`, `edit_after_type_delete → capacity` | **P1** | #21 | No |
| G20 | Sync | Cancelar por voz una reserva `seated` deja la mesa `occupied` con `current_reservation_id` apuntando a la reserva cancelada. | `20261218000000…:451-453` (y `20260822010000…:179-181` en main) · LAB `table_after=occupied/t` | P2 | main / #21 | No |
| G21 | Sync/concurrencia | Main: el bloqueo asesor usa `tenant:date`. No cubre cruces de medianoche, ni grupo contra mesa (G56 14:00 / mesa 6 14:15), ni ediciones por voz sin `date` (clave `tenant:`). | `20261215010000…:99-130`; `20260822010000…:146` · fichas 31 y 33 (R4) | P1 | main / #28 | **Sí, #21** (bloqueo por tenant `hashtextextended(tenant,42)` + solapamiento por `assigned_tables` con fecha y hora) |
| G22 | Sync | Idempotencia: una sola clave pendiente por (tenant, actor, canal). En web, `localStorage` se comparte entre pestañas, así que dos altas simultáneas en dos pestañas reciben la misma clave y la segunda da `key_reused`. La tabla `reservation_internal.requests` no tiene retención. Tras revertir #21, las claves pendientes de los clientes dejarían de deduplicar. | `src/lib/reservationRequest.ts:3-13` @0d0bf38; `ReservationRepository.kt:76-112`; `20261218000000…:287-290,495-535` · LAB (reintento con la misma clave → mismo número; datos cambiados → `key_reused`) | P2 | #21 / #28 | Parcial (#21 introduce el mecanismo) |
| G23 | RPC | `current_tenant_id()` es SECURITY DEFINER sin `search_path` fijo y con `EXECUTE` de `PUBLIC` (los clientes de #21 la llaman por RPC). | `init.sql:198-201` · LAB `anon_exec_current_tenant_id=t` | P2 | main | No |
| G24 | Concurrencia | PR #21 serializa **todas** las altas y ediciones de un tenant (`advisory lock` por tenant) y rechaza niveles de aislamiento distintos de READ COMMITTED. Falta medir la carga. `assistant_table_candidates` ya no filtra por fecha (recorre todas las reservas activas del tenant). | `20261218000000…:46-47, 241-249` | P2 | #21 / #28 | No |
| G25 | Numeración | `LPAD(…,6)` trunca por encima de 999999. 12 hace `setval` desde los 6 últimos caracteres. La secuencia es global (no por tenant) y anual solo de nombre. | `20260715300000…:5-9,20` · fichas 31 y 33 | P2 | main | No |
| G26 | Grupos | `guard_membership` solo protege el DELETE de `table_groups`. `UPDATE table_groups SET is_active=false/room_id=…` no está protegido aunque haya reservas activas. | `20261218000000…:139-140` | P2 | #21 | No |
| G27 | Esquema/doc | `infra/sql/01_schema.sql` y `02_rls.sql` divergen de `supabase/migrations` (por ejemplo, `logs_insert`/`logs_select` y otras políticas iniciales). Es una fuente de verdad duplicada. | `infra/sql/02_rls.sql` vs `20260630000000_init.sql` | P2 | main | No |
| G28 | Entorno | `supabase/config.toml` declara `major_version = 17`. El laboratorio de las fichas 31 y 33 y el mío usan PostgreSQL 18 local. El volcado de producción debe hacerse con un `pg_dump` ≥ la versión del servidor. | `supabase/config.toml:42` | P2 | — | — |

## 3. Detalle por tema

### 3.1 Orden e idempotencia de migraciones
- El orden lexicográfico de `supabase/migrations` **no** es el historial aplicado en remoto. Según las fichas 31 y 33, el historial comunicado cubre 01–07 más una entrada sin SQL (`20261215121301`). Lo que hay de la 08 a la 24 en remoto es una mezcla de cambios manuales y definiciones que difieren (numerador y alta, con huellas brutas distintas).
- **No ejecutar `supabase db push` ni `migration repair` a ciegas.** Antes hay que conciliar `schema_migrations` con un inventario autorizado y generar un diferencial mínimo revisado.
- Reejecución (LAB, sección 5.2): fallan 01, 02, 05, 19, 20, 23 y PR #21. 0001 reabre políticas permisivas. 06, 08 y 11 reescriben el numerador. 12 repite `setval`.
- La cadena de dependencias para Ajustes (23 → 24) y para Agenda y formulario (18, 19, 22) ya la documenta la ficha 31. No la repito.

### 3.2 Conflictos entre ramas
- PR #21 está apilada sobre PR #19. Orden de fusión obligatorio: #19 y después #21. #19 no tiene migraciones, así que su único efecto SQL es el test.
- PR #21 y PR #14 modifican el mismo flujo de pago en `reservations` con dos triggers BEFORE (`guard_booking` y `guard_reservation_checkout`; se disparan en orden alfabético). PR #14 tiene además una versión duplicada (G17). Hay que renombrar la versión de PR #14 (por ejemplo `20261219…`) y ensayar #19 + #21 + #14 juntas.
- Los parches R4 de la ficha 33 (`physical.sql`, `guard.sql`) **no están en ninguna rama**. PR #21 es una implementación distinta (`guard_booking`, `assigned_tables`) que cubre el mismo caso G56/mesa 6. El laboratorio R4 no valida PR #21 directamente.

### 3.3 RLS ausentes o demasiado amplias
G01–G05, G07–G11 y G23. Ninguna rama activa contiene una migración de endurecimiento. Contenido mínimo propuesto (solo descrito, no escrito como código):
1. Sustituir `users_insert_unrestricted`, `tenant_insert_unrestricted` y `users_update_restricted` por un alta solo desde el servidor (`service_role`, ya lo usa `actions/auth.ts`) y por un UPDATE de perfil limitado a columnas no privilegiadas o hecho vía RPC.
2. `REVOKE TRUNCATE, REFERENCES, TRIGGER ON ALL TABLES IN SCHEMA public FROM anon, authenticated`. `REVOKE ALL … FROM anon` en las tablas de negocio. `ALTER DEFAULT PRIVILEGES … REVOKE …` para los objetos futuros.
3. `REVOKE EXECUTE … FROM anon` explícito en todas las RPC SECURITY DEFINER, no solo `FROM PUBLIC`.
4. Que `current_tenant_id()` filtre `is_active` y tenga `SET search_path=''`.
5. Retirar `SELECT` directo sobre `tenants` (o concederlo por columnas sin secretos) y usar `ui_get_settings`.
6. Retirar `INSERT/UPDATE/DELETE` directos de `reservations` **solo después** de migrar los flujos de G13 a RPC (cancelar con `ui_transition_reservation`, confirmar pago con una RPC específica owner/manager).
7. Fijar `status` y `payment_status` en servidor al crear (G12).

### 3.4 Columnas y constraints divergentes
- Remoto sí, repositorio no: `waiters.assigned_tables` (G16).
- Según el inventario de la ficha 33, `gemini_api_key` no aparece en remoto, aunque la 16 la crea y `ui_get_settings` la referencia. Si falta, `ui_get_settings` falla con «column does not exist». Hay que confirmarlo con un inventario autorizado.
- PR #21: nuevas `reservations.assigned_tables uuid[] NOT NULL DEFAULT '{}'` y `assigned_capacity int`. Coinciden de nombre con `waiters.assigned_tables (text)` en remoto, aunque son tablas y tipos distintos (riesgo de confusión en los clientes).
- PR #14: seis columnas `stripe_*` con `UNIQUE`, más la tabla `stripe_deposit_observations`.
- `tables.table_type_id` nullable frente a la exigencia de capacidad de PR #21 (G19). Opciones: `NOT NULL` con backfill, o tratar «sin tipo» como capacidad desconocida que solo admite reservas sin asignar.

### 3.5 Riesgos de sincronización offline/online (#28)
- Altas: con PR #21, la clave estable `request_id` persiste antes del envío (Android `SharedPreferences.commit()`, web `localStorage`). Si se pierde la respuesta, el reintento con los mismos datos devuelve la misma fila (LAB). Si se reintenta con datos cambiados, devuelve `key_reused` (PT409) y obliga a una confirmación explícita. **Sin PR #21 no hay deduplicación**, y un reintento tras una pérdida de conexión duplica la reserva.
- Ediciones: `ui_edit_reservation` y `ui_update_party_size` usan `p_seen = updated_at` y devuelven `stale` (PT409). La edición genérica directa del store web (`useReservationStore.ts:264`) **no** tiene control de versión: última escritura gana.
- Cancelación web desde alerta (`page.tsx:318`): no comprueba el error y refresca igual. Sin grant directo falla en silencio; con grant omite las reglas de transición.
- Pagos: «Confirmar pago recibido» escribe `paid` directamente y no es idempotente frente al webhook de Stripe. PR #14 intenta blindarlo, pero no está integrado con #21.
- Voz: cancelar una reserva sentada deja la mesa ocupada (G20).
- Pendiente según #28 y sin ejecutar por nadie: regresión cruzada real de las dos apps tras perder la conexión, alta simultánea desde Android y web en el mismo tenant, cambio de grupo durante una reserva activa, y cambio de horario estacional (la hora es local sin zona).

## 4. Plan mínimo de copia, restauración y reversión ensayada

> Solo descrito para el remoto. Ningún paso de esta sección se ha ejecutado contra Supabase remoto. Los pasos marcados con ✔ se han ensayado en un clúster local aislado (sección 5).

### 4.1 Requisitos previos (bloqueantes)
1. Aprobación explícita del fundador sobre el diferencial exacto, con su SHA.
2. Inventario autorizado del remoto sin filas de negocio: `schema_migrations`, `pg_get_functiondef` + ACL, políticas, grants de tablas, columnas y secuencias, `ALTER DEFAULT PRIVILEGES`, triggers, `last_value/is_called` de `reservation_number_seq`.
3. Confirmar que hay PITR activo y una ventana de WAL disponible (panel de Supabase). Anotar la marca temporal del corte.

### 4.2 Copia (en el día de la intervención, por quien tenga la credencial; nunca en el informe)
```bash
# pg_dump >= versión del servidor (config.toml: 17). Conexión directa, no pooler.
pg_dump "$DB_URL" -Fc --no-owner --no-privileges -n public -n reservation_internal -f pre_<ts>.dump   # datos+esquema
pg_dump "$DB_URL" --schema-only -n public -n storage -n auth -f pre_<ts>_schema.sql                  # definiciones
pg_dumpall --roles-only ... (si el plan lo permite) / o: supabase db dump --linked -f pre_<ts>_schema.sql
supabase db dump --linked --data-only -f pre_<ts>_data.sql   # alternativa con la CLI
psql "$DB_URL" -At -f snapshot_hashes.sql > pre_<ts>.hashes  # ver 4.4
```
- Cifrar en reposo (`age`/`gpg`) y calcular el SHA-256 del fichero. Custodia autorizada, nunca en el repositorio.
- Hacer además la copia física/PITR gestionada por Supabase (el volcado lógico no sustituye al PITR).

### 4.3 Ensayo en una pila local aislada
1. Elegir una de dos opciones:
   - (a) Clúster PostgreSQL local nuevo en loopback y puerto dedicado, con `initdb` en un directorio temporal ✔.
   - (b) `supabase start` con la configuración del repositorio. Solo pila Docker local, **sin `supabase link`** ni variables del proyecto remoto.
2. Restaurar: `createdb restored && pg_restore -d restored --exit-on-error --no-owner pre_<ts>.dump` ✔ (con un dump sintético).
3. Comparar huellas origen/destino (4.4) ✔ → deben ser idénticas.
4. Aplicar el diferencial candidato en `BEGIN … ROLLBACK` y comparar las huellas con el estado previo. Después, aplicarlo con `COMMIT`.
5. Ejecutar las suites `supabase/tests/{service_read,table_status,web_form_read,ui_settings,commitments}.sql`, las sondas negativas `audit/lab/probe_pre.sql` y `probe_pr21.sql` (deben fallar todas las P0) y una regresión web y Android contra la pila local.
6. Aplicar la inversa (4.5) ✔ y comparar con las huellas previas ✔.
7. Repetir los pasos 2–6 desde cero en un clúster nuevo (no reutilizar el anterior: las secuencias avanzan).

### 4.4 Criterios de éxito (huellas)
- Recuentos por tenant de `reservations`, `tables`, `table_groups`, `table_group_members`, `user_profiles` y `waiters`. Recuento por `status` y `payment_status`.
- `md5` de `pg_policies` (`policyname||qual||with_check`), de `pg_proc` (`regprocedure||md5(prosrc)||proacl`) en `public` y `reservation_internal`, de `pg_class.relacl` en `public`, de `information_schema.columns` y de `pg_trigger`.
- `reservation_number_seq.last_value` mayor o igual que el previo (nunca menor), sin números duplicados, y `max(reservation_number)` coherente.
- Sondas negativas: `anon` sin `EXECUTE` en RPC de negocio, sin `TRUNCATE`, sin `INSERT` en `tenants`/`user_profiles`; un camarero no puede ascenderse; sala ajena → `invalid_room`.
- Suites verdes antes y después de restaurar. Web y Android: alta, edición, cancelación, sentar, liberar, pago y Ajustes.
- Si un criterio falla, se para y se revierte.

### 4.5 Orden de reversión por migración (de la más reciente a la más antigua; cada inversa en su propia transacción con `lock_timeout`)

| Paso | Migración | Inversa | Preservar | Ensayado |
|---|---|---|---|---|
| R1 | PR #14 `…reservation_checkout` (si se aplica) | `DROP TRIGGER guard_reservation_checkout`, `DROP FUNCTION guard_reservation_checkout()`. **No** borrar las columnas `stripe_*` ni `stripe_deposit_observations`: se mueven a un esquema de archivo o se conservan. | Sesiones Stripe y observaciones (conciliación con Stripe por `session_id`) | No |
| R2 | PR #21 `20261218000000` | Script `audit/lab/reverse_20261218.sql`: archiva `assigned_tables/assigned_capacity` y `reservation_internal.requests` en `rollback_archive`, elimina triggers y funciones nuevas, restaura `assistant_*` (14) y `ui_create/ui_transition` (19) con `CREATE OR REPLACE`, elimina el índice y las columnas. **Antes**: detener los clientes que envían `request_id` (Android y web de #21), porque tras la reversión el servidor ignora la clave y un reintento duplica. | Reservas creadas después del corte, asignaciones y claves | **✔ LAB**: huellas idénticas a las previas, 2 reservas conservadas, archivo con 2 asignaciones y 1 clave |
| R3 | Endurecimiento de permisos (futura) | Reconceder **solo** lo que necesite un cliente que siga activo. Nunca reabrir G01–G05. | — | — |
| R4 | 24 | `CREATE OR REPLACE` con la versión de 23 (sin defaults: requiere `DROP FUNCTION` y `CREATE`, porque los defaults no se pueden quitar con `REPLACE`). Volver a aplicar los grants. | — | No |
| R5 | 23 | `DROP FUNCTION` de las 7 funciones `ui_*settings*` (Android Ajustes deja de funcionar). | — | No |
| R6 | 22 / 18 | `REVOKE SELECT …` (rompe el formulario web: no recomendado). | — | No |
| R7 | 21 / 20 | Volver a crear `tables_update/tables_delete` y los grants solo si no hay clientes nuevos. `DROP FUNCTION ui_set_table_status`. | — | No |
| R8 | 19 | `DROP FUNCTION ui_transition_reservation` y `CREATE OR REPLACE ui_create_reservation` con la versión de 17 (reabre el fallo de inactivos: no recomendado). | — | No |
| — | 01–16 | No se revierten: esquema base y datos. Recuperación solo restaurando en una base aparte y conciliando. | — | — |

Reglas: nada de `DROP … CASCADE`, nada de `supabase db reset` contra el remoto y nunca restaurar encima de la base activa. Si hay que recuperar datos, se restaura en una base separada (PITR o dump) y se concilian por `id` las altas, cambios, cancelaciones y pagos posteriores al corte (Stripe por `session_id/intent`) antes de reabrir.

## 5. Qué se comprobó ejecutando y qué se revisó leyendo

### 5.1 Comandos ejecutados (todos locales o de solo lectura)
- `git fetch`, `git log`, `git diff --stat origin/main...origin/<rama>`, `git show <ref>:<fichero>`, `git grep` sobre `origin/main`, `origin/fix/and006-capacidad-ajustes` y `origin/fix/and006-reservas-r4c`.
- `gh issue view 25/28`, `gh pr list`, `gh pr view 14/19/20/21/22` (solo lectura).
- `orca bot item list --all`, `orca bot item show --id 31/33` y lectura de los adjuntos (conciliación, README y R4).
- **Laboratorio**: PostgreSQL 18.1 local (`C:/Program Files/PostgreSQL/18/bin`), `initdb` en un directorio temporal, `127.0.0.1:58991`, sin red externa, detenido y borrado al terminar. Dos variantes:
  - `repo`: solo lo que conceden las migraciones;
  - `remote`: `ALTER DEFAULT PRIVILEGES … GRANT ALL … TO anon, authenticated`, que imita el inventario de la ficha 33.

  Bootstrap mínimo (roles, `auth.uid()` simulado, `storage.objects`). Datos ficticios: dos restaurantes («Ficticio A», «Ficticio B»), un owner y un camarero en A, un owner en B, mesas con y sin tipo.

### 5.2 Resultados de laboratorio
| Prueba | repo | remote |
|---|---|---|
| 01–24 aplican en orden | OK | OK |
| Reejecución | Fallan 01, 02, 05, 19, 20, 23; el resto «OK» (ver G15) | — |
| `anon` EXECUTE `ui_create_reservation` (main) | f | **t** |
| `anon` TRUNCATE / INSERT tenants | denegado | **permitido** |
| Usuario nuevo se hace owner de A y ve secretos | denegado (sin grant) | **permitido** |
| Camarero se asciende a owner | denegado | **permitido** |
| Camarero lee `stripe_secret_key` | denegado | **permitido** |
| Alta con sala/mesa de B (main) | **aceptada** | **aceptada** |
| Alta con `status=seated`, `payment_status=paid` (main) | **aceptada** | **aceptada** |
| UPDATE directo `paid` + `room_id` ajeno (main) | denegado (rompe la web) | **aceptado** |
| Inactivo lee salas / crea por voz (main) | **sí / sí** | **sí / sí** |
| PR #21 aplica sobre 01–24 | OK (reejecución: falla) | OK |
| PR #21: `anon` EXECUTE `ui_create_reservation` | f | **t** (ACL conservada) |
| PR #21: sala/mesa de B | `invalid_room` ✔ | `invalid_room` ✔ |
| PR #21: `status/payment_status` del cliente | **aceptado** | **aceptado** |
| PR #21: mesa sin tipo | **`capacity`** | **`capacity`** |
| PR #21: editar tras borrar tipo | **`capacity`** | **`capacity`** |
| PR #21: misma `request_id` ×2 / datos cambiados | mismo número ✔ / `key_reused` ✔ | igual |
| PR #21: cancelar por voz una reserva sentada | mesa queda `occupied` | igual |
| PR #21: UPDATE directo `paid` | denegado | **aceptado** |
| `pg_dump -Fc` → `pg_restore` | — | huellas idénticas ✔ |
| Inversa de PR #21 tras una alta posterior | huellas = previas ✔, datos conservados ✔ | — |

Scripts reproducibles (sin credenciales, con datos ficticios), sin commitear: `audit/lab/bootstrap.sql`, `fixtures.sql`, `probe_pre.sql`, `probe_pr21.sql`, `reverse_20261218.sql`.

### 5.3 Revisado solo leyendo código
G09–G11, G16–G18, G20–G28 en lo que va más allá de las pruebas de la tabla, los flujos de cliente de G13, la interacción de PR #14 con PR #21, la gestión de claves en Android y web, y el divergente `infra/sql`. **No se verificó nada contra el remoto.** Todo lo marcado INV procede del inventario de la ficha 33.

### 5.4 Límites
El laboratorio no replica PostgREST, JWT, `service_role` real, Supabase Storage, la caché de esquema ni los propietarios gestionados. No probé carga ni concurrencia real (la ficha 33 sí probó la carrera de R4 sobre #19), ni PITR, ni clientes reales.

## 6. Pendientes y preguntas abiertas

| # | Pendiente / pregunta | Corresponde a |
|---|---|---|
| Q1 | Obtener bajo autorización un inventario actualizado de grants y ACL efectivos en remoto, en especial `TRUNCATE` y `anon` en las tablas y en las RPC, y `ALTER DEFAULT PRIVILEGES`, para confirmar o descartar G01–G05 en producción. | Líder Técnico → Fundador (autoriza) |
| Q2 | ¿Hay alta anónima legítima (formulario público) que necesite `anon`? Si no la hay, revocar `anon` en todo. | PM / Fundador |
| Q3 | Escribir la migración de endurecimiento (3.3) y migrar antes los flujos web directos de G13 a RPC. ¿Va en una PR nueva o se amplía #21? | Líder Técnico (decide) → Desarrollo |
| Q4 | PR #21: fijar `status/payment_status` en el servidor al crear (G12), tratar las mesas sin tipo (G19), prevalidar el backfill (G18), hacer la migración reejecutable o protegida (G14) y añadir `REVOKE … FROM anon` explícito (G05). | Desarrollo (autor de #21) |
| Q5 | PR #14: renombrar la versión `20261216000000` y ensayarla junto a #19 y #21. | Desarrollo (autor de #14) / Líder Técnico |
| Q6 | Incorporar al repositorio la migración remota `20261215121301 add_waiter_assigned_tables` con el DDL real y confirmar si existe `tenants.gemini_api_key` en remoto. | Líder Técnico (con inventario autorizado) |
| Q7 | Retirar o archivar `scripts/setup.sql` y `scripts/fix_trigger.sql` (reescriben el numerador; `setup.sql` contiene además un email personal en claro) y aclarar el papel de `infra/sql`. | Líder Técnico |
| Q8 | Regresión cruzada real de #28 (dos clientes, pérdida de conexión, medianoche, grupos mutables, duración 15–720, 409) sobre el SHA exacto de #21, con datos ficticios. | QA Sénior |
| Q9 | Confirmar el contrato común de duración 15–720 en web, Android y voz (hoy la web usa 90 por defecto sin validar). | PM / Analista Funcional |
| Q10 | Medir el coste del bloqueo por tenant de #21 con carga realista. | Desarrollo / QA |
| Q11 | Ensayar PITR y la restauración física en un destino separado antes de cualquier intervención. | Fundador (acceso al panel) / Líder Técnico |
