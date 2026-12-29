# P0 #25 · Aislamiento entre restaurantes: migración, reversión y pruebas

Fecha: 29-12-2026 · Rama `u76649003/p0-25-aislamiento-restaurantes`, creada desde `origin/main` 985de88 · Base de la auditoría previa: [P0-25-sql-audit.md](P0-25-sql-audit.md).
Todo se ha ejecutado contra un Supabase local en Docker. No se ha tocado el proyecto remoto ni las ramas de PR #19, #20 y #21. Solo se han usado datos ficticios y ninguna credencial.

## Entregables

| Fichero | Qué es |
|---|---|
| `supabase/migrations/20261229000000_tenant_isolation_hardening.sql` | Migración nueva, idempotente. Guarda una instantánea en su primera aplicación. |
| `supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql` | Reversión manual. Restaura exactamente la instantánea. Está fuera de `migrations/` para que no se aplique sola. |
| `supabase/tests/tenant_isolation.sql` | 61 comprobaciones con dos restaurantes, owner, camarero, inactivo y un usuario sin perfil. Modo estricto por defecto y `-v report=on` para documentar el estado previo. |
| `supabase/tests/security_fingerprint.sql` | Huella de privilegios efectivos, políticas, funciones, columnas y recuentos. Sirve para comparar aplicar y revertir. |
| `supabase/tests/service_read.sql` | Ajuste de una aserción (ver Riesgos, punto 5). |
| `audit/lab/run-supabase-local.log` | Salida íntegra de la ejecución. |
| `audit/lab/snapshot_vs_live.sql` | Compara el estado vivo con la instantánea (0 diferencias = reversión exacta). |

## 1. Inventario de fugas entre restaurantes

Evidencia: «LOCAL» = reproducido en el Supabase local antes de la migración (log, sección «Estado previo»). «INV» = inventario remoto de la ficha Orca 33, sin verificarlo yo.

| ID | Objeto (archivo:línea @985de88) | Severidad | Cómo se explota (datos ficticios) | Evidencia | Estado tras la migración |
|---|---|---|---|---|---|
| G01 | Política `users_insert_unrestricted` `WITH CHECK (true)` (`20260630000002_fix_rls_bootstrap.sql:35-36`) | **P0** | Un usuario autenticado sin perfil hace `INSERT INTO user_profiles(id, tenant_id, role) VALUES (<su uid>, <tenant A>, 'owner')` y pasa a leer y escribir A (secretos incluidos). | LOCAL `[grants-remotos] B1 ok`; INV (INSERT concedido) | Cerrada: se eliminan las políticas de alta y el grant. `B1 → 42501` en las dos fases. |
| G02 | `tenant_insert_unrestricted` / `tenant_insert_public` `WITH CHECK (true)` (`…0002…:21-22`, `…0001…:2-3`) | **P0** | `anon` hace `INSERT INTO tenants` (alta anónima, spam o suplantación). | LOCAL `B2 ok`; INV | Cerrada (`B2 → 42501`). El registro sigue funcionando porque usa `service_role` (`src/app/actions/auth.ts:61-90`). |
| G03 | `users_update_restricted` solo con tenant (`…0002…:43-44`) | **P0** | Un camarero hace `UPDATE user_profiles SET role='owner' WHERE id=<sí mismo>`. Un inactivo se reactiva. | LOCAL `B3 → owner`, `B4 → true` | Cerrada: sin grant de escritura y con una política que solo permite tocar el propio perfil sin cambiar `role` ni `is_active`. |
| G04 | Grants `TRUNCATE/REFERENCES/TRIGGER/MAINTAIN` a `anon` y `authenticated`, procedentes de los privilegios por defecto de Supabase (también en la CLI 2.108 local: `anon=Dxtm`) | **P0** | `anon` hace `TRUNCATE reservation_logs` (RLS no aplica a TRUNCATE) o `LOCK TABLE`. | LOCAL `B12 ok`, `A2=11`, `A3=11`; INV | Cerrada para los objetos actuales y futuros (`A1–A3 = 0`, `B12 → 42501`). |
| G04b | `UPDATE` (setval) sobre `reservation_number_seq` para `authenticated` y `anon` (mismos privilegios por defecto, `anon=w`) | **P0** | Cualquier sesión hace `setval('reservation_number_seq', 1)`: las altas siguientes de **todos** los restaurantes fallan con `23505 duplicate key reservations_reservation_number_key`. La secuencia es global. | LOCAL: `B13 ok` y después `B20 → 23505` | Cerrada: `authenticated` conserva `nextval` (USAGE) y pierde setval. `B13 → 42501`. |
| G05 | `EXECUTE` de `anon`/`PUBLIC` sobre funciones SECURITY DEFINER. `REVOKE … FROM PUBLIC` no retira la concesión directa a `anon` (`20261211000000…:100`, `20261215010000…:172`, `20260822010000…:234`) | **P0** | `anon` llama a RPC con privilegios del propietario. En local queda 1 función expuesta (`current_tenant_id()`). En remoto, según la ficha 31, también `ui_create_reservation` y `assistant_execute_reservation`. | LOCAL `A5=1`; fichas 31 y 33 | Cerrada: `app_private.enforce_rpc_acl()` revoca `PUBLIC`/`anon` y conserva `authenticated`/`service_role` (`A5=0`, `A8` conserva los 9 contratos de cliente). |
| G07 | `reservations_insert/update` solo con tenant (`init.sql:220-221`) | **P0** (con grants remotos) | Con UPDATE concedido, un owner de A pone `room_id`, `table_id`, `shift_id` o `waiter_id` de B en una reserva propia. | LOCAL `[grants-remotos] B14/B15/C1 ok` | Cerrada: `WITH CHECK app_private.reservation_refs_ok(...)` (`B14`, `B15`, `C1 → 42501`; `C2` propio → ok). |
| G08 | `current_tenant_id()` sin `is_active` ni `search_path` (`init.sql:198-201`) | P1 | Un perfil desactivado sigue leyendo salas y reservas y crea por voz y por formulario. | LOCAL `B7`–`B10` | Cerrada (`B7 null`, `B8 0`, `B9 not_authorized`, `B10 not_authenticated`). |
| G10 | `group_members_insert` y `tables_insert` sin comprobar mesa ni tipo (`init.sql:215,225`) | P1 | Con grants remotos: mesa de B en grupo de A, mesa de A con tipo de B. | LOCAL `[grants-remotos] B16/B17 ok` | Cerrada (`B16`–`B18 → 42501`). |
| G11 | Storage `Auth upload/update room-backgrounds` sin rol (`20260701000001…:19,28`) | P2 | Subida o sustitución anónima en el bucket. | Lectura de código | Limitada a `authenticated`. Pendiente: prefijo por restaurante en las rutas (requiere cambiar el cliente). |
| G06 | `ui_create_reservation` no valida pertenencia de `room/table/group/shift/waiter` (`20261215010000…:132-166`) | **P0** | Un owner de A crea una reserva con sala o mesa de B (ficha 31 y auditoría previa). | Auditoría previa (LAB) | **No incluida a propósito**: la cubre PR #21 (`guard_booking`). Duplicarla chocaría con su `CREATE OR REPLACE`. |
| G09 | `SELECT` de `tenants` con secretos (`smtp_pass`, `stripe_secret_key`, `google_*_token`, `gemini_api_key`) para todo el personal | P1 | Un camarero lee `stripe_secret_key` (`getProfile` hace `select('*')` en `src/app/actions/auth.ts:184-188` y devuelve el tenant al navegador). | Auditoría previa (LAB) | **No incluida**: hay que mover antes las lecturas de servidor (`emails.ts:45`, `api/assistant/chat/route.ts:36`, `api/test-email/route.ts:14`, `dashboard/settings/page.tsx:179`) a `service_role` tras comprobar el rol. |
| G12 | El alta acepta `status` y `payment_status` del cliente | P1 | Un camarero crea `seated` + `paid`. | Auditoría previa (LAB) | No incluida: es el cuerpo de la RPC (PR #21). |
| G13 | Escrituras directas web en `reservations` (`page.tsx:318`, «Confirmar pago», `emails.ts:335`, store) | P1 | Con el grant remoto, cualquier miembro del personal pone `payment_status='paid'`. | Auditoría previa (LAB) | No incluida: retirar el UPDATE rompe la web. Requiere migrar antes esos flujos a RPC. Las referencias cruzadas ya quedan bloqueadas (G07). |

## 2. Migración propuesta (resumen)

1. Una instantánea única (`app_private.hardening_20261229_snapshot`) guarda ACL de tablas, secuencias y funciones de public, privilegios por defecto del rol de migraciones, políticas afectadas y la definición de `current_tenant_id()`.
2. `current_tenant_id()`: solo perfiles activos y `search_path=''`.
3. Funciones auxiliares en `app_private`, esquema no expuesto por PostgREST: `reservation_refs_ok`, `table_refs_ok`, `group_member_ok` y `own_profile_unchanged`.
4. Políticas:
   - se eliminan las altas libres de `tenants` y `user_profiles`;
   - el perfil solo puede tocarse a sí mismo sin cambiar `role` ni `is_active`;
   - `reservations_insert/update`, `tables_insert` y `group_members_insert` validan pertenencia;
   - storage solo para `authenticated`.
5. Grants:
   - se retiran `TRUNCATE/REFERENCES/TRIGGER/MAINTAIN` de `anon` y `authenticated`, y todos los privilegios de `anon` en tablas y secuencias;
   - en secuencias, `authenticated` pasa de UPDATE a USAGE;
   - se retiran `INSERT/DELETE` de `tenants` e `INSERT/UPDATE/DELETE` de `user_profiles` para `authenticated`;
   - se aplican los mismos cambios a los privilegios por defecto.
6. `app_private.enforce_rpc_acl()`: ninguna SECURITY DEFINER de public queda ejecutable por `PUBLIC` o `anon`, y se conserva el acceso existente de `authenticated` y `service_role`. Debe volver a llamarse después de fusionar cualquier migración que cree RPC (por ejemplo PR #21).

**Qué no cambia:** contratos RPC, firmas, cuerpos de las funciones de reserva y ajustes, columnas, datos, y los grants que hoy usan la web y Android (`SELECT` del formulario, `UPDATE` de `tenants` para Ajustes y Google, `UPDATE` de `reservations` para los flujos directos).

## 3. Resultados ejecutados (Supabase local)

Entorno: `supabase start` (CLI 2.108.0) con un `config.toml` copiado a un directorio temporal (`project_id = "p025iso"`, puertos 54520–54583) para no chocar con las pilas `usb21r5` y `and006qa` de otros workspaces. Contenedor `supabase_db_p025iso`, PostgreSQL 17.6, con `postgres` sin superusuario, como en el proyecto gestionado.

La CLI aplicó 01–19 y agotó el tiempo de espera de arranque (Docker recién iniciado). 20–24 las apliqué con `psql` como `postgres` y las registré en `supabase_migrations.schema_migrations`.

| Paso | Resultado |
|---|---|
| Estado previo, `tenant_isolation.sql -v report=on` | **27 FAIL**: A1–A5; inactivo B7–B10; B12 TRUNCATE anónimo; B13 setval, que rompe las altas con 23505; y con grants remotos, B1–B4, B14–B17 y C1. |
| Aplicar (1.ª) | OK. `enforce_rpc_acl` procesa 14 funciones. |
| Reaplicar sin revertir | OK. Huella idéntica (idempotente). |
| `tenant_isolation.sql` estricto | **61 PASS, `tenant_isolation: OK`** |
| Revertir (1.ª) | OK. `snapshot_vs_live`: **0 diferencias de ACL, 0 de políticas, `current_tenant_id` idéntica**. Reaparecen los mismos FAIL que en el estado previo. Las 3 filas ficticias persistentes se conservan. |
| Aplicar (2.ª) | Huella = la de la 1.ª aplicación. Pruebas OK. |
| Revertir (2.ª) | Huella = la de la 1.ª reversión. 0 diferencias. |
| Aplicar (3.ª, estado final) | Huella = la de la 1.ª aplicación. |
| Suites existentes con la migración | `service_read` OK (tras el ajuste del punto 5 de Riesgos), `table_status` OK, `web_form_read` OK, `ui_settings` OK, `tenant_isolation` OK. |
| Suites existentes revertida | Las 4 OK. |
| PR #21 (0d0bf38) aplicada encima en `BEGIN/ROLLBACK` | Aplica sin errores. 0 SECURITY DEFINER ejecutables por `anon` antes y después de `enforce_rpc_acl` (18 funciones). `ui_edit_reservation` sigue disponible para `authenticated`. Las 5 políticas endurecidas siguen intactas. |

Huellas (privilegios efectivos sin grantor, políticas, funciones, columnas, filas):
- aplicada: `acl 7dc72734… (244)`, `policies c03c0d9f… (24)`, `functions 641544aa… (16)`, `columns 488b35a5… (142)`;
- revertida: `acl c8468044… (341)`, `policies 4c41313d… (26)`, `functions b4f62ea6… (16)`, `columns 488b35a5…`.

## 4. Plan de migración (para revisión del Líder Técnico)

**Orden recomendado**
1. Fusionar PR #19 → PR #21 (apiladas), con los arreglos de #21 que señala la auditoría (G12, G19).
2. Fusionar esta migración (`20261229000000`), que es posterior a `20261218000000`. Si #21 entrara después, ejecutar `SELECT app_private.enforce_rpc_acl();` en su propia migración o reejecutar esta, que es idempotente.
3. PR #14 debe renombrar su versión `20261216000000`, que colisiona con main.
4. En una fase posterior, cuando existan los flujos RPC de G13 y las lecturas de servidor de G09: retirar el UPDATE directo de `reservations` y el SELECT de columnas secretas de `tenants`.

**Antes de tocar el remoto (bloqueante)**
- Aprobación explícita del fundador sobre el SHA exacto.
- Inventario autorizado y sin filas de negocio de `schema_migrations`, ACL, políticas y privilegios por defecto. Conciliar la versión `20261215121301` que falta en el repositorio y la diferencia del historial, porque **no** se debe hacer `db push` a ciegas.
- Comprobar `SELECT count(*) FROM user_profiles WHERE is_active IS NOT TRUE`: esos perfiles perderán el acceso. Es lo buscado, pero hay que confirmar que no hay personal legítimo con `NULL`.
- Confirmar que `service_role` es quien hace el alta (registro web) y que ningún cliente usa `anon` contra tablas o RPC (pago público: `payments.ts` usa `createAdminClient`).

**Copia previa**
- PITR activo y marca temporal del corte.
- Volcado lógico con `pg_dump` (versión ≥ 17) `-Fc` de `public`, más un volcado de solo esquema de `public, storage, auth`, cifrado con su SHA-256 y en custodia autorizada.
- `security_fingerprint.sql` → `pre.hashes`.

**Ensayo**
1. Restaurar el volcado en un Supabase local nuevo (proyecto distinto y sin `link`).
2. Aplicar la migración, pasar las 5 suites, revertir, comparar con `snapshot_vs_live.sql` (debe dar 0) y volver a aplicar.
3. Regresión web y Android contra la pila local: login, Agenda, alta, sentar y liberar, Ajustes, Equipo, cancelación desde alerta, confirmar pago, Google y fondos de sala.

**Aplicación**
Ventana breve con `lock_timeout`, migración en una sola transacción (`-1`), `NOTIFY pgrst` incluido, comparar la huella con la del ensayo y sondas `tenant_isolation` contra la copia, no contra producción.

**Reversión**
`psql -1 -f supabase/rollbacks/20261229000000_tenant_isolation_hardening.down.sql` y después `DELETE FROM supabase_migrations.schema_migrations WHERE version='20261229000000'`. No toca datos. Restaura ACL, políticas, privilegios por defecto y `current_tenant_id()` exactamente desde la instantánea, y archiva la instantánea en `app_private.hardening_20261229_snapshot_reverted`. Reabre G01–G11: solo como emergencia y con aprobación. No requiere restaurar copia; esta queda para la pérdida de datos, que esta migración no provoca.

**Criterios de éxito**
- `tenant_isolation` OK.
- Las 4 suites existentes OK.
- Huella de `acl` y `policies` igual a la del ensayo.
- Sin errores 42501 nuevos en logs de PostgREST durante 24 h en los flujos web y Android listados.

## 5. Riesgos

1. **Inactivos con `is_active` NULL o false pierden el acceso** de lectura en todas las tablas. Es intencionado, pero conviene comprobar la cifra antes.
2. **Las escrituras directas que hoy dependen de grants remotos siguen funcionando** (no se retiran UPDATE de `reservations` ni de `tenants`), pero ahora fallan si llevan referencias de otro restaurante. Ningún flujo legítimo debería hacerlo.
3. **`user_profiles` sin escrituras de cliente:** ningún cliente actual lo hace (comprobado con grep en web y Android). Si alguien añade edición de perfil, debe ir por RPC.
4. **Instantánea y grantor:** la reversión vuelve a conceder como `postgres`. Los privilegios efectivos son idénticos (comprobado), pero el grantor de las ACL puede cambiar si el original era otro rol.
5. **`service_read.sql`:** el inactivo ahora se rechaza con `not_authenticated` en lugar de `not_authorized`. He ajustado una aserción para aceptar ambos (líneas 94–97). PR #19 y #21 tocan el mismo fichero, pero en otras líneas (hunks 40, 115, 142, 150 y 170). No he visto conflicto textual, pero conviene revisarlo al fusionar.
6. **Privilegios por defecto de `supabase_admin`:** solo se cambian los del rol de migraciones (`postgres`). Los objetos creados por `supabase_admin` en public conservarían los grants de Supabase. Es poco probable, porque las migraciones las ejecuta `postgres`.
7. **Ficha 33:** el inventario remoto indica 11 tablas con ALL para los dos roles. La migración lo corrige, pero sin un inventario actual no está confirmado el estado exacto de partida (la instantánea lo captura sea cual sea).

## 6. Qué se ejecutó y qué se revisó leyendo

- **Ejecutado:**
  - `git checkout -b … origin/main`;
  - Docker Desktop y `supabase start --workdir <tmp>` con `-x realtime,studio,imgproxy,mailpit,edge-runtime,logflare,vector,postgres-meta,supavisor`;
  - `psql` contra `127.0.0.1:54522`: migraciones 20–24, migración nueva ×4, reversión ×3, `tenant_isolation` en modo informe ×2 y estricto ×3, las 4 suites existentes en estado aplicado y revertido, `security_fingerprint` y `snapshot_vs_live`, y PR #21 en `BEGIN/ROLLBACK`;
  - `git show origin/fix/and006-reservas-r4c:…` (solo lectura).
- **Revisado leyendo código:** consumidores web y Android de `tenants`, `user_profiles`, `reservations`, storage y RPC (para no romper contratos), registro con `service_role` y pagos con `createAdminClient`.

## 7. Pendientes y preguntas

| # | Pregunta / pendiente | A quién |
|---|---|---|
| P1 | Inventario remoto autorizado (ACL, privilegios por defecto, `schema_migrations`, perfiles con `is_active` no verdadero) antes de aplicar. | Líder Técnico (autoriza el Fundador) |
| P2 | ¿Fusionar antes PR #21 y después esta migración, o al revés con `enforce_rpc_acl()` en #21? | Líder Técnico |
| P3 | Siguiente PR: mover las lecturas de secretos de `tenants` al servidor con `service_role` y retirar su SELECT de cliente (G09). | Líder Técnico → Desarrollo |
| P4 | Siguiente PR: RPC para cancelar desde alerta, confirmar pago y petición de pago, y retirar el UPDATE directo de `reservations` (G13). ¿Quién puede confirmar pagos: también camareros? | PM (regla de negocio) / Desarrollo |
| P5 | Prefijo por restaurante en las rutas de `room-backgrounds` y política de storage por tenant. | Desarrollo |
| P6 | Fijar `status/payment_status` en el servidor al crear (G12) en PR #21. | Autor de PR #21 |
| P7 | Renombrar la versión de PR #14. | Autor de PR #14 |
| P8 | QA: regresión web y Android contra un Supabase local con esta rama (lista del apartado Ensayo). | QA Sénior |
