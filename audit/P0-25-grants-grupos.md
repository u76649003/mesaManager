# P0 #25 · Unir mesas falla con 403 en una base construida desde el repo

Seguimiento pedido por el Líder Técnico (msg_9545cfd4de34) tras el QA #28 de la PR #31.

## Causa

En una base construida solo con las migraciones del repo, `authenticated` tiene únicamente
`SELECT` en `table_groups` y `table_group_members` (concedido por `20261216100000_web_form_read_grants.sql`).
Supabase ya no expone tablas nuevas automáticamente: los privilegios por defecto solo dan
TRUNCATE/REFERENCES/TRIGGER/MAINTAIN, y #30 los quita. Las políticas RLS de escritura sí existen
(`groups_all` y la `group_members_insert` endurecida por #30), pero PostgREST se detiene antes de llegar
a ellas: `42501 permission denied for table table_groups`. En el remoto funciona porque conserva los
grants clásicos (`arwd` a authenticated). #30 no causa el fallo ni lo agrava, porque no toca INSERT/DELETE de estas tablas.

## Cambio (rama `u76649003/p0-25-grants-grupos`, apilada sobre #30)

| Fichero | Qué hace |
| --- | --- |
| `supabase/migrations/20261229020000_table_groups_write_grants.sql` | `GRANT INSERT, DELETE ON table_groups` y `GRANT INSERT ON table_group_members` a authenticated. No concede nada a anon, ni UPDATE en ninguna de las dos tablas, ni DELETE en miembros. Antes de conceder, guarda en `app_private.group_grants_20261229_snapshot` qué privilegios existían. Es idempotente. |
| `supabase/rollbacks/20261229020000_table_groups_write_grants.down.sql` | Revoca solo lo que no existía antes. En el remoto, donde ya estaban concedidos, no quita nada. Si no hay instantánea, no hace nada. |
| `supabase/tests/table_groups_grants.sql` | 25 casos (G1–G25) con dos restaurantes ficticios. |
| `supabase/tests/web_form_read.sql` | La comprobación «ningún INSERT/UPDATE/DELETE» admite ahora esas tres excepciones exactas. El resto sigue prohibido. |
| `audit/lab/run-table-groups-grants.sh`, `bootstrap_supabase_defaults.sql`, `run-table-groups-grants.log` | Laboratorio reproducible en PostgreSQL local y su salida. |

Privilegios según el flujo real:

| Privilegio | Flujo |
| --- | --- |
| `table_groups` INSERT (+ SELECT ya existente para `RETURNING`) | Web `src/stores/useFloorStore.ts:490` (`mergeTables`), llamado desde `ReservationModal.tsx:419` y `FloorCanvas.tsx:467`. Android (PR #31 @7cfb46b) `FloorRepository.kt:76` |
| `table_group_members` INSERT | Web `useFloorStore.ts:511`. Android `FloorRepository.kt:78` |
| `table_groups` DELETE | Web `useFloorStore.ts:541` (`splitGroup`, desde `ReservationModal.tsx:434`). Android `FloorRepository.kt:80` (deshacer si fallan los miembros) |
| Miembros al separar | Se borran por `ON DELETE CASCADE`. La acción de la FK la ejecuta el dueño de la tabla, así que no hace falta DELETE en `table_group_members` (lo comprueba el caso G5) |

## Decisión de apilado

La rama se apila sobre **#30** (ae2c507), no sobre #32:

- La migración solo depende de #30, que endurece `group_members_insert` (si falta, una mesa de B podría
  entrar en un grupo de A). No depende de `ui_create_reservation`.
- #32 es interina y puede desaparecer si se fusiona #21 antes. Apilarla sobre #32 ataría esta corrección a esa decisión.
- No hay conflicto de versión: 20261229000000 (#30) < 20261229010000 (#32) < 20261229020000 (esta).
  Los ficheros son distintos y no se solapan.
- Orden recomendado: #30 → #32 (si se fusiona) → esta PR. Si esta entra antes que #32, no hay
  conflicto de código. Si además ya se hubiera aplicado al remoto, `supabase db push` necesitaría
  `--include-all` para aplicar después 20261229010000. Lo más sencillo es fusionarlas en orden de versión.

## Otras tablas con la misma laguna (repo frente a remoto)

Matriz obtenida en la base local con 01–24 + #30. Para cada tabla se compara qué comandos permiten las
políticas a authenticated (todas son `TO public`) con lo que el repo concede:

| Tabla | Políticas | Grants del repo | Laguna | Flujos que la usan | Decisión |
| --- | --- | --- | --- | --- | --- |
| table_groups | ALL | S | I, U, D | Ver arriba | **Se concede I, D** (U sin flujo) |
| table_group_members | S, I, D | S | I, D | Ver arriba | **Se concede I** (D en cascada) |
| reservations | S, I, U, D | S | I, U, D | Web: `useReservationStore.ts:215/243` (insert), `:285/309` (update/edición), `:330` (delete); `src/app/page.tsx:318` (cancelar con UPDATE directo); `src/app/actions/emails.ts:335` (anticipo, sesión del usuario). Android: `ReservationRepository.kt:54` (update) | **Pregunta 1.** No se concede |
| waiters | ALL | S | I, U, D | Web: `src/app/dashboard/staff/page.tsx:102/124/153`. Android: `WaiterRepository.kt:18/29/44` | **Pregunta 2.** No se concede |
| rooms / table_types / shifts | ALL o I, U, D | S | I, U, D | Web: `src/app/dashboard/settings/page.tsx:50–120`; `useFloorStore.ts:161/183/209/222`; `src/app/actions/layoutParser.ts:266/311`. Android ya usa los RPC `ui_upsert_room/table_type/shift` | **Pregunta 3.** No se concede |
| tables | S, I | S | I | Web: `useFloorStore.ts:201/330`; `layoutParser.ts:393`. Además, `useFloorStore.ts:300/318/348/399/445/471` hacen UPDATE/DELETE, que se quitaron a propósito en `20261216010000` (también en el remoto) | **Pregunta 3.** No se concede |
| tenants | S, U | — | S, U | Lecturas: `settings/page.tsx:179`, `billing/actions.ts:29/66/156`, `api/assistant/chat/route.ts:36`, `actions/emails.ts:45`, `lib/assistant/reservations.ts:34`. Escrituras: `settings/page.tsx:219/253`, `api/auth/google/callback/route.ts:59`, `lib/assistant/reservations.ts:41` | **Pregunta 4.** No se concede |
| user_profiles | S, U | S | U | Revocado a propósito por #30 (G01) | Sin laguna |
| reservation_logs | — | — | — | Ningún cliente la usa | Sin laguna |

Preguntas para el Líder Técnico:

1. **reservations.** ¿Se concede `UPDATE` (y `INSERT`/`DELETE`) directo, o se pasa la edición web y Android
   a los RPC de #21 (`ui_edit_reservation`, `ui_update_party_size`) y la cancelación a `ui_transition_reservation`?
   Un UPDATE directo se salta las validaciones de `ui_create_reservation` (solapes, duración) salvo que
   esté el trigger `guard_booking` de #21. Recomiendo pasar a los RPC y no conceder nada. El QA vio esta laguna en la edición web.
2. **waiters.** La política `waiters_all` permite gestionar la plantilla a cualquier miembro activo,
   incluidos los camareros. Si se concede, conviene antes limitarla a owner/manager.
3. **rooms, table_types, shifts y tables (INSERT).** Ya existen RPC `ui_upsert_*`. ¿Se pasa la web a esos RPC
   o se conceden los privilegios directos? El UPDATE/DELETE de `tables` está revocado a propósito y la web aún lo usa (falla también en el remoto).
4. **tenants.** La tabla tiene secretos (`stripe_secret_key`, SMTP, clave de Gemini). Un `GRANT SELECT` de
   tabla completa los expondría a cualquier usuario del restaurante. Alternativas: grants por columna o
   leer y escribir solo por `ui_get_settings` / `ui_update_tenant_settings`.

## Relación con otras PR

- **#30.** Es la base. No se cambia ni su rama ni su SHA.
- **#32.** Independiente. Combinada (#30 + #32 + esta), pasan todas las suites (sección [b] del log).
- **#21.** Sus triggers `guard_membership` (`protect_members`, `protect_group_delete`) rechazan antes que
  RLS algunos cruces (`invalid_member`). Las pruebas aceptan ese código, y los flujos legítimos pasan
  (sección [c]). #21 crea sus grupos dentro de un RPC SECURITY DEFINER y no necesita estos grants, pero
  los clientes de #31 y la web actual sí los necesitan. No se duplica nada de #21.
- **#31.** Resuelve su caso «Varias mesas en Android crean un grupo real» en una base construida desde
  el repo. No cubre su fallo de edición web (UPDATE `reservations`, pregunta 1).

## Pendientes

- Respuestas a las preguntas 1–4.
- QA de la PR en una pila Supabase local (PostgREST real, no solo SQL).
- El remoto no se toca. Allí la migración no cambia nada, porque los privilegios ya existen (sección [d]).
